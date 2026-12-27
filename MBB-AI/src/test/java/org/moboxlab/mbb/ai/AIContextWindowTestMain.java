package org.moboxlab.mbb.ai;

import com.alibaba.fastjson.JSONObject;

/**
 * profile 上下文窗口解析与状态输出测试。
 */
public class AIContextWindowTestMain {
    public static void main(String[] args) {
        check(AIConfig.parseContextWindow(null) == 0,"缺失 contextWindow 应返回 0");
        check(AIConfig.parseContextWindow(0) == 0,"0 应表示未知");
        check(AIConfig.parseContextWindow(-1) == 0,"负数应安全回退为 0");
        check(AIConfig.parseContextWindow("bad") == 0,"非法字符串应安全回退为 0");
        check(AIConfig.parseContextWindow(12.5) == 0,"小数应视为非法值");
        check(AIConfig.parseContextWindow(" 32768 ") == 32768,"数字字符串应按整数解析");
        check(AIConfig.parseContextWindow(1_000_000) == 1_000_000,"有效整数应保留");

        JSONObject raw = new JSONObject(true);
        raw.put("provider","openai");
        raw.put("model","Qwen3");
        raw.put("baseUrl","http://127.0.0.1:8770/v1");
        raw.put("maxTokens",512);
        raw.put("contextWindow",32768);
        AIProfile profile = AIConfig.parseProfile("local-32k",raw);
        check(profile.contextWindow == 32768 && profile.maxTokens == 512,
                "profile 解析应分别保存 contextWindow 与 maxTokens");
        JSONObject status = AIService.profileStatus(profile);
        check("local-32k".equals(status.getString("name")),"status 应包含 profile 名称");
        check(status.getIntValue("contextWindow") == 32768,
                "status 应暴露 contextWindow，而不是 maxTokens");
        check(status.getIntValue("contextWindow") != profile.maxTokens,
                "contextWindow 与输出上限 maxTokens 必须区分");
    }

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }
}
