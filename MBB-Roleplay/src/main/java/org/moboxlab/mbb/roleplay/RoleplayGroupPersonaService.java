package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Storage.StorageService;

import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按群解析并缓存 persona 覆盖。
 *
 * 群覆盖只改变该群后续使用的角色设定和语料；底层记忆、上下文表仍沿用全局角色命名空间。
 */
public class RoleplayGroupPersonaService {
    static final String COLUMN = "personaFile";
    private static final long WARN_INTERVAL_MILLIS = 10L * 60000L;
    private static final int MAX_FILE_NAME_LENGTH = 120;

    interface Backend {
        String saved(long groupID);

        void save(long groupID,String fileName);

        JSONArray exportOverrides();

        void restoreOverrides(JSONArray values);

        File file(String fileName);

        RoleplayPersona load(String fileName) throws Exception;

        void warn(String message);

        long now();

        default void invalidateContextWindow(long groupID) {
        }
    }

    public static class Resolution {
        public long groupID;
        public String globalFile = "";
        public String globalPersonaName = "";
        public String savedFile = "";
        public String effectiveFile = "";
        public RoleplayPersona persona;
        public boolean fallback;
        public String source = "global";
        public String reason = "";
    }

    public static class OperationResult {
        public boolean success;
        public String message = "";
        public Resolution resolution;
    }

    private static class CachedPersona {
        String fileName = "";
        long lastModified;
        long length;
        boolean valid;
        RoleplayPersona persona;
        String reason = "";
    }

    private final Backend backend;
    private final Object writeLock = new Object();
    private final Map<Long,String> overrides = new ConcurrentHashMap<>();
    private final Map<Long,CachedPersona> cache = new ConcurrentHashMap<>();
    private final Map<String,Long> warningTimes = new ConcurrentHashMap<>();
    private volatile RoleplayConfig config;
    private volatile RoleplayPersona globalPersona;
    private volatile boolean loaded;

    public RoleplayGroupPersonaService(RoleplayService service) {
        this(backend(service));
    }

    RoleplayGroupPersonaService(Backend backend) {
        this.backend = backend;
    }

    public void reload(RoleplayConfig config,RoleplayPersona globalPersona) {
        this.config = config;
        this.globalPersona = globalPersona;
        synchronized (writeLock) {
            cache.clear();
            warningTimes.clear();
            overrides.clear();
            JSONArray rows = backend.exportOverrides();
            if (rows != null) {
                for (Object object : rows) {
                    if (!(object instanceof JSONObject)) continue;
                    JSONObject item = (JSONObject)object;
                    long groupID = item.getLongValue("groupID");
                    String file = normalize(item.getString(COLUMN));
                    if (groupID > 0 && safeFileName(file)) overrides.put(groupID,file);
                }
            }
            loaded = true;
        }
    }

    public RoleplayPersona persona(long groupID) {
        return resolve(groupID).persona;
    }

    public String effectiveFile(long groupID) {
        return resolve(groupID).effectiveFile;
    }

    public Resolution resolve(long groupID) {
        ensureLoaded();
        RoleplayPersona global = global();
        String globalFile = globalFile();
        Resolution result = new Resolution();
        result.groupID = groupID;
        result.globalFile = globalFile;
        result.globalPersonaName = global.name == null ? "" : global.name;
        result.persona = global;
        result.effectiveFile = globalFile;
        if (groupID <= 0) return result;
        String saved = normalize(overrides.get(groupID));
        result.savedFile = saved;
        if (saved.isEmpty()) return result;
        if (!safeFileName(saved)) {
            return fallback(result,global,globalFile,"保存的文件名不安全");
        }
        File file = backend.file(saved);
        if (file == null || !file.isFile()) {
            cache.remove(groupID);
            backend.invalidateContextWindow(groupID);
            return fallback(result,global,globalFile,"文件不存在或不是普通文件");
        }
        long lastModified = file.lastModified();
        long length = file.length();
        CachedPersona cached = cache.get(groupID);
        if (cached != null && saved.equals(cached.fileName)
                && lastModified == cached.lastModified && length == cached.length) {
            if (cached.valid && cached.persona != null) {
                result.persona = cached.persona;
                result.effectiveFile = saved;
                result.source = "group";
                return result;
            }
            return fallback(result,global,globalFile,cached.reason);
        }
        backend.invalidateContextWindow(groupID);
        try {
            RoleplayPersona loadedPersona = backend.load(saved);
            if (loadedPersona == null || normalize(loadedPersona.name).isEmpty()) {
                throw new IllegalArgumentException("缺少有效 name");
            }
            CachedPersona updated = new CachedPersona();
            updated.fileName = saved;
            updated.lastModified = lastModified;
            updated.length = length;
            updated.valid = true;
            updated.persona = loadedPersona;
            cache.put(groupID,updated);
            clearWarning(groupID);
            result.persona = loadedPersona;
            result.effectiveFile = saved;
            result.source = "group";
            return result;
        } catch (Exception e) {
            String reason = safeMessage(e);
            CachedPersona failed = new CachedPersona();
            failed.fileName = saved;
            failed.lastModified = lastModified;
            failed.length = length;
            failed.valid = false;
            failed.reason = reason;
            cache.put(groupID,failed);
            return fallback(result,global,globalFile,reason);
        }
    }

    public OperationResult set(long groupID,String fileName) {
        OperationResult result = new OperationResult();
        if (groupID <= 0) {
            result.message = "请在群聊中使用。";
            return result;
        }
        String name = normalize(fileName);
        if (!safeFileName(name)) {
            result.message = "persona 文件名无效：只允许插件数据目录下的单层 .json 文件。";
            return result;
        }
        File file = backend.file(name);
        if (file == null || !file.isFile() || file.isDirectory()) {
            result.message = "找不到 persona 文件："+name;
            return result;
        }
        RoleplayPersona loadedPersona;
        try {
            loadedPersona = backend.load(name);
            if (loadedPersona == null || normalize(loadedPersona.name).isEmpty()) {
                throw new IllegalArgumentException("缺少有效 name");
            }
        } catch (Exception e) {
            result.message = "persona 文件无效："+name+"（"+safeMessage(e)+"）";
            return result;
        }
        synchronized (writeLock) {
            backend.save(groupID,name);
            overrides.put(groupID,name);
            CachedPersona cached = new CachedPersona();
            cached.fileName = name;
            cached.lastModified = file.lastModified();
            cached.length = file.length();
            cached.valid = true;
            cached.persona = loadedPersona;
            cache.put(groupID,cached);
            clearWarning(groupID);
            backend.invalidateContextWindow(groupID);
            result.success = true;
            result.resolution = resolve(groupID);
            result.message = "当前群 persona 已设置为："+name+"（"+loadedPersona.name+"）";
            return result;
        }
    }

    public OperationResult reset(long groupID) {
        OperationResult result = new OperationResult();
        if (groupID <= 0) {
            result.message = "请在群聊中使用。";
            return result;
        }
        synchronized (writeLock) {
            backend.save(groupID,"");
            overrides.remove(groupID);
            cache.remove(groupID);
            clearWarning(groupID);
            backend.invalidateContextWindow(groupID);
            result.success = true;
            result.resolution = resolve(groupID);
            result.message = "当前群 persona 已恢复继承全局："+result.resolution.effectiveFile
                    +"（"+result.resolution.persona.name+"）";
            return result;
        }
    }

    public JSONObject status(long groupID) {
        Resolution resolution = resolve(groupID);
        JSONObject result = new JSONObject(true);
        result.put("groupID",groupID);
        result.put("globalPersonaFile",resolution.globalFile);
        result.put("globalPersonaName",resolution.globalPersonaName);
        result.put("groupPersonaFile",resolution.savedFile);
        result.put("effectivePersonaFile",resolution.effectiveFile);
        result.put("effectivePersonaName",resolution.persona == null ? "" : resolution.persona.name);
        result.put("source",resolution.source);
        result.put("fallback",resolution.fallback);
        result.put("reason",resolution.reason);
        return result;
    }

    public JSONArray exportOverrides() {
        return backend.exportOverrides();
    }

    public void restoreOverrides(JSONArray values) {
        backend.restoreOverrides(values);
        synchronized (writeLock) {
            loaded = false;
            overrides.clear();
            cache.clear();
            warningTimes.clear();
        }
    }

    static boolean safeFileName(String fileName) {
        String name = normalize(fileName);
        if (name.isEmpty() || name.length() > MAX_FILE_NAME_LENGTH) return false;
        if (name.contains("/") || name.contains("\\") || name.contains("..")) return false;
        if (!name.toLowerCase(java.util.Locale.ROOT).endsWith(".json")) return false;
        if (!new File(name).getName().equals(name)) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 32 || c == ':' || c == '*' || c == '?' || c == '"'
                    || c == '<' || c == '>' || c == '|') return false;
        }
        return true;
    }

    private Resolution fallback(Resolution result,RoleplayPersona global,String globalFile,String reason) {
        String safeReason = normalize(reason).isEmpty() ? "文件不可用" : normalize(reason);
        result.persona = global;
        result.effectiveFile = globalFile;
        result.source = "default-fallback";
        result.fallback = true;
        result.reason = safeReason;
        warnFallback(result.groupID,result.savedFile,globalFile,safeReason);
        return result;
    }

    private void warnFallback(long groupID,String file,String globalFile,String reason) {
        String key = groupID+"|"+file+"|"+reason;
        long now = backend.now();
        Long previous = warningTimes.get(key);
        if (previous != null) {
            long elapsed = now - previous;
            if (elapsed >= 0L && elapsed < WARN_INTERVAL_MILLIS) return;
        }
        if (warningTimes.size() > 2048) warningTimes.clear();
        warningTimes.put(key,now);
        backend.warn("[角色] 群"+groupID+" 的 persona 覆盖 "+file+" 不可用（"+reason
                +"），已回退全局 persona "+globalFile+"；群覆盖保留，文件恢复后自动继续生效");
    }

    private void clearWarning(long groupID) {
        String prefix = groupID+"|";
        for (String key : new java.util.ArrayList<>(warningTimes.keySet())) {
            if (key != null && key.startsWith(prefix)) warningTimes.remove(key);
        }
    }

    private void ensureLoaded() {
        if (loaded) return;
        synchronized (writeLock) {
            if (loaded) return;
            loaded = true;
            overrides.clear();
            JSONArray rows = backend.exportOverrides();
            if (rows == null) return;
            for (Object object : rows) {
                if (!(object instanceof JSONObject)) continue;
                JSONObject item = (JSONObject)object;
                long groupID = item.getLongValue("groupID");
                String file = normalize(item.getString(COLUMN));
                if (groupID > 0 && safeFileName(file)) overrides.put(groupID,file);
            }
        }
    }

    private RoleplayPersona global() {
        if (globalPersona != null) return globalPersona;
        globalPersona = new RoleplayPersona();
        return globalPersona;
    }

    private String globalFile() {
        return config == null ? "persona-aris.json" : normalize(config.personaFile);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    private static String safeMessage(Throwable error) {
        if (error == null) return "未知错误";
        String message = normalize(error.getMessage());
        return message.isEmpty() ? error.getClass().getSimpleName() : message;
    }

    private static Backend backend(final RoleplayService service) {
        return new Backend() {
            @Override
            public String saved(long groupID) {
                JSONObject row = storage(service).queryOne(
                        "SELECT `"+COLUMN+"` FROM `"+RoleplayService.GROUP_TABLE+"` WHERE `groupID`=?",
                        groupID);
                return row == null ? "" : normalize(row.getString(COLUMN));
            }

            @Override
            public void save(long groupID,String fileName) {
                long now = System.currentTimeMillis();
                storage(service).insert("INSERT OR IGNORE INTO `"+RoleplayService.GROUP_TABLE+"` "
                                +"(`groupID`,`enabled`,`"+COLUMN+"`,`updateTime`) VALUES (?,?,?,?)",
                        groupID,0,normalize(fileName),now);
                storage(service).update("UPDATE `"+RoleplayService.GROUP_TABLE+"` SET `"
                                +COLUMN+"`=?,`updateTime`=? WHERE `groupID`=?",
                        normalize(fileName),now,groupID);
            }

            @Override
            public JSONArray exportOverrides() {
                JSONArray result = new JSONArray();
                java.util.List<JSONObject> rows = storage(service).query(
                        "SELECT `groupID`,`"+COLUMN+"` FROM `"+RoleplayService.GROUP_TABLE+"` "
                                +"WHERE `"+COLUMN+"`<>'' ORDER BY `groupID` ASC");
                if (rows == null) return result;
                for (JSONObject row : rows) {
                    JSONObject item = new JSONObject(true);
                    item.put("groupID",row.getLongValue("groupID"));
                    item.put(COLUMN,row.getString(COLUMN));
                    result.add(item);
                }
                return result;
            }

            @Override
            public void restoreOverrides(JSONArray values) {
                storage(service).update("UPDATE `"+RoleplayService.GROUP_TABLE+"` SET `"
                        +COLUMN+"`=''");
                if (values == null) return;
                for (Object object : values) {
                    if (!(object instanceof JSONObject)) continue;
                    JSONObject item = (JSONObject)object;
                    long groupID = item.getLongValue("groupID");
                    String file = normalize(item.getString(COLUMN));
                    if (groupID > 0 && safeFileName(file)) save(groupID,file);
                }
            }

            @Override
            public File file(String fileName) {
                String name = normalize(fileName);
                if (!safeFileName(name)) return null;
                try {
                    File root = new File(service.plugin().getDataFolder()).getCanonicalFile();
                    File file = new File(root,name).getCanonicalFile();
                    return root.equals(file.getParentFile()) ? file : null;
                } catch (Exception e) {
                    return null;
                }
            }

            @Override
            public RoleplayPersona load(String fileName) throws Exception {
                return RoleplayPersona.loadValidated(service.plugin(),fileName);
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
            public void invalidateContextWindow(long groupID) {
                service.groupReplyProfileService().invalidateContextWindowCache(groupID);
            }
        };
    }

    private static StorageService storage(RoleplayService service) {
        return service.storage();
    }
}
