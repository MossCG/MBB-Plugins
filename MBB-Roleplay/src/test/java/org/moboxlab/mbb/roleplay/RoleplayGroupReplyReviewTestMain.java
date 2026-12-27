package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.moboxlab.moboxbot.API.Plugin;
import org.moboxlab.moboxbot.API.Storage.StorageService;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 群回复复核开关、命令状态、关闭门控、旧库补列与备份还原测试。
 */
public class RoleplayGroupReplyReviewTestMain {
    private static final long GROUP_A = 111L;
    private static final long GROUP_B = 222L;

    public static void main(String[] args) throws Exception {
        testDefaultAndOverrideIsolation();
        testReloadPersistenceAndPrivateScope();
        testInvalidStoredOverrideAndStatus();
        testDisabledReviewShortCircuit();
        testPokeSanitizedBeforeDisabledReview();
        testOldDatabaseMigration();
        testWiringAndBackupPaths();
    }

    private static void testDefaultAndOverrideIsolation() {
        FakeBackend backend = new FakeBackend(true);
        RoleplayGroupReplyReviewService service = new RoleplayGroupReplyReviewService(backend);
        RoleplayGroupReplyReviewService.Resolution resolution = service.resolve(GROUP_A);
        check(resolution.effectiveEnabled && "global".equals(resolution.source),
                "未覆盖群应默认继承全局开启");

        RoleplayGroupReplyReviewService.OperationResult off = service.set(GROUP_A,false);
        check(off.success && off.resolution != null && !off.resolution.effectiveEnabled
                        && "group".equals(off.resolution.source),
                "off 应只关闭本群并标记来源为本群覆盖");
        check(service.resolve(GROUP_A).groupOverride == RoleplayGroupReplyReviewService.OFF,
                "off 未保存为群覆盖值 0");
        check(service.effectiveEnabled(GROUP_B),
                "一个群关闭复核不得影响其他群");

        RoleplayGroupReplyReviewService.OperationResult on = service.set(GROUP_B,true);
        check(on.success && on.resolution.effectiveEnabled,
                "on 应开启当前群覆盖");
        check(service.resolve(GROUP_A).groupOverride == RoleplayGroupReplyReviewService.OFF
                        && service.resolve(GROUP_B).groupOverride == RoleplayGroupReplyReviewService.ON,
                "不同群的复核覆盖必须互相独立");

        JSONArray exported = service.exportOverrides();
        check(exported.size() == 2,"备份应导出所有显式群覆盖");
        service.set(GROUP_A,true);
        service.set(GROUP_B,false);
        service.restoreOverrides(exported);
        check(service.resolve(GROUP_A).groupOverride == RoleplayGroupReplyReviewService.OFF
                        && service.resolve(GROUP_B).groupOverride == RoleplayGroupReplyReviewService.ON,
                "恢复备份应还原显式群覆盖且不影响未覆盖群");
    }

    private static void testReloadPersistenceAndPrivateScope() {
        FakeBackend backend = new FakeBackend(true);
        RoleplayGroupReplyReviewService service = new RoleplayGroupReplyReviewService(backend);
        service.set(GROUP_A,false);
        service.reload();
        check(!service.effectiveEnabled(GROUP_A),"reload 后群覆盖应继续生效");

        RoleplayGroupReplyReviewService restarted = new RoleplayGroupReplyReviewService(backend);
        check(!restarted.effectiveEnabled(GROUP_A),"重启后群覆盖应持久保留");

        backend.globalEnabled = false;
        check(!restarted.effectiveEnabled(0L),
                "私聊/非群聊应只跟随全局配置，不受任何群覆盖影响");
        check(restarted.set(GROUP_B,true).success && restarted.effectiveEnabled(GROUP_B),
                "群显式开启应能覆盖全局关闭");
        check(!restarted.effectiveEnabled(0L),
                "群覆盖开启后私聊仍应跟随全局关闭");
        backend.globalEnabled = true;
        check(restarted.effectiveEnabled(GROUP_B) && restarted.effectiveEnabled(GROUP_A) == false,
                "全局配置变化时显式群覆盖应保持自身值");
    }

    private static void testInvalidStoredOverrideAndStatus() {
        FakeBackend backend = new FakeBackend(true);
        backend.overrides.put(GROUP_A,99);
        RoleplayGroupReplyReviewService service = new RoleplayGroupReplyReviewService(backend);
        RoleplayGroupReplyReviewService.Resolution resolution = service.resolve(GROUP_A);
        check(resolution.effectiveEnabled && "global".equals(resolution.source)
                        && resolution.groupOverride == RoleplayGroupReplyReviewService.INHERIT,
                "旧库或损坏覆盖值应安全回退为跟随全局");

        JSONObject status = service.status(GROUP_A);
        check(status.getBooleanValue("globalEnabled") && status.getBooleanValue("effectiveEnabled")
                        && "inherit".equals(status.getString("groupOverrideMode"))
                        && "global".equals(status.getString("source")),
                "status JSON 应返回全局、本群覆盖、实际状态和来源");
        String text = RoleplayReplyReviewCommandHandler.formatStatus(status);
        check(text.contains("全局配置：开启") && text.contains("本群覆盖：跟随全局")
                        && text.contains("实际状态：开启") && text.contains("来源：全局配置"),
                "status 文本不符合预期");

        backend.overrides.put(GROUP_A,RoleplayGroupReplyReviewService.OFF);
        status = service.status(GROUP_A);
        text = RoleplayReplyReviewCommandHandler.formatStatus(status);
        check(text.contains("本群覆盖：关闭（覆盖全局）")
                        && text.contains("实际状态：关闭") && text.contains("来源：本群覆盖"),
                "关闭覆盖状态的文本不正确");
    }

    private static void testDisabledReviewShortCircuit() {
        final int[] calls = new int[]{0};
        RoleplayReplyReviewService review = new RoleplayReplyReviewService(null,
                new RoleplayReplyReviewService.ReviewSwitch() {
                    @Override
                    public boolean enabled(long groupID) {
                        calls[0]++;
                        return false;
                    }
                });
        RoleplayReplyReviewService.Result result = review.review(
                GROUP_A,1001L,"当前消息","原文保持不变",null,3);
        check(calls[0] == 1,"复核开关应按当前群检查一次");
        check("原文保持不变".equals(result.text) && result.score == 100,
                "关闭复核后必须直接返回原文，不能访问 AI 服务或执行复核改写");
    }

    private static void testPokeSanitizedBeforeDisabledReview() {
        final int[] switchChecks = new int[]{0};
        RoleplayReplyReviewService review = new RoleplayReplyReviewService(null,
                new RoleplayReplyReviewService.ReviewSwitch() {
                    @Override
                    public boolean enabled(long groupID) {
                        switchChecks[0]++;
                        return false;
                    }
                });
        String cleaned = RoleplayPokeService.cleanPokeDraft(null,"桃井",
                "桃井：（叹气）*摇头* 我才没有");
        check("我才没有".equals(cleaned),
                "戳一戳在复核前必须清除角色名前缀、舞台动作和旁白标记");
        RoleplayReplyReviewService.Result result = review.review(
                GROUP_A,1001L,"当前消息",cleaned,null,1);
        check(switchChecks[0] == 1,"reply-review off 时门控应检查一次");
        check(cleaned.equals(result.text),
                "reply-review off 时戳一戳必须沿用已清洗原文且不访问复核 AI");
    }

    private static void testOldDatabaseMigration() throws Exception {
        Class.forName("org.sqlite.JDBC");
        Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:");
        try {
            MemoryStorage storage = new MemoryStorage(connection);
            storage.update("CREATE TABLE `"+RoleplayService.GROUP_TABLE+"` ("
                    + "`ID` INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "`groupID` INTEGER NOT NULL DEFAULT 0 UNIQUE,"
                    + "`enabled` INTEGER NOT NULL DEFAULT 0,"
                    + "`contextToken` TEXT NOT NULL DEFAULT '',"
                    + "`replyProfile` TEXT NOT NULL DEFAULT '',"
                    + "`updateTime` INTEGER NOT NULL DEFAULT 0)");
            storage.update("INSERT INTO `"+RoleplayService.GROUP_TABLE+"` "
                    +"(`groupID`,`enabled`,`contextToken`,`replyProfile`,`updateTime`) VALUES (?,?,?,?,?)",
                    GROUP_A,1,"token-keep","profile-keep",1234L);
            RoleplaySchemaService.ensureColumn(storage,RoleplayService.GROUP_TABLE,
                    RoleplayGroupReplyReviewService.COLUMN,"INTEGER NOT NULL DEFAULT -1");
            RoleplaySchemaService.ensureColumn(storage,RoleplayService.GROUP_TABLE,
                    RoleplayGroupReplyReviewService.COLUMN,"INTEGER NOT NULL DEFAULT -1");
            JSONObject row = storage.queryOne("SELECT * FROM `"+RoleplayService.GROUP_TABLE
                    +"` WHERE `groupID`=?",GROUP_A);
            check(row != null && row.getIntValue("replyReviewEnabled") == -1,
                    "旧群表补列后现有群应默认继承全局配置");
            check(row.getIntValue("enabled") == 1 && "token-keep".equals(row.getString("contextToken"))
                            && "profile-keep".equals(row.getString("replyProfile")),
                    "旧库补列不得改动群开关、上下文 token 或回复模型");
        } finally {
            connection.close();
        }
    }

    private static void testWiringAndBackupPaths() {
        String reviewSource = readSource("RoleplayReplyReviewService.java");
        int switchIndex = reviewSource.indexOf("reviewSwitch.enabled(groupID)");
        int aiServiceIndex = reviewSource.indexOf("getService(\"MBB-AI\")");
        int aiCallIndex = reviewSource.indexOf("ai.call(\"chat\"");
        check(switchIndex >= 0 && switchIndex < aiServiceIndex && aiServiceIndex < aiCallIndex,
                "关闭复核后必须在获取 MBB-AI 和发送复核请求之前返回原文");

        String executor = readSource("RoleplayReplyExecutor.java");
        int sanitizeIndex = executor.indexOf("RoleplayReplySanitizer.clean");
        int reviewIndex = executor.indexOf("getReplyReviewService().review");
        int sendIndex = executor.indexOf("messageSender().sendReply");
        check(sanitizeIndex >= 0 && sanitizeIndex < reviewIndex && reviewIndex < sendIndex,
                "结构解析、去舞台化清洗和发送前安全路径必须保留在复核关闭路径上");
        check(countOf(executor,"getReplyReviewService().review") >= 2,
                "普通回复和合批回复都必须经过中央复核入口");
        String poke = readSource("RoleplayPokeService.java");
        int pokeCleanBefore = poke.indexOf("String text = cleanPokeDraft(");
        int pokeReview = poke.indexOf("getReplyReviewService()");
        int pokeCleanAfter = poke.indexOf("text = cleanPokeDraft(",
                pokeCleanBefore + "String text = cleanPokeDraft(".length());
        check(pokeCleanBefore >= 0 && pokeCleanBefore < pokeReview && pokeReview < pokeCleanAfter
                        && poke.contains("normalizePokeReply(text)"),
                "戳一戳必须先本地清洗，再经过复核门控；改写后再次清洗并保留短回复处理");

        String sender = readSource("RoleplayMessageSender.java");
        check(sender.contains("normalizeSentencePeriods")
                        && sender.contains("splitReply(reply)")
                        && sender.contains("filterReplyLinks(groupID,text)"),
                "发送前本地分句、句号处理和链接过滤兜底不得被群开关绕过");
        String protocol = "<"+(char)0xFF5C+"DSML"+(char)0xFF5C+" invoke name=\"x\">坏";
        check(RoleplayReplySanitizer.clean(null,"bot",protocol).equals(""),
                "发送前去舞台化和工具协议标记清洗仍应作为非风格安全兜底");

        String command = readSource("RoleplayCommand.java");
        int permission = command.indexOf("hasPermission(CommandPermission.BOT_ADMIN)");
        int replyReview = command.indexOf("\"reply-review\".equals(action)");
        int dailyReview = command.indexOf("\"review\".equals(action)");
        check(permission >= 0 && replyReview > permission && dailyReview > permission
                        && replyReview != dailyReview,
                "reply-review 与每日复盘 review 必须是两个独立且受管理员权限保护的动作");
        String handler = readSource("RoleplayReplyReviewCommandHandler.java");
        check(handler.contains("sender.getGroupID()") && handler.contains("请在群聊中使用"),
                "reply-review 命令必须只操作当前群聊");
        String daily = readSource("RoleplayFeedbackCommandHandler.java");
        check(daily.contains("triggerDailyReview(groupID)") && !daily.contains("replyReviewEnabled"),
                "旧 /role review [now] 每日复盘行为必须保持不变");
        String serviceSource = readSource("RoleplayService.java");
        check(serviceSource.contains("groupReplyReviewService.reload()")
                        && serviceSource.contains("logReplyReviewState()"),
                "RoleplayService.reload 必须刷新回复复核配置状态");
        String backup = readSource("RoleplayMemoryBackupService.java");
        check(backup.contains("replyReviewOverrides") && backup.contains("exportOverrides()")
                        && backup.contains("restoreOverrides(replyReviewOverrides)"),
                "群回复复核覆盖必须纳入备份与还原");
    }

    private static String readSource(String fileName) {
        Path path = Paths.get("MBB-Roleplay","src","main","java","org","moboxlab","mbb","roleplay",fileName);
        if (!Files.exists(path)) {
            path = Paths.get("src","main","java","org","moboxlab","mbb","roleplay",fileName);
        }
        try {
            return new String(Files.readAllBytes(path),StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new AssertionError("无法读取源码："+path,e);
        }
    }

    private static int countOf(String text,String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle,index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class FakeBackend implements RoleplayGroupReplyReviewService.Backend {
        private boolean globalEnabled;
        private final Map<Long,Integer> overrides = new LinkedHashMap<>();

        private FakeBackend(boolean globalEnabled) {
            this.globalEnabled = globalEnabled;
        }

        @Override
        public boolean globalEnabled() {
            return globalEnabled;
        }

        @Override
        public int savedOverride(long groupID) {
            Integer value = overrides.get(groupID);
            return value == null ? RoleplayGroupReplyReviewService.INHERIT : value;
        }

        @Override
        public void saveOverride(long groupID,int value) {
            overrides.put(groupID,value);
        }

        @Override
        public JSONArray exportOverrides() {
            JSONArray result = new JSONArray();
            for (Map.Entry<Long,Integer> entry : overrides.entrySet()) {
                int value = RoleplayGroupReplyReviewService.normalizeOverride(entry.getValue());
                if (value == RoleplayGroupReplyReviewService.INHERIT) continue;
                JSONObject item = new JSONObject(true);
                item.put("groupID",entry.getKey());
                item.put("replyReviewEnabled",value);
                result.add(item);
            }
            return result;
        }

        @Override
        public void restoreOverrides(JSONArray values) {
            overrides.clear();
            if (values == null) return;
            for (Object object : values) {
                if (!(object instanceof JSONObject)) continue;
                JSONObject item = (JSONObject)object;
                long groupID = item.getLongValue("groupID");
                int value = RoleplayGroupReplyReviewService.normalizeOverride(
                        item.getIntValue("replyReviewEnabled"));
                if (groupID > 0L && value != RoleplayGroupReplyReviewService.INHERIT) {
                    overrides.put(groupID,value);
                }
            }
        }
    }

    private static final class MemoryStorage implements StorageService {
        private final Connection connection;

        private MemoryStorage(Connection connection) {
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
