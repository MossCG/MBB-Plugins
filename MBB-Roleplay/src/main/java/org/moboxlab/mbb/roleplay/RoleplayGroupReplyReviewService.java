package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Storage.StorageService;

/**
 * 按群维护回复复核层开关。
 *
 * 未设置覆盖时跟随全局 replyReviewEnable；群覆盖只影响该群的回复复核。
 */
public class RoleplayGroupReplyReviewService {
    static final String COLUMN = "replyReviewEnabled";
    static final int INHERIT = -1;
    static final int OFF = 0;
    static final int ON = 1;

    interface Backend {
        boolean globalEnabled();

        int savedOverride(long groupID);

        void saveOverride(long groupID,int value);

        JSONArray exportOverrides();

        void restoreOverrides(JSONArray overrides);
    }

    public static class Resolution {
        public long groupID;
        public boolean globalEnabled;
        public int groupOverride = INHERIT;
        public boolean effectiveEnabled;
        public String source = "global";
    }

    public static class OperationResult {
        public boolean success;
        public String message = "";
        public Resolution resolution;
    }

    private final Backend backend;

    public RoleplayGroupReplyReviewService(RoleplayService service) {
        this(backend(service));
    }

    RoleplayGroupReplyReviewService(Backend backend) {
        this.backend = backend;
    }

    public void reload() {
        //当前没有缓存，群覆盖每次从群表读取。
    }

    public Resolution resolve(long groupID) {
        Resolution result = new Resolution();
        result.groupID = groupID;
        result.globalEnabled = backend.globalEnabled();
        result.groupOverride = groupID <= 0 ? INHERIT : normalizeOverride(backend.savedOverride(groupID));
        if (result.groupOverride == INHERIT) {
            result.effectiveEnabled = result.globalEnabled;
            result.source = "global";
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
        result.put("status",true);
        result.put("groupID",groupID);
        result.put("globalEnabled",resolution.globalEnabled);
        result.put("groupOverride",resolution.groupOverride);
        result.put("groupOverrideMode",modeText(resolution.groupOverride));
        result.put("effectiveEnabled",resolution.effectiveEnabled);
        result.put("source",resolution.source);
        return result;
    }

    public OperationResult set(long groupID,boolean enabled) {
        OperationResult result = new OperationResult();
        if (groupID <= 0) {
            result.message = "请在群聊中使用。";
            return result;
        }
        backend.saveOverride(groupID,enabled ? ON : OFF);
        result.success = true;
        result.resolution = resolve(groupID);
        result.message = enabled ? "当前群回复复核层已开启。" : "当前群回复复核层已关闭。";
        return result;
    }

    public JSONArray exportOverrides() {
        return backend.exportOverrides();
    }

    public void restoreOverrides(JSONArray overrides) {
        backend.restoreOverrides(overrides);
    }

    static int normalizeOverride(int value) {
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
            public boolean globalEnabled() {
                return service.config().replyReviewEnable;
            }

            @Override
            public int savedOverride(long groupID) {
                JSONObject row = storage(service).queryOne(
                        "SELECT `"+COLUMN+"` FROM `"+RoleplayService.GROUP_TABLE+"` WHERE `groupID`=?",
                        groupID);
                return row == null ? INHERIT : normalizeOverride(row.getIntValue(COLUMN));
            }

            @Override
            public void saveOverride(long groupID,int value) {
                long now = System.currentTimeMillis();
                storage(service).insert("INSERT OR IGNORE INTO `"+RoleplayService.GROUP_TABLE+"` "
                                +"(`groupID`,`enabled`,`replyReviewEnabled`,`updateTime`) VALUES (?,?,?,?)",
                        groupID,0,normalizeOverride(value),now);
                storage(service).update("UPDATE `"+RoleplayService.GROUP_TABLE+"` SET "
                                +"`replyReviewEnabled`=?,`updateTime`=? WHERE `groupID`=?",
                        normalizeOverride(value),now,groupID);
            }

            @Override
            public JSONArray exportOverrides() {
                JSONArray result = new JSONArray();
                java.util.List<JSONObject> rows = storage(service).query(
                        "SELECT `groupID`,`"+COLUMN+"` FROM `"+RoleplayService.GROUP_TABLE+"` "
                                +"WHERE `"+COLUMN+"` IN (?,?) ORDER BY `groupID` ASC",OFF,ON);
                if (rows == null) return result;
                for (JSONObject row : rows) {
                    JSONObject item = new JSONObject(true);
                    item.put("groupID",row.getLongValue("groupID"));
                    item.put("replyReviewEnabled",row.getIntValue(COLUMN));
                    result.add(item);
                }
                return result;
            }

            @Override
            public void restoreOverrides(JSONArray overrides) {
                storage(service).update("UPDATE `"+RoleplayService.GROUP_TABLE+"` SET `"
                        +COLUMN+"`=? WHERE `"+COLUMN+"` IN (?,?)",INHERIT,OFF,ON);
                if (overrides == null) return;
                for (Object object : overrides) {
                    if (!(object instanceof JSONObject)) continue;
                    JSONObject item = (JSONObject)object;
                    long groupID = item.getLongValue("groupID");
                    int value = normalizeOverride(item.getIntValue("replyReviewEnabled"));
                    if (groupID <= 0L || value == INHERIT) continue;
                    saveOverride(groupID,value);
                }
            }
        };
    }
    private static StorageService storage(RoleplayService service) {
        return service.storage();
    }
}
