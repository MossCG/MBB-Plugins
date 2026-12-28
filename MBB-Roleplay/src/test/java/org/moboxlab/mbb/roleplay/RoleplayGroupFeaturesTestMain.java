package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 群级记忆注入、persona 覆盖和机器人互聊上限回归测试。
 */
public class RoleplayGroupFeaturesTestMain {
    private static final long GROUP_A = 985676726L;
    private static final long GROUP_B = 985676727L;

    public static void main(String[] args) throws Exception {
        testGroupMemoryInjection();
        testGroupPersona();
        testGroupBotLimit();
        testWiringMigrationAndBackup();
    }

    private static void testGroupMemoryInjection() {
        MemoryBackend backend = new MemoryBackend();
        RoleplayGroupMemoryInjectionService service =
                new RoleplayGroupMemoryInjectionService(backend);
        check(service.effectiveEnabled(GROUP_A),"群记忆注入必须默认开启");
        check(service.effectiveEnabled(0L),"私聊/非群作用域必须保持全局开启");
        check(service.set(GROUP_A,false).success,"关闭群全局记忆注入失败");
        check(!service.effectiveEnabled(GROUP_A) && service.effectiveEnabled(GROUP_B)
                        && service.effectiveEnabled(0L),
                "关闭只影响指定群，其他群和私聊不读取群覆盖");
        JSONObject status = service.status(GROUP_A);
        check(status.getBooleanValue("globalDefaultEnabled")
                        && !status.getBooleanValue("effectiveEnabled")
                        && "off".equals(status.getString("groupOverrideMode"))
                        && status.getString("preserved").contains("个人印象"),
                "状态应显示默认、本群开关、实际状态与保留项");
        check(service.set(GROUP_B,true).success && service.effectiveEnabled(GROUP_B),
                "群可以重新开启注入");
        JSONArray exported = service.exportOverrides();
        service.set(GROUP_A,true);
        service.set(GROUP_B,false);
        service.restoreOverrides(exported);
        check(!service.effectiveEnabled(GROUP_A) && service.effectiveEnabled(GROUP_B),
                "备份恢复必须还原各群注入开关");

        check(RoleplayBrainMemoryService.groupScopeAllowed(
                        GROUP_A,"group","group",GROUP_A,false),
                "关闭注入时当前群记忆仍可用");
        check(!RoleplayBrainMemoryService.groupScopeAllowed(
                        GROUP_A,"group","shared",0L,false)
                        && !RoleplayBrainMemoryService.groupScopeAllowed(
                        GROUP_A,"group","self",0L,false)
                        && !RoleplayBrainMemoryService.groupScopeAllowed(
                        GROUP_A,"group","group",GROUP_B,false),
                "关闭注入时必须过滤共享、self 和其他群记忆");
        check(RoleplayBrainMemoryService.groupScopeAllowed(
                        GROUP_A,"group","shared",0L,true),
                "开启注入时保持原共享记忆访问语义");
    }

    private static void testGroupPersona() throws Exception {
        Path root = Files.createTempDirectory("mbb-roleplay-group-persona-");
        try {
            PersonaBackend backend = new PersonaBackend(root.toFile());
            writePersona(root,"persona-midori.json","绿","姐姐");
            writePersona(root,"persona-momoi.json","桃井","小桃");
            writePersona(root,"persona-empty.json",null,"");
            Files.write(root.resolve("persona-bad.json"),"{bad".getBytes(StandardCharsets.UTF_8));
            RoleplayGroupPersonaService service = new RoleplayGroupPersonaService(backend);
            RoleplayConfig config = new RoleplayConfig();
            config.personaFile = "persona-momoi.json";
            RoleplayPersona global = persona("桃井","小桃");
            service.reload(config,global);
            check("桃井".equals(service.persona(GROUP_A).name),"未覆盖群必须继承全局 persona");

            RoleplayGroupPersonaService.OperationResult set =
                    service.set(GROUP_A,"persona-midori.json");
            check(set.success && "绿".equals(service.persona(GROUP_A).name)
                            && "桃井".equals(service.persona(GROUP_B).name),
                    "群 persona 覆盖必须持久化且群间隔离："+set.message
                            +"，生效="+service.persona(GROUP_A).name);
            int loadCount = backend.loadCount;
            service.persona(GROUP_A);
            service.persona(GROUP_A);
            check(backend.loadCount == loadCount,"同一文件未变化时不得每回合重复读取 persona");

            for (String invalid : new String[]{"../persona-midori.json","sub/persona.json",
                    "persona.txt","missing.json","persona-empty.json","persona-bad.json"}) {
                int saves = backend.saveCalls;
                RoleplayGroupPersonaService.OperationResult failed = service.set(GROUP_A,invalid);
                check(!failed.success && backend.saveCalls == saves
                                && "persona-midori.json".equals(backend.saved.get(GROUP_A)),
                        "非法或缺失 persona 不得污染旧覆盖："+invalid);
            }

            writePersona(root,"persona-midori.json","绿改","姐姐");
            Files.setLastModifiedTime(root.resolve("persona-midori.json"),
                    FileTime.fromMillis(System.currentTimeMillis() + 2000L));
            check("绿改".equals(service.persona(GROUP_A).name),
                    "文件变化后缓存应刷新");

            Files.delete(root.resolve("persona-midori.json"));
            RoleplayGroupPersonaService.Resolution missing = service.resolve(GROUP_A);
            check(missing.fallback && "default-fallback".equals(missing.source)
                            && "桃井".equals(missing.persona.name)
                            && !backend.warnings.isEmpty(),
                    "运行时文件删除必须告警并回退全局 persona");
            int warningCount = backend.warnings.size();
            service.resolve(GROUP_A);
            check(backend.warnings.size() == warningCount,"失效告警必须限频");
            writePersona(root,"persona-midori.json","绿回","姐姐");
            check("绿回".equals(service.persona(GROUP_A).name),
                    "文件恢复后群覆盖必须自动重新生效");

            config = new RoleplayConfig();
            config.personaFile = "persona-momoi.json";
            RoleplayPersona globalTwo = persona("桃井二","小桃");
            service.reload(config,globalTwo);
            check("绿回".equals(service.persona(GROUP_A).name)
                            && "桃井二".equals(service.persona(GROUP_B).name),
                    "全局切换后无覆盖群跟随，新群覆盖保持不变");
            check(service.reset(GROUP_A).success
                            && "桃井二".equals(service.persona(GROUP_A).name),
                    "reset 后应重新继承最新全局 persona");

            service.set(GROUP_A,"persona-midori.json");
            JSONArray backup = service.exportOverrides();
            service.reset(GROUP_A);
            service.restoreOverrides(backup);
            check("绿回".equals(service.persona(GROUP_A).name),
                    "persona 群覆盖必须可备份恢复");
            check(service.status(GROUP_A).toString().contains("effectivePersonaFile"),
                    "status 应提供全局、群覆盖和实际生效信息");
            check("midori".equals(RoleplaySpeechCorpusService.personaKey("persona-midori.json"))
                            && !"midori".equals(RoleplaySpeechCorpusService.personaKey(
                            "persona-momoi.json")),
                    "不同 persona 必须映射到不同语料文件 key");
        } finally {
            File[] files = root.toFile().listFiles();
            if (files != null) {
                for (File file : files) Files.deleteIfExists(file.toPath());
            }
            Files.deleteIfExists(root);
        }
    }

    private static void testGroupBotLimit() {
        BotBackend backend = new BotBackend();
        backend.global = 2;
        RoleplayGroupBotLimitService service = new RoleplayGroupBotLimitService(backend);
        check(service.effectiveLimit(GROUP_A) == 2 && "global".equals(service.resolve(GROUP_A).source),
                "群互聊上限默认继承全局");
        check(service.set(GROUP_A,5).success && service.effectiveLimit(GROUP_A) == 5
                        && service.effectiveLimit(GROUP_B) == 2
                        && service.effectiveLimit(0L) == 2,
                "群覆盖只影响指定群，私聊/非群保持全局");
        int saves = backend.saveCalls;
        check(!service.set(GROUP_A,0).success && !service.set(GROUP_A,11).success
                        && backend.saveCalls == saves,
                "群互聊上限必须校验 1 到 10 且失败不污染旧值");
        check(service.reset(GROUP_A).success && service.effectiveLimit(GROUP_A) == 2,
                "reset 必须恢复继承全局");
        service.set(GROUP_A,4);
        JSONArray backup = service.exportOverrides();
        service.set(GROUP_A,6);
        service.restoreOverrides(backup);
        check(service.effectiveLimit(GROUP_A) == 4,"群互聊上限必须可备份恢复");

        RoleplayConfig config = new RoleplayConfig();
        config.maxConsecutiveOtherRoleMessages = 2;
        RoleplayDecisionEngine.Signals signals = new RoleplayDecisionEngine.Signals();
        signals.otherRoleBot = true;
        signals.otherRoleStreak = 3;
        check(RoleplayDecisionEngine.skipReason(config,signals,2) != null,
                "超过有效群上限时必须跳过");
        check(RoleplayDecisionEngine.skipReason(config,signals,4) == null,
                "未超过群覆盖上限时应放行");
    }

    private static void testWiringMigrationAndBackup() {
        String schema = readSource("RoleplaySchemaService.java");
        for (String column : new String[]{"globalMemoryInjectEnabled","personaFile",
                "maxConsecutiveOtherRoleMessages"}) {
            check(schema.contains("ensureColumn(RoleplayService.GROUP_TABLE,\""+column+"\"")
                            && schema.contains("`"+column+"`"),
                    "旧库必须自动迁移群列："+column);
        }
        String prompt = readSource("RoleplayPromptAssembler.java");
        check(prompt.contains("groupMemoryInjectionService().effectiveEnabled(groupID)")
                        && prompt.contains("assembleStableMaterials(long groupID)")
                        && prompt.contains("buildStableSystemPrompt(long groupID)")
                        && prompt.contains("stablePromptVersion(long groupID,int batchCount)"),
                "提示词必须按群控制全局记忆并按群 persona 生成稳定前缀与指纹");
        check(prompt.contains("memory.short") && prompt.contains("memory.self")
                        && prompt.contains("memory.long") && prompt.contains("memory.global"),
                "关闭时被跳过的四类全局/跨群记忆材料必须明确存在");
        String tool = readSource("RoleplayToolRegistry.java");
        check(tool.contains("boolean globalEnabled = context.groupID <= 0")
                        && tool.contains("service.groupShortSummary(context.groupID)")
                        && tool.contains("service.brainMemoryService().search("),
                "memory_search 必须尊重群全局记忆开关");
        String query = readSource("RoleplayMemoryQueryService.java");
        check(query.contains("scopeType`='group' AND `scopeID`=?")
                        && query.contains("!service.groupMemoryInjectionService().effectiveEnabled(groupID)"),
                "长期记忆与短期摘要必须在关闭时退到当前群范围");
        check(!readSource("RoleplayMemoryUpdateService.java").contains("groupMemoryInjectionService")
                        && !readSource("RoleplayGlobalMemoryService.java")
                        .contains("groupMemoryInjectionService"),
                "停止注入不得影响记忆写入或全局永久记忆后台合并");

        String routing = readSource("RoleplayRoutingService.java");
        String promptMaterial = readSource("RoleplayPromptMaterialService.java");
        check(routing.contains("service.persona(groupID)")
                        && readSource("RoleplayAddressService.java").contains("service.persona(event")
                        && readSource("RoleplayReplyGenerationService.java")
                        .contains("buildStableSystemPrompt(groupID)")
                        && readSource("RoleplayToolLoopService.java").contains("turn.context.groupID")
                        && readSource("RoleplayReplyReviewService.java").contains("service.persona(groupID)")
                        && readSource("RoleplayReplyExecutor.java").contains("service.persona(groupID)")
                        && readSource("RoleplayPokeService.java").contains("service.persona(groupID)")
                        && readSource("RoleplayEmotionAnalyzer.java")
                        .contains("service.roleplayService().persona(groupID)")
                        && readSource("RoleplayMemoryUpdateService.java").contains("service.persona(groupID)")
                        && readSource("RoleplayDailyReviewService.java").contains("service.persona(groupID)")
                        && readSource("RoleplayRandomTickService.java").contains("service.persona(targetID)")
                        && readSource("RoleplayReminderService.java").contains("service.persona(groupID)")
                        && readSource("RoleplayDrawPromptService.java").contains("service.persona(groupID)")
                        && readSource("RoleplayDrawNotifyService.java").contains("service.persona(groupID)")
                        && readSource("RoleplayGroupStatusService.java").contains("service.persona(groupID)")
                        && promptMaterial.contains("service.persona(groupID)")
                        && readSource("RoleplaySpeechCorpusService.java").contains("service.personaFile(groupID)"),
                "所有要求的群级 persona 调用点必须使用群有效 persona");
        for (String excluded : new String[]{"RoleplayPrivateChatService.java",
                "RoleplayFriendMemoryService.java","RoleplayFriendRequestService.java",
                "RoleplayActivityScheduler.java","RoleplayEvalService.java"}) {
            check(!readSource(excluded).contains("service.persona(groupID)"),
                    excluded+" 必须保持全局 persona");
        }
        check(readSource("RoleplayService.java").contains("return persona.name;"),
                "底层 getRoleName 数据命名空间必须保持全局角色名");
        check(readSource("RoleplayMemoryCommandHandler.java").contains("global-inject")
                        && readSource("RoleplayCommand.java").contains("\"group\".equalsIgnoreCase(args[2])")
                        && readSource("RoleplayBotCommandHandler.java").contains("group-max"),
                "三个群设置命令必须接入现有命令树");
        String publicService = readSource("RoleplayPublicService.java");
        check(publicService.contains("params.getLongValue(\"groupID\")")
                        && publicService.contains("groupID > 0L ? service.persona(groupID) : service.persona()")
                        && publicService.contains("result.put(\"personaFile\"")
                        && publicService.contains("service.personaFile(groupID)"),
                "公共 identity 动作必须支持按可选 groupID 返回群 persona 与文件，缺省保持全局");
        check(readSource("RoleplayBotCommandHandler.java")
                        .contains("group-max status|set <1-10>|reset")
                        && readSource("RoleplayMemberCommandHandler.java")
                        .contains("group-max status|set <1-10>|reset"),
                "bot 与帮助文案必须使用完整的 group-max 子命令语法");
        String backup = readSource("RoleplayMemoryBackupService.java");
        check(backup.contains("root.put(\"version\",11)")
                        && backup.contains("groupMemoryInjection")
                        && backup.contains("groupPersonas")
                        && backup.contains("groupBotLimits")
                        && backup.contains("root.containsKey(\"groupPersonas\")"),
                "记忆备份必须升级并兼容旧备份缺少新字段的情况");
        String schemaTest = readSource("RoleplayGroupReplyProfileService.java");
        check(schemaTest.contains("minimumContextWindow(long groupID)")
                        && schemaTest.contains("buildStableSystemPrompt(groupID)"),
                "群模型窗口校验必须使用当前群有效 persona 的稳定提示词");
    }

    private static void writePersona(Path root,String file,String name,String alias) throws Exception {
        JSONObject json = new JSONObject(true);
        if (name != null) json.put("name",name);
        JSONArray aliases = new JSONArray();
        if (alias != null && !alias.isEmpty()) aliases.add(alias);
        json.put("aliases",aliases);
        json.put("identity","我是"+name);
        Files.write(root.resolve(file),json.toJSONString().getBytes(StandardCharsets.UTF_8));
    }

    private static RoleplayPersona persona(String name,String alias) {
        RoleplayPersona persona = new RoleplayPersona();
        persona.name = name;
        persona.aliases = new ArrayList<>();
        persona.aliases.add(alias);
        return persona;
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

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class MemoryBackend implements RoleplayGroupMemoryInjectionService.Backend {
        private final Map<Long,Integer> values = new LinkedHashMap<>();

        @Override
        public Integer saved(long groupID) {
            return values.get(groupID);
        }

        @Override
        public void save(long groupID,int value) {
            values.put(groupID,RoleplayGroupMemoryInjectionService.normalize(value));
        }

        @Override
        public JSONArray exportAll() {
            JSONArray result = new JSONArray();
            for (Map.Entry<Long,Integer> entry : values.entrySet()) {
                JSONObject item = new JSONObject(true);
                item.put("groupID",entry.getKey());
                item.put("enabled",entry.getValue() == RoleplayGroupMemoryInjectionService.ON);
                result.add(item);
            }
            return result;
        }

        @Override
        public void restoreAll(JSONArray values) {
            this.values.clear();
            if (values == null) return;
            for (Object object : values) {
                if (!(object instanceof JSONObject)) continue;
                JSONObject item = (JSONObject)object;
                save(item.getLongValue("groupID"),item.getBooleanValue("enabled")
                        ? RoleplayGroupMemoryInjectionService.ON
                        : RoleplayGroupMemoryInjectionService.OFF);
            }
        }
    }

    private static final class BotBackend implements RoleplayGroupBotLimitService.Backend {
        private int global;
        private final Map<Long,Integer> values = new LinkedHashMap<>();
        private int saveCalls;

        @Override
        public int globalLimit() { return global; }

        @Override
        public int saved(long groupID) {
            Integer value = values.get(groupID);
            return value == null ? 0 : value;
        }

        @Override
        public void save(long groupID,int value) {
            saveCalls++;
            values.put(groupID,RoleplayGroupBotLimitService.normalizeOverride(value));
        }

        @Override
        public JSONArray exportOverrides() {
            JSONArray result = new JSONArray();
            for (Map.Entry<Long,Integer> entry : values.entrySet()) {
                if (entry.getValue() <= 0) continue;
                JSONObject item = new JSONObject(true);
                item.put("groupID",entry.getKey());
                item.put("maxConsecutiveOtherRoleMessages",entry.getValue());
                result.add(item);
            }
            return result;
        }

        @Override
        public void restoreOverrides(JSONArray values) {
            this.values.clear();
            if (values == null) return;
            for (Object object : values) {
                if (!(object instanceof JSONObject)) continue;
                JSONObject item = (JSONObject)object;
                save(item.getLongValue("groupID"),
                        item.getIntValue("maxConsecutiveOtherRoleMessages"));
            }
        }
    }

    private static final class PersonaBackend implements RoleplayGroupPersonaService.Backend {
        private final File root;
        private final Map<Long,String> saved = new LinkedHashMap<>();
        private final List<String> warnings = new ArrayList<>();
        private int loadCount;
        private int saveCalls;

        private PersonaBackend(File root) { this.root = root; }

        @Override
        public String saved(long groupID) {
            return saved.get(groupID);
        }

        @Override
        public void save(long groupID,String fileName) {
            saveCalls++;
            if (fileName == null || fileName.isEmpty()) saved.remove(groupID);
            else saved.put(groupID,fileName);
        }

        @Override
        public JSONArray exportOverrides() {
            JSONArray result = new JSONArray();
            for (Map.Entry<Long,String> entry : saved.entrySet()) {
                JSONObject item = new JSONObject(true);
                item.put("groupID",entry.getKey());
                item.put("personaFile",entry.getValue());
                result.add(item);
            }
            return result;
        }

        @Override
        public void restoreOverrides(JSONArray values) {
            saved.clear();
            if (values == null) return;
            for (Object object : values) {
                if (!(object instanceof JSONObject)) continue;
                JSONObject item = (JSONObject)object;
                saved.put(item.getLongValue("groupID"),item.getString("personaFile"));
            }
        }

        @Override
        public File file(String fileName) {
            File file = new File(root,fileName);
            try {
                return file.getCanonicalFile().getParentFile().equals(root.getCanonicalFile())
                        ? file : null;
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public RoleplayPersona load(String fileName) throws Exception {
            loadCount++;
            String text = new String(Files.readAllBytes(file(fileName).toPath()),StandardCharsets.UTF_8);
            Object parsed = com.alibaba.fastjson.JSON.parse(text);
            if (!(parsed instanceof JSONObject)) throw new IllegalArgumentException("不是 JSON 对象");
            JSONObject json = (JSONObject)parsed;
            RoleplayPersona persona = new RoleplayPersona();
            persona.name = json.getString("name");
            JSONArray aliases = json.getJSONArray("aliases");
            if (aliases != null) {
                for (Object alias : aliases) persona.aliases.add(String.valueOf(alias));
            }
            return persona;
        }

        @Override
        public void warn(String message) { warnings.add(message); }

        @Override
        public long now() { return System.currentTimeMillis(); }
    }
}
