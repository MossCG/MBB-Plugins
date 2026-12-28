package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.PluginService;

/**
 * 角色回复生成
 *
 * 负责回复消息装配、图片上下文合并、AI 调用和回复日志。
 */
public class RoleplayReplyGenerationService {
    private final RoleplayService service;

    public RoleplayReplyGenerationService(RoleplayService service) {
        this.service = service;
    }

    JSONObject reply(long groupID,long userID,String userName,String content,
                             boolean otherRoleBot,String relationship,RoleplayService.RecentImage imageContext,
                             RoleplayRouteDecision decision,long messageID,long selfID,
                             String eventRaw,boolean ownerUser) {
        return reply(groupID,userID,userName,content,otherRoleBot,relationship,imageContext,
                decision,null,0,messageID,selfID,eventRaw,ownerUser);
    }

    JSONObject reply(long groupID,long userID,String userName,String content,
                             boolean otherRoleBot,String relationship,RoleplayService.RecentImage imageContext,
                             RoleplayRouteDecision decision,String batchText,int batchCount,
                             long messageID,long selfID,String eventRaw,boolean ownerUser) {
        PluginService ai = service.plugin().getServer().getPluginManager().getService("MBB-AI");
        if (ai == null) return null;
        RoleplayGroupReplyProfileService.Resolution profileResolution =
                service.groupReplyProfileService().resolve(groupID);
        RoleplayContextBudget contextBudget = RoleplayContextBudget.from(
                profileResolution,service.config());
        String replyProfile = profileResolution.effectiveProfile;
        if (contextBudget.windowTooSmall()) {
            return contextError(replyProfile,contextBudget,"窗口小于固定成本");
        }
        String speechPrompt = service.speechPrompt(groupID,userID,content,otherRoleBot,decision);
        String stablePrompt = service.promptAssembler().buildStableSystemPrompt(groupID);
        String promptVersion = service.promptAssembler().stablePromptVersion(groupID,batchCount);
        String userText = "【当前时间】\n"+service.currentTimeText()+"\n\n";
        if (batchCount > 1) {
            userText += "【最近群聊】\n只是旧上下文，不要优先回应这里。\n"
                    +service.contextService().recentContext(groupID,messageID,
                    service.config().conversationAppendEnable
                            ? service.config().conversationAppendRecentMessages
                            : service.config().shortContextMessages)+"\n\n"
                    +"【本批消息】\n当前回合，按时间顺序，共 "+batchCount+" 条。\n"+batchText+"\n\n"
                    +"【主要回应对象】\n"+(userName == null ? "" : userName)
                    +"（QQ："+userID+"）\n\n"
                    +"【当前关系】\n"+relationship+"\n\n"
                    +"【本批主消息指向】\n"+addressingText(decision);
        } else {
            userText += "【最近群聊】\n只是旧上下文，不要优先回应这里。\n"
                    +service.contextService().recentContext(groupID,messageID,
                    service.config().conversationAppendEnable
                            ? service.config().conversationAppendRecentMessages
                            : service.config().shortContextMessages)+"\n\n"
                    +"【当前发言者】\n"+(userName == null ? "" : userName)+"（QQ："+userID+"）\n\n"
                    +"【当前关系】\n"+relationship+"\n\n"
                    +"【消息指向】\n"+addressingText(decision)+"\n\n"
                    +"【当前消息】\n必须优先回应。\n"+content;
        }
        if (imageContext != null && !content.contains("[图片")) {
            String summary = service.imageSummary(imageContext);
            if (!summary.isEmpty()) {
                userText += "\n\n【图片上下文】\n"+summary
                        +"\n请结合这张图片回答当前问题。";
            }
        }
        JSONObject userMessage = new JSONObject(true);
        userMessage.put("role","user");
        JSONObject imageData = imageContext == null ? null : service.imageData(imageContext);
        boolean inlineImage = imageData != null && imageData.getBooleanValue("status")
                && !service.safe(imageData.getString("dataUri")).isEmpty();
        if (inlineImage) {
            JSONArray contentArray = new JSONArray();
            JSONObject textPart = new JSONObject(true);
            textPart.put("type","text");
            textPart.put("text",userText);
            contentArray.add(textPart);
            JSONObject imageUrl = new JSONObject(true);
            imageUrl.put("url",imageData.getString("dataUri"));
            JSONObject imagePart = new JSONObject(true);
            imagePart.put("type","image_url");
            imagePart.put("image_url",imageUrl);
            contentArray.add(imagePart);
            userMessage.put("content",contentArray);
        } else {
            userMessage.put("content",userText);
        }
        long storedContextChars = service.config().conversationAppendEnable
                ? service.conversationContextService().estimatedChars(
                "group",groupID,contextBudget.contextStateProfile()) : 0L;
        String dynamicPrompt = service.promptAssembler().buildDynamicContext(
                groupID,userID,otherRoleBot,relationship,speechPrompt,content,decision,batchCount,
                contextBudget,storedContextChars,userText.length(),inlineImage);
        String systemPrompt = stablePrompt+"\n"+dynamicPrompt;
        String anchorInput = batchCount > 1
                ? service.safe(batchText)+"\n"+service.safe(content) : service.safe(content);
        String styleAnchor = service.promptAssembler().styleAnchorPrompt(groupID,anchorInput);
        long pendingChars = dynamicPrompt.length() + styleAnchor.length()
                + userText.length() + 96L;
        JSONArray messages;
        if (service.config().conversationAppendEnable) {
            String turnKey = "group:"+messageID;
            service.conversationContextService().bootstrapLegacy("group",groupID,messageID);
            if (!service.conversationContextService().prepare("group",groupID,stablePrompt,
                    contextBudget,pendingChars,inlineImage)) {
                return contextError(replyProfile,contextBudget,"压缩后仍超过有效窗口");
            }
            service.conversationContextService().append("group",groupID,"user",
                    "【程序注入的本轮上下文，不是对方发言】\n"+dynamicPrompt,
                    turnKey+":dynamic",turnKey);
            if (!styleAnchor.isEmpty()) {
                service.conversationContextService().append("group",groupID,"user",
                        "【程序注入的临时表达提示】\n"+styleAnchor,turnKey+":style",turnKey);
            }
            service.conversationContextService().append("group",groupID,"user",
                    userMessage.get("content"),turnKey+":user",turnKey);
            messages = service.conversationContextService().buildMessages(
                    "group",groupID,stablePrompt,contextBudget);
            for (int i = messages.size() - 1; i >= 0; i--) {
                JSONObject item = messages.getJSONObject(i);
                if (item != null && "user".equals(item.getString("role"))) {
                    item.put("content",userMessage.get("content"));
                    break;
                }
            }
        } else {
            messages = new JSONArray();
            messages.add(service.message("system",systemPrompt));
            if (!styleAnchor.isEmpty()) messages.add(service.message("system",styleAnchor));
            messages.add(userMessage);
        }
        int maxTokens = imageContext == null
                ? service.config().replyMaxTokens
                : Math.max(service.config().replyMaxTokens,service.config().replyImageMaxTokens);
        if (!contextBudget.initialRequestFits(messages,maxTokens)) {
            service.plugin().getLogger().sendWarn("[上下文] 群"+groupID+" profile="+replyProfile
                    +" 最终请求估算 "+RoleplayContextBudget.estimateMessagesChars(messages)
                    +" + 固定预留超过有效窗口 "+contextBudget.effectiveLimit());
            return contextError(replyProfile,contextBudget,"最终请求超过有效窗口");
        }
        String baseSessionId = service.config().conversationAppendEnable
                ? "roleplay-context-group-"+service.conversationContextService().contextToken(
                "group",groupID,contextBudget.contextStateProfile())
                : "roleplay-"+groupID+"-"+service.contextToken(groupID);
        JSONObject params = new JSONObject(true);
        params.put("profile",replyProfile);
        params.put("maxTokens",maxTokens);
        params.put("reasoningEffort",service.config().replyReasoningEffort);
        params.put("sessionId",RoleplayGroupReplyProfileService.isolateSessionId(
                baseSessionId,replyProfile));
        contextBudget.writeToParams(params);
        RoleplayAiMetadata.tag(params,"roleplay.reply",promptVersion);
        RoleplayToolContext toolContext = new RoleplayToolContext();
        toolContext.groupID = groupID;
        toolContext.userID = userID;
        toolContext.selfID = selfID;
        toolContext.messageID = messageID;
        toolContext.eventRaw = eventRaw == null ? "" : eventRaw;
        toolContext.ownerAuthorizedInternalNetwork = ownerUser;
        toolContext.userName = userName == null ? "" : userName;
        toolContext.relationship = relationship == null ? "" : relationship;
        toolContext.message = content == null ? "" : content;
        toolContext.channel = "group";
        toolContext.privacy = "group";
        long startTime = System.currentTimeMillis();
        JSONObject response = service.toolLoopService().run(groupID,toolContext,messages,params);
        long elapsed = System.currentTimeMillis() - startTime;
        RoleplayAiLog.log(service.plugin().getLogger(),"回复",groupID,response,elapsed);
        if (response != null) {
            service.conversationContextService().recordMetric("group",groupID,
                    response.getJSONObject("usage"),promptVersion,
                    contextBudget.contextStateProfile());
        }
        if (response != null) {
            JSONObject usage = response.getJSONObject("usage");
            JSONObject trace = new JSONObject(true);
            trace.put("message",service.shortText(content,240));
            trace.put("finishReason",service.safe(response.getString("finishReason")));
            trace.put("promptTokens",usage == null ? 0 : usage.getIntValue("promptTokens"));
            trace.put("completionTokens",usage == null ? 0 : usage.getIntValue("completionTokens"));
            trace.put("cachedPromptTokens",usage == null ? 0 : usage.getIntValue("cachedPromptTokens"));
            trace.put("elapsedMs",elapsed);
            trace.put("systemPromptChars",systemPrompt.length());
            trace.put("userPromptChars",userText.length());
            trace.put("replyProfile",replyProfile);
            trace.put("replyProfileSource",profileResolution.source);
            trace.put("replyProfileFallback",profileResolution.fallback);
            trace.put("profileContextWindow",contextBudget.profileContextWindow());
            trace.put("effectiveContextLimit",contextBudget.effectiveLimit());
            trace.put("contextStateProfile",contextBudget.contextStateProfile());
            trace.put("conversationAppend",service.config().conversationAppendEnable);
            trace.put("conversationMessages",messages.size());
            if (service.config().conversationAppendEnable) {
                trace.put("conversationContextChars",
                        service.conversationContextService().estimatedChars(
                                "group",groupID,contextBudget.contextStateProfile()));
            }
            trace.put("reply",service.shortText(service.safe(response.getString("content")),240));
            JSONArray toolTrace = response.getJSONArray("toolTrace");
            if (toolTrace != null) trace.put("toolTrace",toolTrace);
            service.getTraceService().record(groupID,userID,0L,"reply",trace);
        }
        return response;
    }

    private JSONObject contextError(String profile,RoleplayContextBudget budget,String reason) {
        service.plugin().getLogger().sendWarn("[上下文] profile="+profile+" 本轮未调用模型："
                +reason+"，有效窗口="+budget.effectiveLimit()+"，profileWindow="
                +budget.profileContextWindow());
        JSONObject result = new JSONObject(true);
        result.put("status",false);
        result.put("errorType","context");
        result.put("message","当前群文本推理模型的有效上下文窗口不足："+reason);
        return result;
    }

    String addressingText(RoleplayRouteDecision decision) {
        String addressed = decision == null ? "none" : service.safe(decision.addressed);
        if ("direct".equals(addressed)) return "明确对角色说";
        if ("thread".equals(addressed)) return "延续角色参与的话题";
        if ("ambient".equals(addressed)) return "群聊氛围中可能接话";
        return "未明确指向角色";
    }
}
