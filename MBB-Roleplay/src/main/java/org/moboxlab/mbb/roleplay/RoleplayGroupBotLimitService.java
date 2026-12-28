package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Storage.StorageService;

/**
 * 按群覆盖机器人互聊的连续回应上限。
 *
 * 0 表示继承全局 maxConsecutiveOtherRoleMessages，1 到 10 为群覆盖。
 */
public class RoleplayGroupBotLimitService {
    static final String COLUMN = "maxConsecutiveOtherRoleMessages";
    static final int INHERIT = 0;
    static final int MIN = 1;
    static final int MAX = 10;

    interface Backend {
        int globalLimit();

        int saved(long groupID);

        void save(long groupID,int value);

        JSONArray exportOverrides();

        void restoreOverrides(JSONArray values);
    }

    public static class Resolution {
        public long groupID;
        public int globalLimit;
        public int groupOverride = INHERIT;
        public int effectiveLimit;
        public String source = "global";
    }

    public static class OperationResult {
        public boolean success;
        public String message = "";
        public Resolution resolution;
    }

    private final Backend backend;

    public RoleplayGroupBotLimitService(RoleplayService service) {
        this(backend(service));
    }

    RoleplayGroupBotLimitService(Backend backend) {
        this.backend = backend;
    }

    public void reload() {
    }

    public Resolution resolve(long groupID) {
        Resolution result = new Resolution();
        result.groupID = groupID;
        result.globalLimit = clampGlobal(backend.globalLimit());
        result.groupOverride = groupID <= 0 ? INHERIT : normalizeOverride(backend.saved(groupID));
        if (result.groupOverride == INHERIT) {
            result.effectiveLimit = result.globalLimit;
            result.source = "global";
        } else {
            result.effectiveLimit = result.groupOverride;
            result.source = "group";
        }
        return result;
    }

    public int effectiveLimit(long groupID) {
        return resolve(groupID).effectiveLimit;
    }

    public JSONObject status(long groupID) {
        Resolution resolution = resolve(groupID);
        JSONObject result = new JSONObject(true);
        result.put("groupID",groupID);
        result.put("globalLimit",resolution.globalLimit);
        result.put("groupOverride",resolution.groupOverride);
        result.put("groupOverrideMode",resolution.groupOverride == INHERIT
                ? "inherit" : String.valueOf(resolution.groupOverride));
        result.put("effectiveLimit",resolution.effectiveLimit);
        result.put("source",resolution.source);
        return result;
    }

    public OperationResult set(long groupID,int limit) {
        OperationResult result = new OperationResult();
        if (groupID <= 0) {
            result.message = "请在群聊中使用。";
            return result;
        }
        if (limit < MIN || limit > MAX) {
            result.message = "次数必须在 1 到 10 之间。";
            return result;
        }
        backend.save(groupID,limit);
        result.success = true;
        result.resolution = resolve(groupID);
        result.message = "当前群机器人互聊连续回应上限已设置为："+limit;
        return result;
    }

    public OperationResult reset(long groupID) {
        OperationResult result = new OperationResult();
        if (groupID <= 0) {
            result.message = "请在群聊中使用。";
            return result;
        }
        backend.save(groupID,INHERIT);
        result.success = true;
        result.resolution = resolve(groupID);
        result.message = "当前群机器人互聊连续上限已恢复继承全局："+result.resolution.effectiveLimit;
        return result;
    }

    public JSONArray exportOverrides() {
        return backend.exportOverrides();
    }

    public void restoreOverrides(JSONArray values) {
        backend.restoreOverrides(values);
    }

    static int normalizeOverride(int value) {
        return value >= MIN && value <= MAX ? value : INHERIT;
    }

    static int clampGlobal(int value) {
        return Math.max(MIN,Math.min(MAX,value));
    }

    private static Backend backend(final RoleplayService service) {
        return new Backend() {
            @Override
            public int globalLimit() {
                return service.config().maxConsecutiveOtherRoleMessages;
            }

            @Override
            public int saved(long groupID) {
                JSONObject row = storage(service).queryOne(
                        "SELECT `"+COLUMN+"` FROM `"+RoleplayService.GROUP_TABLE+"` WHERE `groupID`=?",
                        groupID);
                return row == null ? INHERIT : normalizeOverride(row.getIntValue(COLUMN));
            }

            @Override
            public void save(long groupID,int value) {
                long now = System.currentTimeMillis();
                int safeValue = normalizeOverride(value);
                storage(service).insert("INSERT OR IGNORE INTO `"+RoleplayService.GROUP_TABLE+"` "
                                +"(`groupID`,`enabled`,`"+COLUMN+"`,`updateTime`) VALUES (?,?,?,?)",
                        groupID,0,safeValue,now);
                storage(service).update("UPDATE `"+RoleplayService.GROUP_TABLE+"` SET `"
                                +COLUMN+"`=?,`updateTime`=? WHERE `groupID`=?",
                        safeValue,now,groupID);
            }

            @Override
            public JSONArray exportOverrides() {
                JSONArray result = new JSONArray();
                java.util.List<JSONObject> rows = storage(service).query(
                        "SELECT `groupID`,`"+COLUMN+"` FROM `"+RoleplayService.GROUP_TABLE+"` "
                                +"WHERE `"+COLUMN+"` BETWEEN 1 AND 10 ORDER BY `groupID` ASC");
                if (rows == null) return result;
                for (JSONObject row : rows) {
                    JSONObject item = new JSONObject(true);
                    item.put("groupID",row.getLongValue("groupID"));
                    item.put("maxConsecutiveOtherRoleMessages",row.getIntValue(COLUMN));
                    result.add(item);
                }
                return result;
            }

            @Override
            public void restoreOverrides(JSONArray values) {
                storage(service).update("UPDATE `"+RoleplayService.GROUP_TABLE+"` SET `"
                        +COLUMN+"`=0");
                if (values == null) return;
                for (Object object : values) {
                    if (!(object instanceof JSONObject)) continue;
                    JSONObject item = (JSONObject)object;
                    long groupID = item.getLongValue("groupID");
                    int value = normalizeOverride(item.getIntValue(COLUMN));
                    if (groupID > 0 && value != INHERIT) save(groupID,value);
                }
            }
        };
    }

    private static StorageService storage(RoleplayService service) {
        return service.storage();
    }
}
