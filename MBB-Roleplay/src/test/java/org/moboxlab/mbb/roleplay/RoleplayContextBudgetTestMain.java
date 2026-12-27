package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/**
 * 有效上下文窗口、图片余量、压缩保留量与工具配对裁切测试。
 */
public class RoleplayContextBudgetTestMain {
    public static void main(String[] args) {
        testEffectiveLimit();
        testFixedAndDynamicBudget();
        testCompactionAllowance();
        testImageEstimate();
        testToolPairTrimming();
        testStoredTurnBudget();
    }

    private static void testEffectiveLimit() {
        RoleplayConfig config = new RoleplayConfig();
        config.conversationContextTokenLimit = 1_000_000;
        check(RoleplayContextBudget.effectiveLimit(1_000_000,32768) == 32768,
                "32k profile 不能被全局 1M 覆盖");
        check(RoleplayContextBudget.effectiveLimit(1_000_000,8192) == 8192,
                "8k profile 不能被旧的 40k 下限抬高");
        check(RoleplayContextBudget.effectiveLimit(1_000_000,0) == 1_000_000,
                "未知窗口应沿用全局上限");
        RoleplayContextBudget small = budget(config,8192,"small-8k");
        check(small.effectiveLimit() == 8192,"预算对象的有效窗口应保持 8k");
        check(!small.fitsFixedCosts(3000,false),"8k 窗口应被明确判断为无法容纳固定成本");
    }

    private static void testFixedAndDynamicBudget() {
        RoleplayConfig config = new RoleplayConfig();
        config.toolEnable = true;
        check(RoleplayContextBudget.minimumRequiredWindow(config,1000) == 23048,
                "最小窗口应包含稳定提示词、工具、协议、输出和当前消息余量");
        RoleplayContextBudget budget = budget(config,32768,"small-32k");
        check(budget.fitsFixedCosts(5000,false),"32k 窗口应能容纳 5k 稳定提示词");
        long dynamic = budget.dynamicMaterialBudget(2000,2000,1000,false);
        check(dynamic == 5720,"动态资料预算未正确扣除历史、固定预留和当前消息余量");
        long withImage = budget.dynamicMaterialBudget(2000,2000,1000,true);
        check(withImage == dynamic - RoleplayContextBudget.IMAGE_INPUT_RESERVE_TOKENS,
                "图片场景必须额外扣除保守 Token 余量");
    }

    private static void testCompactionAllowance() {
        RoleplayConfig config = new RoleplayConfig();
        RoleplayContextBudget budget = budget(config,32768,"small-32k");
        RoleplayContextBudget.CompactionAllowance allowance =
                budget.compactionAllowance(3000,1000,false);
        check(allowance.availableAfterFixed == 6720,"压缩可用空间计算不正确");
        check(allowance.rawKeepChars == 6208,"压缩保留原文应按剩余空间收紧");
        check(allowance.summaryChars == 512,"摘要预算应占用剩余空间且保留最小摘要");
        check(allowance.rawKeepChars + allowance.summaryChars <= allowance.availableAfterFixed,
                "原文与摘要预算之和不得超过压缩可用空间");

        RoleplayContextBudget.CompactionAllowance image =
                budget.compactionAllowance(3000,1000,true);
        check(image.availableAfterFixed == 2624,"图片余量必须从压缩空间扣除");
        check(image.rawKeepChars + image.summaryChars <= image.availableAfterFixed,
                "图片场景下的压缩预算超限");
    }

    private static void testImageEstimate() {
        JSONArray content = new JSONArray();
        JSONObject text = new JSONObject(true);
        text.put("type","text");
        text.put("text","看图");
        content.add(text);
        JSONObject image = new JSONObject(true);
        image.put("type","image_url");
        JSONObject url = new JSONObject(true);
        StringBuilder data = new StringBuilder("data:image/png;base64,");
        for (int i = 0; i < 20000; i++) data.append('A');
        url.put("url",data.toString());
        image.put("image_url",url);
        content.add(image);
        long estimated = RoleplayContextBudget.estimateContentChars(content);
        check(estimated >= RoleplayContextBudget.IMAGE_INPUT_RESERVE_TOKENS,
                "图片内容应至少计入保守预留");
        check(estimated < 7000,"图片估算不应把 base64 字符串按普通文本逐字计入");
    }

    private static void testToolPairTrimming() {
        RoleplayConfig config = new RoleplayConfig();
        config.toolEnable = true;
        config.conversationContextToolReserveTokens = 500;
        config.conversationContextProtocolReserveTokens = 500;
        config.replyMaxTokens = 500;
        config.replyImageMaxTokens = 500;
        RoleplayContextBudget budget = budget(config,5000,"tool-5k");
        JSONArray tools = JSONArray.parseArray("[{\"type\":\"function\",\"function\":{\"name\":\"x\"}}]");
        JSONArray messages = toolMessages(2200,2200);
        int originalSize = messages.size();
        RoleplayContextBudget.FitResult fit = RoleplayContextBudget.fitMessagesForRequest(
                messages,tools,budget,500,false);
        check(fit.fits,"裁掉旧工具对后请求应回到预算内");
        check(fit.removedToolPairs == 1,"应只裁掉最旧的一组完整工具调用");
        check(messages.size() == originalSize,"预算裁切不得修改原始持久化消息");
        check(fit.messages.size() == originalSize - 2,"旧工具调用与对应结果必须成对移除");
        JSONObject last = fit.messages.getJSONObject(fit.messages.size() - 1);
        check("tool".equals(last.getString("role"))
                        && "call-2".equals(last.getString("tool_call_id")),
                "最新工具结果不得被旧工具对裁切误删");

        JSONArray single = toolMessages(0,6000);
        RoleplayContextBudget.FitResult noFit = RoleplayContextBudget.fitMessagesForRequest(
                single,tools,budget,500,false);
        check(!noFit.fits && noFit.removedToolPairs == 0 && noFit.messages.size() == single.size(),
                "仅剩最新工具对时不得为了预算拆掉配对");
        RoleplayContextBudget.FitResult truncated = RoleplayContextBudget.fitMessagesForRequest(
                single,null,budget,500,true);
        check(truncated.fits && truncated.truncatedToolMessages == 1,
                "无工具收尾应允许保留配对并截短工具结果正文");
        JSONObject truncatedTool = truncated.messages.getJSONObject(truncated.messages.size() - 1);
        check("call-2".equals(truncatedTool.getString("tool_call_id"))
                        && truncatedTool.getString("content").contains("truncated"),
                "工具结果截短后仍必须保留 tool_call_id 配对信息");

        JSONArray current = JSONArray.parseArray(
                "[{\"role\":\"user\",\"content\":\""+repeat('x',1000)+"\"}]");
        long toolChars = RoleplayContextBudget.estimateToolsChars(tools);
        long remaining = budget.remainingToolResultChars(current,(int)toolChars,500);
        check(remaining == 5000L - 500L - 500L - toolChars
                        - RoleplayContextBudget.estimateMessagesChars(current),
                "工具结果剩余预算计算不正确");
    }

    private static void testStoredTurnBudget() {
        RoleplayConfig config = new RoleplayConfig();
        config.conversationContextTokenLimit = 1_000_000;
        RoleplayContextBudget original = budget(config,32768,"small-32k");
        JSONObject params = new JSONObject(true);
        params.put("profile","small-32k");
        original.writeToParams(params);
        RoleplayContextBudget recovered = RoleplayContextBudget.fromParams(
                config,params,profile -> 999_999);
        check(recovered.effectiveLimit() == 32768,
                "工具恢复必须优先使用落库的有效窗口，而不是恢复时的当前覆盖模型");
        check("small-32k".equals(recovered.contextStateProfile()),
                "工具恢复必须保留落库的独立上下文状态 profile");

        JSONObject legacyParams = new JSONObject(true);
        legacyParams.put("profile","alt-64k");
        RoleplayContextBudget legacy = RoleplayContextBudget.fromParams(
                config,legacyParams,profile -> 65536);
        check(legacy.effectiveLimit() == 65536 && legacy.profileContextWindow() == 65536,
                "旧工具回合缺少预算字段时应按落库 profile 重新计算窗口");
    }

    private static JSONArray toolMessages(int firstLength,int secondLength) {
        JSONArray messages = new JSONArray();
        JSONObject system = new JSONObject(true);
        system.put("role","system");
        system.put("content",repeat('s',100));
        messages.add(system);
        JSONObject user = new JSONObject(true);
        user.put("role","user");
        user.put("content",repeat('u',100));
        messages.add(user);
        if (firstLength > 0) addToolPair(messages,"call-1",firstLength);
        addToolPair(messages,"call-2",secondLength);
        return messages;
    }

    private static void addToolPair(JSONArray messages,String id,int length) {
        JSONObject assistant = new JSONObject(true);
        assistant.put("role","assistant");
        assistant.put("content","");
        JSONArray calls = new JSONArray();
        JSONObject call = new JSONObject(true);
        call.put("id",id);
        call.put("type","function");
        JSONObject function = new JSONObject(true);
        function.put("name","x");
        function.put("arguments","{}");
        call.put("function",function);
        calls.add(call);
        assistant.put("tool_calls",calls);
        messages.add(assistant);
        JSONObject tool = new JSONObject(true);
        tool.put("role","tool");
        tool.put("tool_call_id",id);
        tool.put("content",repeat('r',length));
        messages.add(tool);
    }

    private static RoleplayContextBudget budget(RoleplayConfig config,int window,String profile) {
        RoleplayGroupReplyProfileService.Resolution resolution =
                new RoleplayGroupReplyProfileService.Resolution();
        resolution.effectiveProfile = profile;
        resolution.effectiveContextWindow = window;
        resolution.contextWindowKnown = window > 0;
        resolution.globalTokenLimit = config.conversationContextTokenLimit;
        resolution.effectiveTokenLimit = RoleplayContextBudget.effectiveLimit(
                config.conversationContextTokenLimit,window);
        resolution.contextStateProfile = profile;
        return RoleplayContextBudget.from(resolution,config);
    }

    private static String repeat(char value,int count) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < count; i++) builder.append(value);
        return builder.toString();
    }

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }
}
