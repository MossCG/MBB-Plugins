package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 当前回合的模型上下文预算。
 *
 * 群回复按实际生效 profile 的 contextWindow 与全局配置取较小值；私聊和后台调用仍使用全局预算。
 */
public class RoleplayContextBudget {
    static final long MIN_TURN_RESERVE_TOKENS = 2048L;
    static final long IMAGE_INPUT_RESERVE_TOKENS = 4096L;
    static final long MIN_SUMMARY_RESERVE_TOKENS = 512L;
    static final long MAX_SUMMARY_RESERVE_TOKENS = 8000L;
    static final String PARAM_EFFECTIVE_LIMIT = "roleplayEffectiveContextLimit";
    static final String PARAM_PROFILE_WINDOW = "roleplayProfileContextWindow";
    static final String PARAM_STATE_PROFILE = "roleplayContextStateProfile";

    public static class CompactionAllowance {
        public long rawKeepChars;
        public long summaryChars;
        public long availableAfterFixed;
    }

    public static class FitResult {
        public JSONArray messages;
        public boolean fits;
        public int removedToolPairs;
        public int truncatedToolMessages;
        public long estimatedChars;
        public long availableChars;
    }

    private final long globalLimit;
    private final long effectiveLimit;
    private final int profileContextWindow;
    private final String profile;
    private final String contextStateProfile;
    private final boolean windowTooSmall;
    private final long toolReserve;
    private final long protocolReserve;
    private final long outputReserve;
    private final double compactPercent;
    private final double hardCompactPercent;
    private final double keepPercent;
    private final boolean contextHardLimitEnable;
    private final int promptTotalChars;

    private RoleplayContextBudget(long globalLimit,long effectiveLimit,int profileContextWindow,
                                  String profile,String contextStateProfile,boolean windowTooSmall,
                                  RoleplayConfig config) {
        this.globalLimit = Math.max(1L,globalLimit);
        this.effectiveLimit = Math.max(1L,effectiveLimit);
        this.profileContextWindow = Math.max(0,profileContextWindow);
        this.profile = profile == null ? "" : profile.trim();
        this.contextStateProfile = contextStateProfile == null ? "" : contextStateProfile.trim();
        this.windowTooSmall = windowTooSmall;
        RoleplayConfig safeConfig = config == null ? new RoleplayConfig() : config;
        this.toolReserve = safeConfig.toolEnable
                ? Math.max(0L,safeConfig.conversationContextToolReserveTokens) : 0L;
        this.protocolReserve = Math.max(0L,safeConfig.conversationContextProtocolReserveTokens);
        this.outputReserve = Math.max(safeConfig.replyMaxTokens,safeConfig.replyImageMaxTokens);
        this.compactPercent = safeConfig.conversationContextCompactPercent;
        this.hardCompactPercent = safeConfig.conversationContextHardCompactPercent;
        this.keepPercent = safeConfig.conversationContextKeepPercent;
        this.contextHardLimitEnable = safeConfig.contextHardLimitEnable;
        this.promptTotalChars = safeConfig.promptTotalChars;
    }

    static RoleplayContextBudget from(RoleplayGroupReplyProfileService.Resolution resolution,
                                      RoleplayConfig config) {
        RoleplayGroupReplyProfileService.Resolution safe = resolution == null
                ? new RoleplayGroupReplyProfileService.Resolution() : resolution;
        long global = safe.globalTokenLimit > 0
                ? safe.globalTokenLimit : config.conversationContextTokenLimit;
        long effective = safe.effectiveTokenLimit > 0
                ? safe.effectiveTokenLimit : effectiveLimit(global,safe.effectiveContextWindow);
        return new RoleplayContextBudget(global,effective,safe.effectiveContextWindow,
                safe.effectiveProfile,safe.contextStateProfile,safe.windowTooSmall,config);
    }

    static RoleplayContextBudget global(RoleplayConfig config) {
        RoleplayConfig safe = config == null ? new RoleplayConfig() : config;
        long global = Math.max(1L,safe.conversationContextTokenLimit);
        return new RoleplayContextBudget(global,global,0,safe.aiProfile,"",false,safe);
    }

    static RoleplayContextBudget fromParams(RoleplayService service,JSONObject params) {
        return fromParams(service.config(),params,profile -> service.groupReplyProfileService()
                .profileContext(profile).contextWindow);
    }

    interface ProfileWindowLookup {
        int contextWindow(String profile);
    }

    static RoleplayContextBudget fromParams(RoleplayConfig config,JSONObject params,
                                            ProfileWindowLookup lookup) {
        RoleplayConfig safeConfig = config == null ? new RoleplayConfig() : config;
        String profile = params == null ? "" : stringValue(params.getString("profile"));
        String stateProfile = params == null ? "" : stringValue(params.getString(PARAM_STATE_PROFILE));
        int window = params == null ? 0 : Math.max(0,params.getIntValue(PARAM_PROFILE_WINDOW));
        long effective = params == null ? 0L : params.getLongValue(PARAM_EFFECTIVE_LIMIT);
        if (effective <= 0L) {
            if (window <= 0 && !profile.isEmpty()) {
                window = lookup == null ? 0 : Math.max(0,lookup.contextWindow(profile));
            }
            effective = effectiveLimit(safeConfig.conversationContextTokenLimit,window);
        }
        long global = Math.max(1L,safeConfig.conversationContextTokenLimit);
        return new RoleplayContextBudget(global,Math.min(global,effective),window,
                profile,stateProfile,false,safeConfig);
    }

    void writeToParams(JSONObject params) {
        if (params == null) return;
        params.put(PARAM_EFFECTIVE_LIMIT,effectiveLimit);
        params.put(PARAM_PROFILE_WINDOW,profileContextWindow);
        params.put(PARAM_STATE_PROFILE,contextStateProfile);
    }

    public long globalLimit() {
        return globalLimit;
    }

    public long effectiveLimit() {
        return effectiveLimit;
    }

    public int profileContextWindow() {
        return profileContextWindow;
    }

    public boolean contextWindowKnown() {
        return profileContextWindow > 0;
    }

    public String profile() {
        return profile;
    }

    public String contextStateProfile() {
        return contextStateProfile;
    }

    public boolean windowTooSmall() {
        return windowTooSmall;
    }

    public long toolReserve() {
        return toolReserve;
    }

    public long protocolReserve() {
        return protocolReserve;
    }

    public long outputReserve() {
        return outputReserve;
    }

    public double compactPercent() {
        return compactPercent;
    }

    public double hardCompactPercent() {
        return hardCompactPercent;
    }

    public double keepPercent() {
        return keepPercent;
    }

    public boolean shouldCapDynamicMaterials() {
        return contextWindowKnown() || effectiveLimit < globalLimit;
    }

    public long fixedReserveWithoutImage() {
        return toolReserve + protocolReserve + outputReserve;
    }

    public long imageReserve(boolean hasImage) {
        return hasImage ? IMAGE_INPUT_RESERVE_TOKENS : 0L;
    }

    public long minimumRequiredWindow(long stablePromptChars) {
        return Math.max(0L,stablePromptChars) + fixedReserveWithoutImage() + MIN_TURN_RESERVE_TOKENS;
    }

    public boolean fitsFixedCosts(long stablePromptChars,boolean hasImage) {
        return stablePromptChars + fixedReserveWithoutImage()
                + imageReserve(hasImage) + MIN_TURN_RESERVE_TOKENS <= effectiveLimit;
    }

    public long appendBudgetUsed(long stablePromptChars,long storedContextChars,
                                 long pendingChars,boolean hasImage) {
        return Math.max(0L,stablePromptChars) + Math.max(0L,storedContextChars)
                + Math.max(0L,pendingChars) + fixedReserveWithoutImage() + imageReserve(hasImage);
    }

    public long dynamicMaterialBudget(long stablePromptChars,long storedContextChars,
                                      long currentMessageChars,boolean hasImage) {
        long available = effectiveLimit - Math.max(0L,stablePromptChars)
                - Math.max(0L,storedContextChars) - Math.max(0L,currentMessageChars)
                - fixedReserveWithoutImage() - imageReserve(hasImage) - MIN_TURN_RESERVE_TOKENS;
        return Math.max(0L,available);
    }

    public CompactionAllowance compactionAllowance(long stablePromptChars,long pendingChars,boolean hasImage) {
        CompactionAllowance allowance = new CompactionAllowance();
        allowance.availableAfterFixed = effectiveLimit - Math.max(0L,stablePromptChars)
                - Math.max(0L,pendingChars) - fixedReserveWithoutImage()
                - imageReserve(hasImage) - MIN_TURN_RESERVE_TOKENS;
        long usable = Math.max(0L,allowance.availableAfterFixed);
        long desiredRaw = (long)(effectiveLimit * Math.max(0.05,Math.min(0.95,keepPercent)));
        allowance.rawKeepChars = Math.min(desiredRaw,
                Math.max(0L,usable - MIN_SUMMARY_RESERVE_TOKENS));
        allowance.summaryChars = Math.min(MAX_SUMMARY_RESERVE_TOKENS,
                Math.max(MIN_SUMMARY_RESERVE_TOKENS,usable - allowance.rawKeepChars));
        return allowance;
    }

    public boolean initialRequestFits(JSONArray messages,int maxTokens) {
        return estimateMessagesChars(messages) + toolReserve + protocolReserve
                + Math.max(0,maxTokens) <= effectiveLimit;
    }

    public long remainingToolResultChars(JSONArray messages,int schemaChars,int maxTokens) {
        return effectiveLimit - estimateMessagesChars(messages) - Math.max(0,schemaChars)
                - protocolReserve - Math.max(0,maxTokens);
    }

    public static long effectiveLimit(long globalLimit,int contextWindow) {
        long global = Math.max(1L,globalLimit);
        return contextWindow > 0 ? Math.min(global,contextWindow) : global;
    }

    public static long minimumRequiredWindow(RoleplayConfig config,long stablePromptChars) {
        RoleplayConfig safe = config == null ? new RoleplayConfig() : config;
        long toolReserve = safe.toolEnable
                ? Math.max(0L,safe.conversationContextToolReserveTokens) : 0L;
        long fixed = toolReserve
                + Math.max(0L,safe.conversationContextProtocolReserveTokens)
                + Math.max(safe.replyMaxTokens,safe.replyImageMaxTokens);
        return Math.max(0L,stablePromptChars) + fixed + MIN_TURN_RESERVE_TOKENS;
    }

    static long estimateRequestChars(JSONArray messages,JSONArray tools,int maxTokens,
                                     long protocolReserve) {
        return estimateMessagesChars(messages) + estimateToolsChars(tools)
                + Math.max(0L,protocolReserve) + Math.max(0,maxTokens);
    }

    public static long estimateMessagesChars(JSONArray messages) {
        long total = 0L;
        if (messages == null) return 0L;
        for (Object item : messages) {
            if (item instanceof JSONObject) total += estimateMessageChars((JSONObject)item);
            else if (item != null) total += JSON.toJSONString(item).length();
        }
        return total;
    }

    static long estimateMessageChars(JSONObject message) {
        if (message == null) return 0L;
        long chars = 24L;
        chars += textLength(message.getString("role"));
        chars += textLength(message.getString("name"));
        chars += textLength(message.getString("tool_call_id"));
        chars += estimateContentChars(message.get("content"));
        Object toolCalls = message.get("tool_calls");
        if (toolCalls != null) chars += JSON.toJSONString(toolCalls).length();
        return chars;
    }

    static long estimateContentChars(Object content) {
        if (content == null) return 0L;
        if (content instanceof String) return ((String)content).length();
        if (content instanceof JSONArray) {
            long total = 0L;
            for (Object value : (JSONArray)content) {
                if (!(value instanceof JSONObject)) {
                    if (value != null) total += JSON.toJSONString(value).length();
                    continue;
                }
                JSONObject part = (JSONObject)value;
                String type = part.getString("type");
                if ("image_url".equals(type)) {
                    total += IMAGE_INPUT_RESERVE_TOKENS;
                } else if ("text".equals(type)) {
                    total += textLength(part.getString("text")) + 16L;
                } else {
                    total += JSON.toJSONString(part).length();
                }
            }
            return total;
        }
        return JSON.toJSONString(content).length();
    }

    public static long estimateToolsChars(JSONArray tools) {
        return tools == null || tools.isEmpty() ? 0L : tools.toJSONString().length();
    }

    static FitResult fitMessagesForRequest(JSONArray source,JSONArray tools,
                                           RoleplayContextBudget budget,int maxTokens,
                                           boolean allowTruncateToolContent) {
        FitResult result = new FitResult();
        result.messages = copyMessages(source);
        result.availableChars = budget.effectiveLimit - budget.protocolReserve
                - Math.max(0,maxTokens) - estimateToolsChars(tools);
        if (fits(result.messages,result.availableChars)) {
            result.fits = true;
            result.estimatedChars = estimateMessagesChars(result.messages);
            return result;
        }
        result.removedToolPairs = removeOldToolPairs(result.messages,result.availableChars);
        result.estimatedChars = estimateMessagesChars(result.messages);
        if (result.estimatedChars <= result.availableChars) {
            result.fits = true;
            return result;
        }
        if (allowTruncateToolContent) {
            result.truncatedToolMessages = truncateToolContents(result.messages,result.availableChars);
            result.estimatedChars = estimateMessagesChars(result.messages);
        }
        result.fits = result.estimatedChars <= result.availableChars;
        return result;
    }

    static JSONArray copyMessages(JSONArray source) {
        JSONArray result = new JSONArray();
        if (source != null) result.addAll(source);
        return result;
    }

    private static boolean fits(JSONArray messages,long availableChars) {
        return estimateMessagesChars(messages) <= availableChars;
    }

    private static int removeOldToolPairs(JSONArray messages,long availableChars) {
        int removed = 0;
        while (estimateMessagesChars(messages) > availableChars) {
            List<int[]> groups = completeToolGroups(messages);
            if (groups.size() <= 1) break;
            int[] range = groups.get(0);
            for (int i = range[1] - 1; i >= range[0]; i--) messages.remove(i);
            removed++;
        }
        return removed;
    }

    private static List<int[]> completeToolGroups(JSONArray messages) {
        List<int[]> groups = new ArrayList<>();
        if (messages == null) return groups;
        for (int i = 0; i < messages.size(); i++) {
            Object item = messages.get(i);
            if (!(item instanceof JSONObject)) continue;
            JSONObject message = (JSONObject)item;
            if (!"assistant".equals(message.getString("role"))) continue;
            JSONArray calls = message.getJSONArray("tool_calls");
            if (calls == null || calls.isEmpty()) continue;
            Set<String> expected = new LinkedHashSet<>();
            for (Object call : calls) {
                if (!(call instanceof JSONObject)) continue;
                String id = ((JSONObject)call).getString("id");
                if (id != null && !id.trim().isEmpty()) expected.add(id.trim());
            }
            Set<String> actual = new LinkedHashSet<>();
            int j = i + 1;
            while (j < messages.size()) {
                Object next = messages.get(j);
                if (!(next instanceof JSONObject)
                        || !"tool".equals(((JSONObject)next).getString("role"))) break;
                String id = ((JSONObject)next).getString("tool_call_id");
                if (id != null && !id.trim().isEmpty()) actual.add(id.trim());
                j++;
            }
            if (j <= i + 1) continue;
            if (expected.isEmpty()) {
                if (j - i - 1 >= calls.size()) groups.add(new int[]{i,j});
            } else if (actual.containsAll(expected)) {
                groups.add(new int[]{i,j});
            }
        }
        return groups;
    }

    private static int truncateToolContents(JSONArray messages,long availableChars) {
        int changed = 0;
        for (int i = 0; i < messages.size() && estimateMessagesChars(messages) > availableChars; i++) {
            Object item = messages.get(i);
            if (!(item instanceof JSONObject)) continue;
            JSONObject original = (JSONObject)item;
            if (!"tool".equals(original.getString("role"))) continue;
            String content = original.getString("content");
            if (content == null || content.length() <= 64) continue;
            JSONObject copy = new JSONObject(true);
            copy.putAll(original);
            copy.put("content","{\"truncated\":true,\"reason\":\"上下文预算不足\"}");
            messages.set(i,copy);
            changed++;
        }
        return changed;
    }

    private static long textLength(String value) {
        return value == null ? 0L : value.length();
    }

    private static String stringValue(String value) {
        return value == null ? "" : value.trim();
    }
}
