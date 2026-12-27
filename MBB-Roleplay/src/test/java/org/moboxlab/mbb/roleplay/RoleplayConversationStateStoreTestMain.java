package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Plugin;
import org.moboxlab.moboxbot.API.Storage.StorageService;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 群回复 profile 独立压缩状态、旧 channel 状态兼容及备份恢复测试。
 */
public class RoleplayConversationStateStoreTestMain {
    public static void main(String[] args) throws Exception {
        Class.forName("org.sqlite.JDBC");
        Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        try {
            MemoryStorage storage = new MemoryStorage(connection);
            storage.update("CREATE TABLE `"+RoleplayConversationContextService.CHANNEL_TABLE+"` ("
                    + "`ID` INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "`profile` TEXT NOT NULL DEFAULT '',"
                    + "`channelType` TEXT NOT NULL DEFAULT '',"
                    + "`channelID` INTEGER NOT NULL DEFAULT 0,"
                    + "`summary` TEXT NOT NULL DEFAULT '',"
                    + "`compactedThroughID` INTEGER NOT NULL DEFAULT 0,"
                    + "`turnKey` TEXT NOT NULL DEFAULT '',"
                    + "`turnSeq` INTEGER NOT NULL DEFAULT 0,"
                    + "`updateTime` INTEGER NOT NULL DEFAULT 0,"
                    + "UNIQUE(`profile`,`channelType`,`channelID`))");
            final StorageService service = storage;
            RoleplayConversationStateStore.Backend backend = new RoleplayConversationStateStore.Backend() {
                @Override
                public StorageService storage() {
                    return service;
                }

                @Override
                public String roleName() {
                    return "aris";
                }

                @Override
                public long now() {
                    return 1000L;
                }
            };
            RoleplayConversationStateStore store = new RoleplayConversationStateStore(backend);
            store.init();

            store.ensureLegacy("group",123L);
            store.saveCompaction("group",123L,"","默认大模型摘要",100L);
            store.saveCompaction("group",123L,"small-32k","小窗口摘要",500L);
            store.saveCompaction("group",123L,"alt-64k","备用模型摘要",300L);

            check("默认大模型摘要".equals(store.summary("group",123L,"")),
                    "覆盖 profile 压缩不得改写默认大模型摘要");
            check(store.compactedThroughID("group",123L,"") == 100L,
                    "覆盖 profile 压缩不得改写默认大模型游标");
            check("小窗口摘要".equals(store.summary("group",123L,"small-32k"))
                            && store.compactedThroughID("group",123L,"small-32k") == 500L,
                    "显式群覆盖 profile 应使用独立摘要与游标");
            check("备用模型摘要".equals(store.summary("group",123L,"alt-64k"))
                            && store.compactedThroughID("group",123L,"alt-64k") == 300L,
                    "不同覆盖 profile 的压缩状态必须互相隔离");

            String legacyToken = store.contextToken("group",123L,"");
            String smallToken = store.contextToken("group",123L,"small-32k");
            String altToken = store.contextToken("group",123L,"alt-64k");
            check("group-123-100".equals(legacyToken),"旧默认状态 contextToken 必须保持兼容");
            check(!legacyToken.equals(smallToken) && !smallToken.equals(altToken)
                            && smallToken.contains("-ctx-"),
                    "覆盖 profile 的 contextToken 和记忆去重轮次必须隔离");

            RoleplayConversationStateStore restarted = new RoleplayConversationStateStore(backend);
            restarted.init();
            check(restarted.compactedThroughID("group",123L,"small-32k") == 500L,
                    "重启后覆盖 profile 的压缩游标应保留");

            JSONArray exported = store.exportProfileStates();
            check(exported != null && exported.size() == 2,
                    "上下文备份应包含所有显式覆盖 profile 的压缩状态");
            store.saveCompaction("group",123L,"small-32k","已变化摘要",900L);
            store.restoreProfileStates(exported);
            check("小窗口摘要".equals(store.summary("group",123L,"small-32k"))
                            && store.compactedThroughID("group",123L,"small-32k") == 500L,
                    "恢复带 profileStates 的备份应还原独立压缩状态");
            check(store.compactedThroughID("group",123L,"") == 100L,
                    "恢复覆盖 profile 状态不得破坏默认 channel 状态");

            store.restoreProfileStates(null);
            check(store.compactedThroughID("group",123L,"small-32k") == 0L
                            && "".equals(store.summary("group",123L,"small-32k")),
                    "恢复旧备份时缺少 profileStates 应清空覆盖状态而不报错");
            check(store.compactedThroughID("group",123L,"") == 100L,
                    "恢复旧备份后默认 channel 状态仍应存在");

            store.saveCompaction("group",123L,"small-32k","再次压缩",700L);
            store.deleteChannelStates("group",123L);
            check(store.compactedThroughID("group",123L,"small-32k") == 0L,
                    "清空频道压缩状态必须删除该频道全部 profile 状态");
        } finally {
            connection.close();
        }
    }

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static class MemoryStorage implements StorageService {
        private final Connection connection;

        MemoryStorage(Connection connection) {
            this.connection = connection;
        }

        @Override
        public String get(Plugin plugin,String key) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void set(Plugin plugin,String key,String value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void remove(Plugin plugin,String key) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<JSONObject> query(String sql,Object... params) {
            List<JSONObject> result = new ArrayList<>();
            try {
                PreparedStatement statement = connection.prepareStatement(sql);
                try {
                    bind(statement,params);
                    ResultSet set = statement.executeQuery();
                    try {
                        ResultSetMetaData meta = set.getMetaData();
                        while (set.next()) {
                            JSONObject row = new JSONObject(true);
                            for (int i = 1; i <= meta.getColumnCount(); i++) {
                                row.put(meta.getColumnLabel(i),set.getObject(i));
                            }
                            result.add(row);
                        }
                    } finally {
                        set.close();
                    }
                } finally {
                    statement.close();
                }
                return result;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public JSONObject queryOne(String sql,Object... params) {
            List<JSONObject> rows = query(sql,params);
            return rows.isEmpty() ? null : rows.get(0);
        }

        @Override
        public int update(String sql,Object... params) {
            try {
                PreparedStatement statement = connection.prepareStatement(sql);
                try {
                    bind(statement,params);
                    return statement.executeUpdate();
                } finally {
                    statement.close();
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public long insert(String sql,Object... params) {
            try {
                PreparedStatement statement = connection.prepareStatement(
                        sql,Statement.RETURN_GENERATED_KEYS);
                try {
                    bind(statement,params);
                    if (statement.executeUpdate() <= 0) return 0L;
                    ResultSet keys = statement.getGeneratedKeys();
                    try {
                        return keys.next() ? keys.getLong(1) : 0L;
                    } finally {
                        keys.close();
                    }
                } finally {
                    statement.close();
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        private void bind(PreparedStatement statement,Object... params) throws Exception {
            if (params == null) return;
            for (int i = 0; i < params.length; i++) statement.setObject(i + 1,params[i]);
        }
    }
}
