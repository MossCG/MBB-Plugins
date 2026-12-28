package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Storage.StorageService;

import java.util.List;

/**
 * 角色数据库结构
 *
 * 负责建表、补列、索引和话题疲劳过期清理。
 */
public class RoleplaySchemaService {
    private final RoleplayService service;

    public RoleplaySchemaService(RoleplayService service) {
        this.service = service;
    }

    void initSchema() {
        service.storage().update("CREATE TABLE IF NOT EXISTS `"+RoleplayService.MSG_TABLE+"` ("
                + "`ID` INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "`messageID` INTEGER NOT NULL DEFAULT 0,"
                + "`groupID` INTEGER NOT NULL DEFAULT 0,"
                + "`userID` INTEGER NOT NULL DEFAULT 0,"
                + "`userName` TEXT NOT NULL DEFAULT '',"
                + "`messageTime` INTEGER NOT NULL DEFAULT 0,"
                + "`content` TEXT NOT NULL DEFAULT '',"
                + "`isBot` INTEGER NOT NULL DEFAULT 0"
                + ")");
        service.storage().update("CREATE TABLE IF NOT EXISTS `"+RoleplayService.MEMORY_TABLE+"` ("
                + "`ID` INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "`groupID` INTEGER NOT NULL DEFAULT 0,"
                + "`scopeType` TEXT NOT NULL DEFAULT 'global',"
                + "`scopeID` INTEGER NOT NULL DEFAULT 0,"
                + "`sourceGroupID` INTEGER NOT NULL DEFAULT 0,"
                + "`sourceChannel` TEXT NOT NULL DEFAULT 'group',"
                + "`visibility` TEXT NOT NULL DEFAULT 'shared',"
                + "`audience` TEXT NOT NULL DEFAULT 'shared',"
                + "`sourceType` TEXT NOT NULL DEFAULT '',"
                + "`sourceId` TEXT NOT NULL DEFAULT '',"
                + "`confidence` REAL NOT NULL DEFAULT 1,"
                + "`validFrom` INTEGER NOT NULL DEFAULT 0,"
                + "`validUntil` INTEGER NOT NULL DEFAULT 0,"
                + "`memoryType` TEXT NOT NULL DEFAULT '',"
                + "`subjectID` INTEGER NOT NULL DEFAULT 0,"
                + "`content` TEXT NOT NULL DEFAULT '',"
                + "`importance` INTEGER NOT NULL DEFAULT 1,"
                + "`eventTime` INTEGER NOT NULL DEFAULT 0,"
                + "`memoryStatus` TEXT NOT NULL DEFAULT 'active',"
                + "`supersededBy` INTEGER NOT NULL DEFAULT 0,"
                + "`updateTime` INTEGER NOT NULL DEFAULT 0"
                + ")");
        service.storage().update("CREATE TABLE IF NOT EXISTS `"+RoleplayService.STATE_TABLE+"` ("
                + "`ID` INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "`groupID` INTEGER NOT NULL DEFAULT 0 UNIQUE,"
                + "`shortSummary` TEXT NOT NULL DEFAULT '',"
                + "`lastMemoryTime` INTEGER NOT NULL DEFAULT 0,"
                + "`lastMemoryID` INTEGER NOT NULL DEFAULT 0,"
                + "`lastMergeTime` INTEGER NOT NULL DEFAULT 0,"
                + "`updateTime` INTEGER NOT NULL DEFAULT 0"
                + ")");
        ensureColumn(RoleplayService.STATE_TABLE,"lastMemoryID","INTEGER NOT NULL DEFAULT 0");
        ensureColumn(RoleplayService.STATE_TABLE,"lastMergeTime","INTEGER NOT NULL DEFAULT 0");
        ensureColumn(RoleplayService.MEMORY_TABLE,"eventTime","INTEGER NOT NULL DEFAULT 0");
        ensureColumn(RoleplayService.MEMORY_TABLE,"memoryStatus","TEXT NOT NULL DEFAULT 'active'");
        ensureColumn(RoleplayService.MEMORY_TABLE,"supersededBy","INTEGER NOT NULL DEFAULT 0");
        ensureColumn(RoleplayService.MEMORY_TABLE,"scopeType","TEXT NOT NULL DEFAULT 'global'");
        ensureColumn(RoleplayService.MEMORY_TABLE,"scopeID","INTEGER NOT NULL DEFAULT 0");
        ensureColumn(RoleplayService.MEMORY_TABLE,"sourceGroupID","INTEGER NOT NULL DEFAULT 0");
        ensureColumn(RoleplayService.MEMORY_TABLE,"sourceChannel","TEXT NOT NULL DEFAULT 'group'");
        ensureColumn(RoleplayService.MEMORY_TABLE,"visibility","TEXT NOT NULL DEFAULT 'shared'");
        ensureColumn(RoleplayService.MEMORY_TABLE,"audience","TEXT NOT NULL DEFAULT 'shared'");
        ensureColumn(RoleplayService.MEMORY_TABLE,"sourceType","TEXT NOT NULL DEFAULT ''");
        ensureColumn(RoleplayService.MEMORY_TABLE,"sourceId","TEXT NOT NULL DEFAULT ''");
        ensureColumn(RoleplayService.MEMORY_TABLE,"confidence","REAL NOT NULL DEFAULT 1");
        ensureColumn(RoleplayService.MEMORY_TABLE,"validFrom","INTEGER NOT NULL DEFAULT 0");
        ensureColumn(RoleplayService.MEMORY_TABLE,"validUntil","INTEGER NOT NULL DEFAULT 0");
        //旧数据保留原群号作为来源，新的长期记忆默认跨群可读。
        service.storage().update("UPDATE `"+RoleplayService.MEMORY_TABLE+"` SET "
                + "`scopeType`='global',`scopeID`=0,`sourceGroupID`=`groupID`,"
                + "`sourceChannel`='group',`visibility`='shared' "
                + "WHERE `scopeType` IS NULL OR `scopeType`='' OR `sourceGroupID`=0");
        service.storage().update("UPDATE `"+RoleplayService.MEMORY_TABLE+"` SET "
                + "`audience`='private-user' WHERE `visibility`='private'");
        service.storage().update("UPDATE `"+RoleplayService.MEMORY_TABLE+"` SET "
                + "`audience`='self' WHERE `visibility`='self'");
        service.storage().update("UPDATE `"+RoleplayService.MEMORY_TABLE+"` SET "
                + "`audience`='group' WHERE `visibility`='group'");
        service.storage().update("CREATE TABLE IF NOT EXISTS `"+RoleplayService.GROUP_TABLE+"` ("
                + "`ID` INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "`groupID` INTEGER NOT NULL DEFAULT 0 UNIQUE,"
                + "`enabled` INTEGER NOT NULL DEFAULT 0,"
                + "`contextToken` TEXT NOT NULL DEFAULT '',"
                + "`replyProfile` TEXT NOT NULL DEFAULT '',"
                + "`replyReviewEnabled` INTEGER NOT NULL DEFAULT -1,"
                + "`globalMemoryInjectEnabled` INTEGER NOT NULL DEFAULT 1,"
                + "`personaFile` TEXT NOT NULL DEFAULT '',"
                + "`maxConsecutiveOtherRoleMessages` INTEGER NOT NULL DEFAULT 0,"
                + "`updateTime` INTEGER NOT NULL DEFAULT 0"
                + ")");
        service.storage().update("CREATE TABLE IF NOT EXISTS `"+RoleplayService.CONTEXT_TABLE+"` ("
                + "`ID` INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "`groupID` INTEGER NOT NULL DEFAULT 0 UNIQUE,"
                + "`stateJson` TEXT NOT NULL DEFAULT '',"
                + "`lastMessageID` INTEGER NOT NULL DEFAULT 0,"
                + "`updateTime` INTEGER NOT NULL DEFAULT 0"
                + ")");
        service.storage().update("CREATE TABLE IF NOT EXISTS `"+RoleplayService.TOPIC_TABLE+"` ("
                + "`ID` INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "`groupID` INTEGER NOT NULL DEFAULT 0,"
                + "`topicKey` TEXT NOT NULL DEFAULT '',"
                + "`lastTime` INTEGER NOT NULL DEFAULT 0,"
                + "`count` INTEGER NOT NULL DEFAULT 0,"
                + "`selfCount` INTEGER NOT NULL DEFAULT 0,"
                + "`lastSelfTime` INTEGER NOT NULL DEFAULT 0,"
                + "`updateTime` INTEGER NOT NULL DEFAULT 0,"
                + "UNIQUE(`groupID`,`topicKey`)"
                + ")");
        service.storage().update("DELETE FROM `"+RoleplayService.TOPIC_TABLE+"` WHERE `updateTime`<?",
                System.currentTimeMillis() - Math.max(1,service.config().topicFatigueKeepHours) * 3600000L);
        ensureColumn(RoleplayService.GROUP_TABLE,"contextToken","TEXT NOT NULL DEFAULT ''");
        ensureColumn(RoleplayService.GROUP_TABLE,"replyProfile","TEXT NOT NULL DEFAULT ''");
        ensureColumn(RoleplayService.GROUP_TABLE,"replyReviewEnabled","INTEGER NOT NULL DEFAULT -1");
        ensureColumn(RoleplayService.GROUP_TABLE,"globalMemoryInjectEnabled","INTEGER NOT NULL DEFAULT 1");
        ensureColumn(RoleplayService.GROUP_TABLE,"personaFile","TEXT NOT NULL DEFAULT ''");
        ensureColumn(RoleplayService.GROUP_TABLE,"maxConsecutiveOtherRoleMessages","INTEGER NOT NULL DEFAULT 0");
        service.storage().update("CREATE INDEX IF NOT EXISTS `idx_plugin_mbb_roleplay_msg_group` ON `"+RoleplayService.MSG_TABLE+"` (`groupID`,`messageTime`)");
        service.storage().update("CREATE INDEX IF NOT EXISTS `idx_plugin_mbb_roleplay_memory_scope` "
                + "ON `"+RoleplayService.MEMORY_TABLE+"` (`scopeType`,`memoryStatus`,`updateTime`)");
        service.storage().update("CREATE INDEX IF NOT EXISTS `idx_plugin_mbb_roleplay_memory_audience` "
                + "ON `"+RoleplayService.MEMORY_TABLE+"` (`audience`,`memoryStatus`,`updateTime`)");
        service.storage().update("CREATE INDEX IF NOT EXISTS `idx_plugin_mbb_roleplay_context_update` "
                + "ON `"+RoleplayService.CONTEXT_TABLE+"` (`updateTime`)");
    }

    void ensureColumn(String table,String column,String definition) {
        ensureColumn(service.storage(),table,column,definition);
    }

    static void ensureColumn(StorageService storage,String table,String column,String definition) {
        List<JSONObject> columns = storage.query("PRAGMA table_info(`"+table+"`)");
        if (columns != null) {
            for (JSONObject item : columns) {
                String name = item.getString("name");
                if (column.equalsIgnoreCase(name == null ? "" : name)) return;
            }
        }
        storage.update("ALTER TABLE `"+table+"` ADD COLUMN `"+column+"` "+definition);
    }
}
