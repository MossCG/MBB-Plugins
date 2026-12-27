package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Storage.StorageService;

/**
 * 追加式会话的摘要与压缩游标存储。
 *
 * 默认未覆盖群继续使用旧 channel 表；显式群模型覆盖使用按 replyProfile 隔离的状态表。
 */
public class RoleplayConversationStateStore {
    static final String PROFILE_STATE_TABLE = "plugin_mbb_roleplay_conversation_profile_state";

    interface Backend {
        StorageService storage();

        String roleName();

        long now();
    }

    private final Backend backend;

    public RoleplayConversationStateStore(RoleplayService service) {
        this(new Backend() {
            @Override
            public StorageService storage() {
                return service.storage();
            }

            @Override
            public String roleName() {
                return service.getRoleName();
            }

            @Override
            public long now() {
                return System.currentTimeMillis();
            }
        });
    }

    RoleplayConversationStateStore(Backend backend) {
        this.backend = backend;
    }

    void init() {
        storage().update("CREATE TABLE IF NOT EXISTS `"+PROFILE_STATE_TABLE+"` ("
                + "`ID` INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "`profile` TEXT NOT NULL DEFAULT '',"
                + "`replyProfile` TEXT NOT NULL DEFAULT '',"
                + "`channelType` TEXT NOT NULL DEFAULT '',"
                + "`channelID` INTEGER NOT NULL DEFAULT 0,"
                + "`summary` TEXT NOT NULL DEFAULT '',"
                + "`compactedThroughID` INTEGER NOT NULL DEFAULT 0,"
                + "`updateTime` INTEGER NOT NULL DEFAULT 0,"
                + "UNIQUE(`profile`,`replyProfile`,`channelType`,`channelID`)"
                + ")");
        storage().update("CREATE INDEX IF NOT EXISTS `idx_plugin_mbb_roleplay_context_profile_state` "
                + "ON `"+PROFILE_STATE_TABLE+"` (`profile`,`replyProfile`,`channelType`,`channelID`)");
    }

    JSONObject legacyRow(String channelType,long channelID) {
        return storage().queryOne("SELECT * FROM `"
                        +RoleplayConversationContextService.CHANNEL_TABLE+"` WHERE `profile`=? "
                        +"AND `channelType`=? AND `channelID`=?",
                roleName(),channelType,channelID);
    }

    void ensureLegacy(String channelType,long channelID) {
        if (legacyRow(channelType,channelID) != null) return;
        storage().insert("INSERT OR IGNORE INTO `"
                        +RoleplayConversationContextService.CHANNEL_TABLE+"` "
                        +"(`profile`,`channelType`,`channelID`,`summary`,`compactedThroughID`,`updateTime`) "
                        +"VALUES (?,?,?,'',0,?)",
                roleName(),channelType,channelID,backend.now());
    }

    JSONObject state(String channelType,long channelID,String contextProfile) {
        String profile = normalizeContextProfile(contextProfile);
        if (profile.isEmpty()) {
            ensureLegacy(channelType,channelID);
            return legacyRow(channelType,channelID);
        }
        JSONObject row = profileStateRow(channelType,channelID,profile);
        if (row != null) return row;
        storage().insert("INSERT OR IGNORE INTO `"+PROFILE_STATE_TABLE+"` "
                        +"(`profile`,`replyProfile`,`channelType`,`channelID`,`summary`,"
                        +"`compactedThroughID`,`updateTime`) VALUES (?,?,?,?,'',0,?)",
                roleName(),profile,channelType,channelID,backend.now());
        return profileStateRow(channelType,channelID,profile);
    }

    JSONObject stateIfExists(String channelType,long channelID,String contextProfile) {
        String profile = normalizeContextProfile(contextProfile);
        return profile.isEmpty()
                ? legacyRow(channelType,channelID)
                : profileStateRow(channelType,channelID,profile);
    }

    String summary(String channelType,long channelID,String contextProfile) {
        JSONObject row = stateIfExists(channelType,channelID,contextProfile);
        return row == null ? "" : safe(row.getString("summary"));
    }

    long compactedThroughID(String channelType,long channelID,String contextProfile) {
        JSONObject row = stateIfExists(channelType,channelID,contextProfile);
        return row == null ? 0L : row.getLongValue("compactedThroughID");
    }

    String contextToken(String channelType,long channelID,String contextProfile) {
        long through = compactedThroughID(channelType,channelID,contextProfile);
        String token = channelType+"-"+channelID+"-"+through;
        String profile = normalizeContextProfile(contextProfile);
        if (!profile.isEmpty()) {
            token += "-ctx-"+RoleplayAiMetadata.fingerprint(profile);
        }
        return token;
    }

    void saveCompaction(String channelType,long channelID,String contextProfile,
                        String summary,long compactedThroughID) {
        String profile = normalizeContextProfile(contextProfile);
        long now = backend.now();
        if (profile.isEmpty()) {
            ensureLegacy(channelType,channelID);
            storage().update("UPDATE `"+RoleplayConversationContextService.CHANNEL_TABLE+"` SET "
                            +"`summary`=?,`compactedThroughID`=?,`updateTime`=? WHERE `profile`=? "
                            +"AND `channelType`=? AND `channelID`=?",
                    summary,compactedThroughID,now,roleName(),channelType,channelID);
            return;
        }
        state(channelType,channelID,profile);
        storage().update("UPDATE `"+PROFILE_STATE_TABLE+"` SET `summary`=?,"
                        +"`compactedThroughID`=?,`updateTime`=? WHERE `profile`=? "
                        +"AND `replyProfile`=? AND `channelType`=? AND `channelID`=?",
                summary,compactedThroughID,now,roleName(),profile,channelType,channelID);
    }

    void deleteChannelStates(String channelType,long channelID) {
        storage().update("DELETE FROM `"+PROFILE_STATE_TABLE+"` WHERE `profile`=? "
                +"AND `channelType`=? AND `channelID`=?",roleName(),channelType,channelID);
    }

    void deleteAllProfileStatesForRole() {
        storage().update("DELETE FROM `"+PROFILE_STATE_TABLE+"` WHERE `profile`=?",roleName());
    }

    JSONArray exportProfileStates() {
        JSONArray result = new JSONArray();
        java.util.List<JSONObject> rows = storage().query(
                "SELECT * FROM `"+PROFILE_STATE_TABLE+"` WHERE `profile`=? ORDER BY `ID` ASC",
                roleName());
        if (rows == null) return result;
        for (JSONObject row : rows) {
            JSONObject item = new JSONObject(true);
            item.put("replyProfile",row.getString("replyProfile"));
            item.put("channelType",row.getString("channelType"));
            item.put("channelID",row.getLongValue("channelID"));
            item.put("summary",row.getString("summary"));
            item.put("compactedThroughID",row.getLongValue("compactedThroughID"));
            item.put("updateTime",row.getLongValue("updateTime"));
            result.add(item);
        }
        return result;
    }

    void restoreProfileStates(JSONArray states) {
        deleteAllProfileStatesForRole();
        if (states == null) return;
        for (Object object : states) {
            if (!(object instanceof JSONObject)) continue;
            JSONObject item = (JSONObject)object;
            String replyProfile = normalizeContextProfile(item.getString("replyProfile"));
            String channelType = safe(item.getString("channelType"));
            long channelID = item.getLongValue("channelID");
            if (replyProfile.isEmpty() || channelType.isEmpty() || channelID <= 0) continue;
            storage().insert("INSERT OR REPLACE INTO `"+PROFILE_STATE_TABLE+"` "
                            +"(`profile`,`replyProfile`,`channelType`,`channelID`,`summary`,"
                            +"`compactedThroughID`,`updateTime`) VALUES (?,?,?,?,?,?,?)",
                    roleName(),replyProfile,channelType,channelID,safe(item.getString("summary")),
                    item.getLongValue("compactedThroughID"),item.getLongValue("updateTime"));
        }
    }

    private JSONObject profileStateRow(String channelType,long channelID,String contextProfile) {
        return storage().queryOne("SELECT * FROM `"+PROFILE_STATE_TABLE+"` WHERE `profile`=? "
                        +"AND `replyProfile`=? AND `channelType`=? AND `channelID`=?",
                roleName(),contextProfile,channelType,channelID);
    }

    private String roleName() {
        return backend.roleName() == null ? "" : backend.roleName();
    }

    private StorageService storage() {
        return backend.storage();
    }

    private static String normalizeContextProfile(String value) {
        return value == null ? "" : value.trim();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
