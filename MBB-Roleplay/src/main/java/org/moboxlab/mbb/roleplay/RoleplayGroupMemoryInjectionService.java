package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Storage.StorageService;

/**
 * 按群控制跨群/全局记忆的提示词注入与主动检索可见性。
 *
 * 只影响读路径；群记忆、全局永久记忆学习和后台合并仍照常写入。
 */
public class RoleplayGroupMemoryInjectionService {
    static final String COLUMN = "globalMemoryInjectEnabled";
    static final int INHERIT = -1;
    static final int OFF = 0;
    static final int ON = 1;

    interface Backend {
        Integer saved(long groupID);

        void save(long groupID,int value);

        JSONArray exportAll();

        void restoreAll(JSONArray values);
    }

    public static class Resolution {
        public long groupID;
        public boolean globalDefaultEnabled = true;
        public int groupOverride = INHERIT;
        public boolean effectiveEnabled = true;
        public String source = "default";
    }

    public static class OperationResult {
        public boolean success;
        public String message = "";
        public Resolution resolution;
    }

    private final Backend backend;

    public RoleplayGroupMemoryInjectionService(RoleplayService service) {
        this(backend(service));
    }

    RoleplayGroupMemoryInjectionService(Backend backend) {
        this.backend = backend;
    }

    public void reload() {
        //群开关每次从群表读取，避免批量记忆写入后产生缓存一致性问题。
    }

    public Resolution resolve(long groupID) {
        Resolution result = new Resolution();
        result.groupID = groupID;
        if (groupID <= 0) {
            result.effectiveEnabled = true;
            result.source = "global";
            return result;
        }
        Integer saved = backend.saved(groupID);
        result.groupOverride = saved == null ? INHERIT : normalize(saved);
        if (result.groupOverride == INHERIT) {
            result.effectiveEnabled = true;
            result.source = "default";
        } else {
            result.effectiveEnabled = result.groupOverride == ON;
            result.source = "group";
        }
        return result;
    }

    public boolean effectiveEnabled(long groupID) {
        return resolve(groupID).effectiveEnabled;
    }

    public JSONObject status(long groupID) {
        Resolution resolution = resolve(groupID);
        JSONObject result = new JSONObject(true);
        result.put("groupID",groupID);
        result.put("globalDefaultEnabled",true);
        result.put("groupOverride",resolution.groupOverride);
        result.put("groupOverrideMode",modeText(resolution.groupOverride));
        result.put("effectiveEnabled",resolution.effectiveEnabled);
        result.put("source",resolution.source);
        result.put("preserved","当前群上下文、个人印象、好友档案、群记忆与工具记忆保留");
        return result;
    }

    public OperationResult set(long groupID,boolean enabled) {
        OperationResult result = new OperationResult();
        if (groupID <= 0) {
            result.message = "请在群聊中使用。";
            return result;
        }
        backend.save(groupID,enabled ? ON : OFF);
        result.success = true;
        result.resolution = resolve(groupID);
        result.message = enabled
                ? "当前群已允许注入跨群/全局记忆。"
                : "当前群已关闭跨群/全局记忆注入；个人印象、好友档案和群内记忆保留。";
        return result;
    }

    public JSONArray exportOverrides() {
        return backend.exportAll();
    }

    public void restoreOverrides(JSONArray values) {
        backend.restoreAll(values);
    }

    static int normalize(int value) {
        return value == OFF || value == ON ? value : INHERIT;
    }

    static String modeText(int value) {
        if (value == ON) return "on";
        if (value == OFF) return "off";
        return "inherit";
    }

    private static Backend backend(final RoleplayService service) {
        return new Backend() {
            @Override
            public Integer saved(long groupID) {
                JSONObject row = storage(service).queryOne(
                        "SELECT `"+COLUMN+"` FROM `"+RoleplayService.GROUP_TABLE+"` WHERE `groupID`=?",
                        groupID);
                return row == null ? null : normalize(row.getIntValue(COLUMN));
            }

            @Override
            public void save(long groupID,int value) {
                long now = System.currentTimeMillis();
                storage(service).insert("INSERT OR IGNORE INTO `"+RoleplayService.GROUP_TABLE+"` "
                                +"(`groupID`,`enabled`,`"+COLUMN+"`,`updateTime`) VALUES (?,?,?,?)",
                        groupID,0,normalize(value),now);
                storage(service).update("UPDATE `"+RoleplayService.GROUP_TABLE+"` SET `"
                                +COLUMN+"`=?,`updateTime`=? WHERE `groupID`=?",
                        normalize(value),now,groupID);
            }

            @Override
            public JSONArray exportAll() {
                JSONArray result = new JSONArray();
                java.util.List<JSONObject> rows = storage(service).query(
                        "SELECT `groupID`,`"+COLUMN+"` FROM `"+RoleplayService.GROUP_TABLE+"` "
                                +"ORDER BY `groupID` ASC");
                if (rows == null) return result;
                for (JSONObject row : rows) {
                    JSONObject item = new JSONObject(true);
                    item.put("groupID",row.getLongValue("groupID"));
                    item.put("enabled",row.getIntValue(COLUMN) != OFF);
                    result.add(item);
                }
                return result;
            }

            @Override
            public void restoreAll(JSONArray values) {
                storage(service).update("UPDATE `"+RoleplayService.GROUP_TABLE+"` SET `"
                        +COLUMN+"`=1");
                if (values == null) return;
                for (Object object : values) {
                    if (!(object instanceof JSONObject)) continue;
                    JSONObject item = (JSONObject)object;
                    long groupID = item.getLongValue("groupID");
                    if (groupID <= 0) continue;
                    save(groupID,item.getBooleanValue("enabled") ? ON : OFF);
                }
            }
        };
    }

    private static StorageService storage(RoleplayService service) {
        return service.storage();
    }
}
