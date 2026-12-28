package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.PluginService;
import org.moboxlab.moboxbot.API.Storage.StorageService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按群维护角色回复模型覆盖。
 *
 * 显式覆盖用于该群所有文本推理与上下文链路；视觉、向量、私聊和非群后台任务保持各自配置。
 */
public class RoleplayGroupReplyProfileService {
    static final String COLUMN = "replyProfile";
    static final int MAX_PROFILE_NAME_LENGTH = 80;
    private static final long CATALOG_TTL_MILLIS = 30000L;
    private static final long WARN_INTERVAL_MILLIS = 10L * 60000L;
    private static final int MAX_WARNING_KEYS = 1024;

    interface Backend {
        String defaultProfile();

        String savedProfile(long groupID);

        void saveProfile(long groupID,String profile);

        JSONObject aiStatus();

        void warn(String message);

        long now();

        long globalTokenLimit();

        long minimumContextWindow(long groupID);
    }

    public static class ProfileContext {
        public final String provider;
        public final int contextWindow;

        ProfileContext(String provider,int contextWindow) {
            this.provider = provider == null ? "" : provider.trim();
            this.contextWindow = Math.max(0,contextWindow);
        }
    }

    public static class Resolution {
        public String savedProfile = "";
        public String effectiveProfile = "";
        public String source = "default";
        public boolean fallback;
        public String reason = "";
        public int defaultContextWindow;
        public int savedContextWindow;
        public int effectiveContextWindow;
        public long globalTokenLimit;
        public long effectiveTokenLimit;
        public boolean contextWindowKnown;
        public boolean windowTooSmall;
        public String contextStateProfile = "";
    }

    public static class OperationResult {
        public boolean success;
        public String message = "";
        public Resolution resolution;
    }

    private static class Catalog {
        private final Map<String,ProfileContext> profiles = new LinkedHashMap<>();
    }

    private final Backend backend;
    private final Map<String,Long> warningTimes = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();
    private volatile Catalog catalog;
    private volatile long catalogTime;
    private final Map<Long,Long> minimumContextWindowCache = new ConcurrentHashMap<>();

    public RoleplayGroupReplyProfileService(RoleplayService service) {
        this(backend(service));
    }

    RoleplayGroupReplyProfileService(Backend backend) {
        this.backend = backend;
    }

    public void reload() {
        catalog = null;
        catalogTime = 0L;
        minimumContextWindowCache.clear();
        warningTimes.clear();
    }

    public void invalidateContextWindowCache(long groupID) {
        minimumContextWindowCache.remove(groupID);
    }

    public Resolution resolve(long groupID) {
        return resolve(groupID,catalog(false));
    }

    private Resolution resolve(long groupID,Catalog current) {
        String configured = serviceDefault();
        String saved = groupID <= 0 ? "" : normalizeStored(backend.savedProfile(groupID));
        long global = Math.max(1L,backend.globalTokenLimit());
        ProfileContext defaultInfo = current == null ? null : current.profiles.get(configured);
        ProfileContext savedInfo = current == null || saved.isEmpty() ? null : current.profiles.get(saved);
        Resolution result = new Resolution();
        result.savedProfile = saved;
        result.defaultContextWindow = defaultInfo == null ? 0 : defaultInfo.contextWindow;
        result.savedContextWindow = savedInfo == null ? 0 : savedInfo.contextWindow;
        result.globalTokenLimit = global;
        if (saved.isEmpty()) {
            applyEffective(result,configured,defaultInfo,global,"default","");
            result.windowTooSmall = isKnownWindowTooSmall(result,groupID);
            return result;
        }
        if (current == null) {
            //无法读取 MBB-AI 列表时不能判定 profile 已删除，保留群覆盖交给原调用链处理。
            result.effectiveProfile = saved;
            result.effectiveContextWindow = 0;
            result.effectiveTokenLimit = global;
            result.contextStateProfile = saved;
            result.source = "group";
            return result;
        }
        if (savedInfo == null) {
            return fallbackToDefault(result,groupID,configured,defaultInfo,global,
                    "已保存 profile 当前不存在");
        }
        if (!supportedProvider(savedInfo.provider)) {
            return fallbackToDefault(result,groupID,configured,defaultInfo,global,
                    "已保存 profile 的 provider 当前不受支持");
        }
        if (savedInfo.contextWindow <= 0) {
            return fallbackToDefault(result,groupID,configured,defaultInfo,global,
                    "已保存 profile 未配置有效的 contextWindow");
        }
        if (savedInfo.contextWindow < minimumContextWindow(groupID)) {
            return fallbackToDefault(result,groupID,configured,defaultInfo,global,
                    "已保存 profile 的 contextWindow 过小");
        }
        applyEffective(result,saved,savedInfo,global,"group",saved);
        return result;
    }

    private Resolution fallbackToDefault(Resolution result,long groupID,String configured,
                                         ProfileContext defaultInfo,long global,String reason) {
        applyEffective(result,configured,defaultInfo,global,"default-fallback","");
        result.fallback = true;
        result.reason = reason;
        result.windowTooSmall = isKnownWindowTooSmall(result,groupID);
        warnFallback(groupID,result.savedProfile,reason);
        return result;
    }

    private void applyEffective(Resolution result,String profileName,ProfileContext info,
                                long global,String source,String stateProfile) {
        int window = info == null ? 0 : info.contextWindow;
        result.effectiveProfile = profileName;
        result.effectiveContextWindow = window;
        result.contextWindowKnown = window > 0;
        result.effectiveTokenLimit = RoleplayContextBudget.effectiveLimit(global,window);
        result.source = source;
        result.contextStateProfile = stateProfile == null ? "" : stateProfile;
    }

    private boolean isKnownWindowTooSmall(Resolution resolution,long groupID) {
        return resolution.effectiveContextWindow > 0
                && resolution.effectiveContextWindow < minimumContextWindow(groupID);
    }

    public JSONObject status(long groupID) {
        Catalog live = catalog(true);
        Resolution resolution = resolve(groupID,live);
        JSONObject result = new JSONObject(true);
        result.put("defaultProfile",serviceDefault());
        result.put("defaultContextWindow",resolution.defaultContextWindow);
        result.put("savedProfile",resolution.savedProfile);
        result.put("savedContextWindow",resolution.savedContextWindow);
        result.put("effectiveProfile",resolution.effectiveProfile);
        result.put("effectiveContextWindow",resolution.effectiveContextWindow);
        result.put("contextWindowKnown",resolution.contextWindowKnown);
        result.put("globalTokenLimit",resolution.globalTokenLimit);
        result.put("effectiveTokenLimit",resolution.effectiveTokenLimit);
        result.put("source",resolution.source);
        result.put("fallback",resolution.fallback);
        result.put("reason",resolution.reason);
        result.put("windowTooSmall",resolution.windowTooSmall);
        result.put("available",live != null);
        JSONArray names = new JSONArray();
        if (live != null) names.addAll(live.profiles.keySet());
        result.put("profiles",names);
        return result;
    }

    public OperationResult set(long groupID,String profile) {
        OperationResult result = new OperationResult();
        if (groupID <= 0) {
            result.message = "只能在群聊中设置群文本推理模型";
            return result;
        }
        String name = normalizeProfileName(profile);
        if (name.isEmpty()) {
            result.message = "缺少 profile 名称";
            return result;
        }
        if (name.length() > MAX_PROFILE_NAME_LENGTH || containsControlCharacter(name)) {
            result.message = "profile 名称无效或超过 "+MAX_PROFILE_NAME_LENGTH+" 个字符";
            return result;
        }
        synchronized (writeLock) {
            Catalog live = catalog(true);
            if (live == null) {
                result.message = "无法读取 MBB-AI 的 profile 列表，未修改当前群设置";
                return result;
            }
            ProfileContext info = live.profiles.get(name);
            if (info == null) {
                result.message = "MBB-AI 中没有 profile："+name;
                return result;
            }
            if (!supportedProvider(info.provider)) {
                result.message = "profile "+name+" 使用了当前不支持的 provider："+info.provider;
                return result;
            }
            if (info.contextWindow <= 0) {
                result.message = "profile "+name+" 未配置有效的 contextWindow，"
                        +"请先在 MBB-AI profiles.json 中补充后再试；当前群设置未修改";
                return result;
            }
            long minimum = minimumContextWindow(groupID);
            if (info.contextWindow < minimum) {
                result.message = "profile "+name+" 的 contextWindow="+info.contextWindow
                        +" Token 过小，当前配置至少需要 "+minimum
                        +" Token；当前群设置未修改";
                return result;
            }
            backend.saveProfile(groupID,name);
            clearGroupWarnings(groupID);
            result.success = true;
            result.message = "当前群文本推理模型已设置为："+name;
            result.resolution = resolve(groupID,live);
            return result;
        }
    }

    public OperationResult reset(long groupID) {
        OperationResult result = new OperationResult();
        if (groupID <= 0) {
            result.message = "只能在群聊中恢复默认群文本推理模型";
            return result;
        }
        synchronized (writeLock) {
            backend.saveProfile(groupID,"");
            clearGroupWarnings(groupID);
            result.success = true;
            result.resolution = resolve(groupID);
            result.message = "当前群文本推理模型已恢复默认："+result.resolution.effectiveProfile;
            return result;
        }
    }

    public String effectiveProfile(long groupID) {
        return resolve(groupID).effectiveProfile;
    }

    /**
     * 解析群级文本操作实际使用的 profile。
     *
     * 未设置群覆盖时保留调用点自己的专用 fallback；显式覆盖有效时优先使用群模型，
     * 覆盖运行失效时沿用统一 resolve 的默认回退语义。
     */
    public String operationProfile(long groupID,String fallbackProfile) {
        String fallback = normalizeProfileName(fallbackProfile);
        if (fallback.isEmpty()) fallback = serviceDefault();
        if (groupID <= 0L) return fallback;
        String saved = normalizeStored(backend.savedProfile(groupID));
        if (saved.isEmpty()) return fallback;
        Resolution resolution = resolve(groupID);
        if (resolution.savedProfile.isEmpty()) return fallback;
        return normalizeProfileName(resolution.effectiveProfile).isEmpty()
                ? serviceDefault() : resolution.effectiveProfile;
    }

    public ProfileContext profileContext(String profileName) {
        String name = normalizeProfileName(profileName);
        Catalog current = catalog(false);
        ProfileContext info = current == null ? null : current.profiles.get(name);
        return info == null ? new ProfileContext("",0) : new ProfileContext(info.provider,info.contextWindow);
    }

    public static String isolateSessionId(String baseSessionId,String effectiveProfile) {
        String base = baseSessionId == null ? "" : baseSessionId.trim();
        if (base.isEmpty()) return "";
        String profile = normalizeProfileName(effectiveProfile);
        return base+"-profile-"+RoleplayAiMetadata.fingerprint(profile);
    }

    static boolean supportedProvider(String provider) {
        String value = provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
        return value.isEmpty() || "openai".equals(value);
    }

    static String normalizeProfileName(String profile) {
        return profile == null ? "" : profile.trim();
    }

    private String normalizeStored(String value) {
        String name = normalizeProfileName(value);
        if (name.length() > MAX_PROFILE_NAME_LENGTH || containsControlCharacter(name)) return "";
        return name;
    }

    private boolean containsControlCharacter(String value) {
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (current < 32 || current == 127) return true;
        }
        return false;
    }

    private long minimumContextWindow(long groupID) {
        Long cached = minimumContextWindowCache.get(groupID);
        if (cached != null && cached > 0L) return cached;
        long computed = Math.max(1L,backend.minimumContextWindow(groupID));
        minimumContextWindowCache.put(groupID,computed);
        return computed;
    }

    private Catalog catalog(boolean force) {
        long now = backend.now();
        Catalog current = catalog;
        if (!force && current != null) {
            long elapsed = now - catalogTime;
            if (elapsed >= 0L && elapsed < CATALOG_TTL_MILLIS) return current;
        }
        try {
            Catalog loaded = parseCatalog(backend.aiStatus());
            if (loaded != null) {
                catalog = loaded;
                catalogTime = now;
            }
            return loaded;
        } catch (Exception e) {
            return null;
        }
    }

    private Catalog parseCatalog(JSONObject status) {
        if (status == null || !status.getBooleanValue("status")) return null;
        JSONArray profiles = status.getJSONArray("profiles");
        if (profiles == null) return null;
        Catalog loaded = new Catalog();
        for (Object item : profiles) {
            if (!(item instanceof JSONObject)) continue;
            JSONObject profile = (JSONObject)item;
            String name = normalizeProfileName(profile.getString("name"));
            if (name.isEmpty() || name.length() > MAX_PROFILE_NAME_LENGTH
                    || containsControlCharacter(name)) continue;
            loaded.profiles.put(name,new ProfileContext(profile.getString("provider"),
                    parseWindow(profile.get("contextWindow"))));
        }
        //空数组是有效结果，表示 MBB-AI 当前没有任何可用 profile。
        return loaded;
    }

    private static int parseWindow(Object value) {
        if (value == null || value instanceof Boolean) return 0;
        try {
            long window = value instanceof Number
                    ? ((Number)value).longValue() : Long.parseLong(String.valueOf(value).trim());
            return window > 0L && window <= Integer.MAX_VALUE ? (int)window : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private String serviceDefault() {
        String value = normalizeProfileName(backend.defaultProfile());
        return value.isEmpty() ? "default" : value;
    }

    private void warnFallback(long groupID,String profile,String reason) {
        String key = warningKey(groupID,profile);
        long now = backend.now();
        Long previous = warningTimes.get(key);
        if (previous != null) {
            long elapsed = now - previous;
            if (elapsed >= 0L && elapsed < WARN_INTERVAL_MILLIS) return;
        }
        if (warningTimes.size() >= MAX_WARNING_KEYS) warningTimes.clear();
        warningTimes.put(key,now);
        backend.warn("[模型] 群"+groupID+" 保存的 profile "+profile+" 不可用（"+reason
                +"），本轮回退配置默认 "+serviceDefault()+"；群覆盖保留并将在 profile 恢复后继续生效");
    }

    private void clearGroupWarnings(long groupID) {
        String prefix = groupID+"|";
        for (String key : new ArrayList<>(warningTimes.keySet())) {
            if (key != null && key.startsWith(prefix)) warningTimes.remove(key);
        }
    }

    private String warningKey(long groupID,String profile) {
        return groupID+"|"+(profile == null ? "" : profile);
    }

    private static Backend backend(final RoleplayService service) {
        return new Backend() {
            @Override
            public String defaultProfile() {
                return service.safe(service.config().aiProfile);
            }

            @Override
            public String savedProfile(long groupID) {
                JSONObject row = storage(service).queryOne(
                        "SELECT `"+COLUMN+"` FROM `"+RoleplayService.GROUP_TABLE+"` WHERE `groupID`=?",
                        groupID);
                return row == null ? "" : service.safe(row.getString(COLUMN));
            }

            @Override
            public void saveProfile(long groupID,String profile) {
                long now = now();
                if (profile == null || profile.isEmpty()) {
                    storage(service).update("UPDATE `"+RoleplayService.GROUP_TABLE+"` SET `"
                                    +COLUMN+"`='',`updateTime`=? WHERE `groupID`=?",
                            now,groupID);
                    return;
                }
                storage(service).insert("INSERT OR IGNORE INTO `"+RoleplayService.GROUP_TABLE+"` "
                                +"(`groupID`,`enabled`,`contextToken`,`"+COLUMN+"`,`updateTime`) "
                                +"VALUES (?,?,?,?,?)",
                        groupID,0,"","",now);
                storage(service).update("UPDATE `"+RoleplayService.GROUP_TABLE+"` SET `"
                                +COLUMN+"`=?,`updateTime`=? WHERE `groupID`=?",
                        profile,now,groupID);
            }

            @Override
            public JSONObject aiStatus() {
                PluginService ai = service.plugin().getServer().getPluginManager().getService("MBB-AI");
                if (ai == null) return null;
                try {
                    return ai.call("status",new JSONObject(true));
                } catch (Exception e) {
                    return null;
                }
            }

            @Override
            public void warn(String message) {
                service.plugin().getLogger().sendWarn(message);
            }

            @Override
            public long now() {
                return System.currentTimeMillis();
            }

            @Override
            public long globalTokenLimit() {
                return service.config().conversationContextTokenLimit;
            }

            @Override
            public long minimumContextWindow(long groupID) {
                String stable = service.promptAssembler().buildStableSystemPrompt(groupID);
                return RoleplayContextBudget.minimumRequiredWindow(service.config(),stable.length());
            }
        };
    }

    private static StorageService storage(RoleplayService service) {
        return service.storage();
    }
}
