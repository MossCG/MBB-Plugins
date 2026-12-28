package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Event.NoticeEvent;
import org.moboxlab.moboxbot.API.OneBot.OneBotClient;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 戳一戳处理
 *
 * 负责戳一戳事件过滤、情绪结算、短回复和回戳动作。
 */
public class RoleplayPokeService {
    private final RoleplayService service;
    private final AtomicLong pokeSequence = new AtomicLong(System.currentTimeMillis() * 1000L);

    public RoleplayPokeService(RoleplayService service) {
        this.service = service;
    }

    public void handlePoke(NoticeEvent event) {
        RoleplayConfig config = service.config();
        if (event == null || !config.enable || !config.pokeReplyEnable) return;
        long groupID = event.getGroupID();
        long userID = event.getUserID();
        long selfID = event.getRaw().getLongValue("self_id");
        if (groupID <= 0 || userID <= 0 || selfID <= 0) return;
        if (event.getTargetID() != selfID || userID == selfID) return;
        if (!service.isGroupEnabled(groupID)) return;
        if (service.blacklistService().contains(groupID,userID)) {
            service.plugin().getLogger().sendInfo("[角色] 群"+groupID+" 忽略黑名单用户 "
                    +userID+" 的戳一戳");
            return;
        }
        service.replyFeedbackService().observePoke(groupID,userID);
        long turnID = -pokeSequence.incrementAndGet();
        String eventRaw = event.getRaw().toJSONString();
        long finalTurnID = turnID;
        service.submitTurn(() -> runPokeTurn(groupID,userID,selfID,finalTurnID,eventRaw));
    }

    private void runPokeTurn(long groupID,long userID,long selfID,long turnID,String eventRaw) {
        if (!service.canReply(groupID)) return;
        RoleplayRouteDecision decision = new RoleplayRouteDecision();
        decision.addressed = "direct";
        decision.reply = true;
        decision.confidence = 1.0;
        decision.chance = 1.0;

        JSONObject member = pokeMember(groupID,userID);
        String userName = pokeMemberName(member,userID);
        String relationship = pokeRelationship(member,userID);
        RoleplayEmotionService.LocalEvent emotionEvent = service.emotionService()
                .observePoke(groupID,userID,userName);
        boolean pokeSpam = emotionEvent.isPresent() && "poke-spam".equals(emotionEvent.type);
        RoleplayConversationState pokeState = service.state(groupID);
        int pokeVariant = pokeState.pokeVariant++ % 6;
        double affinity = service.emotionService().affinity(groupID,userID);
        int patience = service.emotionService().patience(groupID);
        RoleplayConfig config = service.config();
        boolean allowPokeBack = pokeBackAllowed(config,pokeSpam);
        String hint = pokeResponseHint(config,pokeSpam,patience,affinity,pokeVariant,allowPokeBack);
        decision.reason = "被戳一戳："+hint;
        if (allowPokeBack) decision.actions.add("poke-back");
        String content = "[戳一戳] "+userName+" 戳了我一下。本轮建议："+hint;
        JSONObject result = service.reply(groupID,userID,userName,content,false,relationship,null,
                decision,turnID,selfID,eventRaw,service.isOwnerUser(userID));
        if (result == null || !result.getBooleanValue("status")) {
            service.emotionService().afterTurn(groupID,userID,userName,relationship,content,
                    emotionEvent,true,false);
            return;
        }
        RoleplayReplyDraft draft = RoleplayReplyDraft.parse(result.getString("content"));
        if (draft.malformed) {
            service.plugin().getLogger().sendWarn("[角色] 戳一戳 群"+groupID+" 结构化结果无法解析，本轮跳过");
            return;
        }
        String text = cleanPokeDraft(service.persona(groupID),
                service.plugin().getServer().getBotName(),draft.text);
        boolean sendText = !text.isEmpty() && !"<SKIP>".equalsIgnoreCase(text);
        if (sendText) {
            RoleplayReplyReviewService.Result review = service.getReplyReviewService()
                    .review(groupID,userID,content,text,decision,1);
            if (review.text != null && !review.text.trim().isEmpty()
                    && !review.text.trim().equals(text)) {
                text = cleanPokeDraft(service.persona(groupID),
                        service.plugin().getServer().getBotName(),review.text);
                sendText = !text.isEmpty();
            }
        }
        if (sendText) {
            service.ensurePokeBackAction(draft,decision,text);
            text = service.messageSender().normalizeSentencePeriods(groupID,text);
            text = normalizePokeReply(text);
            sendText = !text.isEmpty();
        }
        OneBotClient client = service.plugin().getServer().getOneBotClient();
        boolean sent = false;
        if (sendText && client != null) {
            sent = service.messageSender().sendSingleMessage(client,groupID,selfID,userID,text,false,0L);
            if (sent && service.config().conversationAppendEnable) {
                service.conversationContextService().append("group",groupID,"assistant",text,
                        "group:"+turnID+":assistant","group:"+turnID);
            }
        }
        service.plugin().getLogger().sendInfo("[角色] 戳一戳 群"+groupID+" 用户"+userID
                +" 回复="+(sendText ? service.shortText(text,60) : "无"));
        service.executeSkillCalls(decision,draft,groupID,userID,0L,selfID,userName,relationship,content);
        service.emotionService().afterTurn(groupID,userID,userName,relationship,content,
                emotionEvent,true,false);
    }

    static boolean pokeBackAllowed(RoleplayConfig config,boolean pokeSpam) {
        return config != null && config.pokeBackEnable && !pokeSpam;
    }

    static String pokeResponseHint(RoleplayConfig config,boolean pokeSpam,int patience,
                                   double affinity,int pokeVariant,boolean allowPokeBack) {
        StringBuilder builder = new StringBuilder();
        if (pokeSpam) {
            builder.append("对方在很短时间里连续戳了我很多次，我有点烦了：可以完全跳过不回应，"
                    +"也可以用一句短促的话让对方别戳了，或敷衍过去；不辱骂，不用攻击性语气。");
        } else if (patience < 35) {
            builder.append(pokeVariant % 3 == 0
                    ? "我现在心情不太好，可以短促吐槽或直接跳过，不长篇解释。"
                    : "我现在耐心偏低，可以简短回敬、只回戳或跳过，不连续重复同一句话。");
        } else if (affinity >= config.intimacyVeryCloseAffinity) {
            builder.append("我和对方已经非常亲近，可以撒娇、害羞、假装嫌弃、只回戳，或直接跳过；不需要每次都有反应。");
        } else if (affinity >= config.intimacyCloseAffinity) {
            builder.append("我和对方关系亲近，可以自然吐槽、反戳、装作不耐烦、小声抱怨，也可以不接。");
        } else {
            builder.append("我会按当前关系自己决定：可以回一句、只回戳，也可以完全不理。");
        }
        builder.append("是否回应由我决定：完全不回时只输出 <SKIP>；只回戳时不发正文。");
        if (allowPokeBack) {
            if (config.toolEnable) {
                builder.append("工具模式需要回戳就调用 poke-back；只想回戳时调用后直接 end_turn，")
                        .append("想边回戳边说话再补一句正文。");
            } else {
                builder.append("普通动作模式只回戳时输出 {\"text\":\"<SKIP>\",")
                        .append("\"actions\":[{\"type\":\"poke-back\"}]}；边回戳边说话时再填写 text。");
            }
        } else {
            builder.append("这一轮我不使用 poke-back，只选择简短文字或跳过。");
        }
        builder.append("如果要发文字，只发一条不超过 ").append(config.pokeReplyMaxChars)
                .append(" 字的短消息，不换行、不分段；只回戳或跳过时不发正文。");
        return builder.toString();
    }

    private String normalizePokeReply(String text) {
        String value = service.safe(text).replaceAll("\\s+"," ").trim();
        int maxChars = Math.max(8,service.config().pokeReplyMaxChars);
        if (value.length() <= maxChars) return value;
        int cut = service.messageSender().findSplitCut(value,maxChars,true);
        if (cut <= 0) cut = service.messageSender().findSplitCut(value,maxChars,false);
        if (cut <= 0) cut = maxChars;
        String result = value.substring(0,cut).trim();
        if (cut < value.length() && service.messageSender().isWeakSplitPunctuation(value.charAt(cut - 1))) {
            result = service.messageSender().trimWeakSplitPunctuation(result);
        }
        if (result.isEmpty()) result = value.substring(0,maxChars).trim();
        return result;
    }

    static String cleanPokeDraft(RoleplayPersona persona,String botName,String text) {
        return RoleplayReplySanitizer.clean(persona,botName,text);
    }

    private JSONObject pokeMember(long groupID,long userID) {
        OneBotClient client = service.plugin().getServer().getOneBotClient();
        if (client == null) return null;
        try {
            JSONObject response = client.getGroupMemberInfo(groupID,userID);
            return response == null ? null : response.getJSONObject("data");
        } catch (Exception e) {
            return null;
        }
    }

    private String pokeMemberName(JSONObject member,long userID) {
        if (member != null) {
            String card = service.safe(member.getString("card")).trim();
            if (!card.isEmpty()) return card;
            String nickname = service.safe(member.getString("nickname")).trim();
            if (!nickname.isEmpty()) return nickname;
        }
        return String.valueOf(userID);
    }

    private String pokeRelationship(JSONObject member,long userID) {
        if (service.isOwner(userID)) return "妈妈";
        String role = member == null ? "" : service.safe(member.getString("role")).trim();
        if ("owner".equals(role) || "admin".equals(role)) return "老师";
        return "朋友";
    }
}
