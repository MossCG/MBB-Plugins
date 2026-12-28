package org.moboxlab.mbb.roleplay;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 按群文本推理模型覆盖、上下文窗口校验、运行时回退与调用边界回归测试。
 */
public class RoleplayGroupReplyProfileTestMain {
    private static final long GROUP_ID = 985676726L;
    private static final long OTHER_GROUP_ID = 985676727L;

    public static void main(String[] args) {
        testDefaultInheritance();
        testOperationProfileResolution();
        testSetResetAndContextWindowValidation();
        testRuntimeFallbackAndRecovery();
        testProviderValidation();
        testReloadAndRestartPersistence();
        testSessionIdIsolation();
        testStatusFormattingAndSecrets();
        testOtherProfilesAndCallBoundaries();
    }

    private static void testOperationProfileResolution() {
        FakeBackend backend = new FakeBackend();
        backend.status = catalog("default",
                profile("default","openai",1_000_000),
                profile("router","openai",131072),
                profile("group-text","openai",32768));
        RoleplayGroupReplyProfileService service = new RoleplayGroupReplyProfileService(backend);

        check("router".equals(service.operationProfile(GROUP_ID,"router")),
                "群没有显式覆盖时必须保留调用点专用 fallback");
        check("router".equals(service.operationProfile(0L,"router")),
                "私聊或非群作用域不得套用群覆盖");
        check("default".equals(service.operationProfile(GROUP_ID,"")),
                "fallback 为空时应回退配置默认 profile");
        check(service.set(GROUP_ID,"group-text").success,"群文本模型设置失败");
        check("group-text".equals(service.operationProfile(GROUP_ID,"router")),
                "群显式覆盖必须优先于路由、复核、记忆等专用 fallback");
        check("router".equals(service.operationProfile(OTHER_GROUP_ID,"router")),
                "不同群的文本模型覆盖必须互不影响");
        String base = "roleplay-operation-"+GROUP_ID;
        check(!RoleplayGroupReplyProfileService.isolateSessionId(base,"router")
                        .equals(RoleplayGroupReplyProfileService.isolateSessionId(base,"group-text")),
                "群级文本调用的 sessionId 必须按实际 profile 隔离");

        backend.status = catalog("default",profile("default","openai",65536));
        backend.now += 31001L;
        check("default".equals(service.operationProfile(GROUP_ID,"router")),
                "显式覆盖运行失效时应统一回退配置默认 profile");
        check(!backend.warnings.isEmpty() && backend.warnings.get(backend.warnings.size() - 1)
                        .contains("本轮回退配置默认"),
                "群覆盖运行失效时应保留限频告警");
        check("router".equals(service.operationProfile(0L,"router")),
                "群覆盖失效不得改变私聊和非群作用域 fallback");
    }

    private static void testDefaultInheritance() {
        FakeBackend backend = new FakeBackend();
        backend.status = catalog("default",profile("default","openai",1_000_000),
                profile("large","openai",32768));
        RoleplayGroupReplyProfileService service = new RoleplayGroupReplyProfileService(backend);

        RoleplayGroupReplyProfileService.Resolution resolution = service.resolve(GROUP_ID);
        check("".equals(resolution.savedProfile),"默认状态不应有群覆盖");
        check("default".equals(resolution.effectiveProfile),"没有群覆盖时应继承配置默认 profile");
        check("default".equals(resolution.source),"默认继承来源标记不正确");
        check(!resolution.fallback,"默认继承不应标记为回退");
        check(resolution.effectiveContextWindow == 1_000_000 && resolution.effectiveTokenLimit == 1_000_000,
                "默认 profile 的已知窗口应参与有效窗口计算");
        check(!backend.saved.containsKey(GROUP_ID),"默认继承不应写入群覆盖");

        backend.defaultProfile = "unknown-window";
        backend.status = catalog("unknown-window",profileWithoutWindow("unknown-window","openai"));
        backend.now += 31000L;
        resolution = service.resolve(GROUP_ID);
        check(!resolution.fallback && !resolution.contextWindowKnown,
                "默认 profile 未配置窗口时不应拒绝或回退");
        check(resolution.effectiveTokenLimit == backend.globalTokenLimit,
                "默认 profile 窗口未知时应继续沿用全局窗口");
    }

    private static void testSetResetAndContextWindowValidation() {
        FakeBackend backend = new FakeBackend();
        backend.status = catalog("default",
                profile("default","openai",1_000_000),
                profile("large","openai",32768),
                profile("local-32k","openai",32768),
                profileWithoutWindow("unknown-window","openai"),
                profile("zero-window","openai",0),
                profileRawWindow("bad-window","openai","not-a-number"),
                profile("tiny-8k","openai",8192));
        RoleplayGroupReplyProfileService service = new RoleplayGroupReplyProfileService(backend);

        RoleplayGroupReplyProfileService.OperationResult result = service.set(GROUP_ID," large ");
        check(result.success,"合法且有窗口的 profile 应允许设置");
        check("large".equals(backend.saved.get(GROUP_ID)),"profile 应去除首尾空白后保存");
        check(result.resolution != null && result.resolution.effectiveTokenLimit == 32768
                        && "large".equals(result.resolution.contextStateProfile),
                "set 后应按目标 profile 窗口计算有效预算");
        check(backend.lastMinimumGroupID == GROUP_ID,
                "群模型窗口校验必须按当前群有效 persona 计算稳定提示词");

        int saves = backend.saveCalls.get();
        result = service.set(GROUP_ID,"missing");
        check(!result.success && "large".equals(backend.saved.get(GROUP_ID))
                        && backend.saveCalls.get() == saves,
                "不存在的 profile 必须拒绝且不得污染旧值");
        result = service.set(GROUP_ID,"LARGE");
        check(!result.success && "large".equals(backend.saved.get(GROUP_ID)),
                "profile 名称必须区分大小写并精确匹配");
        result = service.set(GROUP_ID,repeat('x',RoleplayGroupReplyProfileService.MAX_PROFILE_NAME_LENGTH + 1));
        check(!result.success && "large".equals(backend.saved.get(GROUP_ID)),
                "超长 profile 名称必须拒绝");
        result = service.set(GROUP_ID,"bad\nname");
        check(!result.success && "large".equals(backend.saved.get(GROUP_ID)),
                "含控制字符的 profile 名称必须拒绝");

        for (String invalid : new String[]{"unknown-window","zero-window","bad-window"}) {
            result = service.set(GROUP_ID,invalid);
            check(!result.success && result.message.contains("contextWindow"),
                    "缺失、0 或非法的 contextWindow 必须拒绝设置："+invalid);
            check("large".equals(backend.saved.get(GROUP_ID)) && backend.saveCalls.get() == saves,
                    "contextWindow 无效时不得污染旧覆盖："+invalid);
        }
        result = service.set(GROUP_ID,"tiny-8k");
        check(!result.success && result.message.contains("过小"),
                "小于固定成本的 8k profile 必须明确拒绝");
        check("large".equals(backend.saved.get(GROUP_ID)) && backend.saveCalls.get() == saves,
                "过小窗口不得污染旧覆盖");

        backend.status = catalog("default",profile("default","openai",1_000_000));
        result = service.set(GROUP_ID,"large");
        check(!result.success,"set 必须实时读取 MBB-AI，而不能使用旧缓存通过校验");
        backend.status = null;
        result = service.set(GROUP_ID,"default");
        check(!result.success,"MBB-AI status 不可用时 set 应拒绝");

        backend.status = catalog("default",profile("default","openai",1_000_000),
                profile("local-32k","openai",32768));
        result = service.set(GROUP_ID,"local-32k");
        check(result.success && result.resolution.effectiveTokenLimit == 32768
                        && result.resolution.contextWindowKnown,
                "32k profile 应正常设置且不被 40k 下限抬高");
        result = service.reset(GROUP_ID);
        check(result.success && "".equals(backend.saved.get(GROUP_ID))
                        && result.resolution.effectiveTokenLimit == 1_000_000
                        && "".equals(result.resolution.contextStateProfile),
                "reset 应清空覆盖并回到默认 profile 的预算与共享旧状态");
        check(!service.set(0L,"default").success,"非群聊上下文不得设置群 profile");
    }

    private static void testRuntimeFallbackAndRecovery() {
        FakeBackend backend = new FakeBackend();
        backend.status = catalog("default",profile("default","openai",65536),
                profile("large","openai",32768));
        RoleplayGroupReplyProfileService service = new RoleplayGroupReplyProfileService(backend);
        check(service.set(GROUP_ID,"large").success,"运行时回退测试初始化失败");
        int saves = backend.saveCalls.get();

        backend.status = catalog("default",profile("default","openai",65536));
        backend.now += 31000L;
        RoleplayGroupReplyProfileService.Resolution resolution = service.resolve(GROUP_ID);
        check(resolution.fallback && "default".equals(resolution.effectiveProfile),
                "已保存 profile 消失时必须回退默认 profile");
        check(resolution.effectiveContextWindow == 65536 && resolution.effectiveTokenLimit == 65536
                        && "".equals(resolution.contextStateProfile),
                "运行时回退必须按实际默认 profile 窗口和共享旧状态计算");
        check("large".equals(backend.saved.get(GROUP_ID)) && backend.saveCalls.get() == saves,
                "回退不得删除或改写群覆盖");
        check(backend.warnings.size() == 1 && backend.warnings.get(0).contains("群"+GROUP_ID),
                "首次回退应输出包含群号的告警");
        backend.now += 31000L;
        service.resolve(GROUP_ID);
        check(backend.warnings.size() == 1,"10 分钟内重复回退不得刷屏告警");
        backend.now += 10L * 60000L;
        service.resolve(GROUP_ID);
        check(backend.warnings.size() == 2,"超过限频窗口后应重新告警");

        backend.status = catalog("default",profile("default","openai",65536),
                profile("large","openai",32768));
        backend.now += 31000L;
        resolution = service.resolve(GROUP_ID);
        check(!resolution.fallback && "large".equals(resolution.effectiveProfile)
                        && resolution.effectiveTokenLimit == 32768
                        && "large".equals(resolution.contextStateProfile),
                "profile 恢复后群覆盖和独立状态应自动继续生效");
        backend.status = catalog("default",profile("default","openai",65536),
                profileWithoutWindow("large","openai"));
        backend.now += 31000L;
        resolution = service.resolve(GROUP_ID);
        check(resolution.fallback && resolution.reason.contains("contextWindow"),
                "已保存覆盖缺少 contextWindow 时运行时应回退默认 profile");

        backend.saved.put(GROUP_ID,"gone");
        backend.defaultProfile = "missing-default";
        backend.status = catalog("other",profile("other","openai",32768));
        backend.now += 31000L;
        resolution = service.resolve(GROUP_ID);
        check(resolution.fallback && "missing-default".equals(resolution.effectiveProfile)
                        && resolution.effectiveTokenLimit == backend.globalTokenLimit,
                "覆盖不可用且默认未知时应沿用默认 profile 名称和全局窗口");
        check("gone".equals(backend.saved.get(GROUP_ID)),"默认也无效时不得修改保存覆盖");
    }

    private static void testProviderValidation() {
        check(RoleplayGroupReplyProfileService.supportedProvider(null),"无法确认 provider 时不应误拒绝");
        check(RoleplayGroupReplyProfileService.supportedProvider(""),"空 provider 不应误拒绝");
        check(RoleplayGroupReplyProfileService.supportedProvider("OpenAI"),"openai provider 应允许");
        check(!RoleplayGroupReplyProfileService.supportedProvider("anthropic"),
                "当前不支持的 provider 应拒绝");

        FakeBackend backend = new FakeBackend();
        backend.status = catalog("default",
                profile("default","openai",1_000_000),
                profile("legacy",null,32768),
                profile("empty-provider","",32768),
                profile("large","OpenAI",32768),
                profile("claude","anthropic",32768));
        RoleplayGroupReplyProfileService service = new RoleplayGroupReplyProfileService(backend);
        check(service.set(GROUP_ID,"legacy").success,"缺少 provider 字段时不应误拒绝合法配置");
        check(service.set(GROUP_ID,"empty-provider").success,"空 provider 不应误拒绝合法配置");
        check(service.set(GROUP_ID,"large").success,"provider 名称应大小写不敏感");
        RoleplayGroupReplyProfileService.OperationResult rejected = service.set(GROUP_ID,"claude");
        check(!rejected.success && "large".equals(backend.saved.get(GROUP_ID)),
                "不支持的 provider 必须拒绝且不得污染旧值");

        backend.status = catalog("default",profile("default","openai",1_000_000),
                profile("large","anthropic",32768));
        backend.now += 31000L;
        RoleplayGroupReplyProfileService.Resolution resolution = service.resolve(GROUP_ID);
        check(resolution.fallback && resolution.reason.contains("provider"),
                "运行时 provider 变为不支持时应回退默认 profile");
    }

    private static void testReloadAndRestartPersistence() {
        FakeBackend backend = new FakeBackend();
        backend.status = catalog("default",
                profile("default","openai",1_000_000),
                profile("large","openai",32768),
                profile("alt","openai",65536));
        RoleplayGroupReplyProfileService service = new RoleplayGroupReplyProfileService(backend);
        check(service.set(GROUP_ID,"large").success && service.set(OTHER_GROUP_ID,"alt").success,
                "持久性测试初始化失败");
        int saves = backend.saveCalls.get();

        service.reload();
        check("large".equals(service.resolve(GROUP_ID).effectiveProfile)
                        && "alt".equals(service.resolve(OTHER_GROUP_ID).effectiveProfile),
                "reload 后群覆盖应保留");
        RoleplayGroupReplyProfileService restarted = new RoleplayGroupReplyProfileService(backend);
        check(restarted.resolve(GROUP_ID).effectiveTokenLimit == 32768
                        && restarted.resolve(OTHER_GROUP_ID).effectiveTokenLimit == 65536,
                "重启后群覆盖和对应窗口预算应保留");
        check(backend.saveCalls.get() == saves,"reload 和重启不得重写数据库");
    }

    private static void testSessionIdIsolation() {
        String groupBase = "roleplay-context-group-142695144-0";
        String groupDefault = RoleplayGroupReplyProfileService.isolateSessionId(groupBase,"default");
        String groupDefaultAgain = RoleplayGroupReplyProfileService.isolateSessionId(groupBase," default ");
        String groupLarge = RoleplayGroupReplyProfileService.isolateSessionId(groupBase,"large");
        check(groupDefault.equals(groupDefaultAgain),"同一群和同一 profile 的 sessionId 必须稳定");
        check(!groupDefault.equals(groupLarge),"不同 profile 的群 sessionId 必须隔离");
        check(groupDefault.startsWith(groupBase+"-profile-"),"sessionId 应保留频道 token 前缀");
        check(RoleplayGroupReplyProfileService.isolateSessionId(groupBase,"default").equals(groupDefault),
                "切回原 profile 应重新使用原会话命名空间");
        String peerBase = "roleplay-context-peer-640562581-0";
        check(!RoleplayGroupReplyProfileService.isolateSessionId(peerBase,"default")
                        .equals(RoleplayGroupReplyProfileService.isolateSessionId(peerBase,"large")),
                "peer 命名空间也应按 profile 隔离");
        String fallbackBase = "roleplay-985676726-group-985676726-7";
        check(!RoleplayGroupReplyProfileService.isolateSessionId(fallbackBase,"default")
                        .equals(RoleplayGroupReplyProfileService.isolateSessionId(fallbackBase,"large")),
                "非追加式基础 sessionId 也必须隔离 profile");
    }

    private static void testStatusFormattingAndSecrets() {
        FakeBackend backend = new FakeBackend();
        backend.status = catalog("default",profile("default","openai",1_000_000),
                profile("large","openai",32768));
        RoleplayGroupReplyProfileService service = new RoleplayGroupReplyProfileService(backend);
        check(service.set(GROUP_ID,"large").success,"状态测试初始化失败");

        JSONObject status = service.status(GROUP_ID);
        check(status.getIntValue("defaultContextWindow") == 1_000_000
                        && status.getIntValue("savedContextWindow") == 32768
                        && status.getIntValue("effectiveContextWindow") == 32768,
                "status 应返回默认、覆盖及实际 profile 的 contextWindow");
        check(status.getLongValue("globalTokenLimit") == 1_000_000
                        && status.getLongValue("effectiveTokenLimit") == 32768
                        && status.getBooleanValue("contextWindowKnown"),
                "status 应返回全局上限、有效窗口和窗口状态");
        String raw = status.toJSONString();
        check(!raw.contains("sk-secret-test") && !raw.contains("10.0.0.9/private")
                        && !raw.contains("baseUrl") && !raw.contains("apiKey"),
                "status JSON 不得输出密钥或 baseUrl");
        String text = RoleplayModelCommandHandler.formatStatus(status);
        check(text.contains("全局窗口上限：1000000 Token")
                        && text.contains("有效窗口：32768 Token")
                        && text.contains("profile 窗口：32768 Token"),
                "status 文本应显示窗口信息");
        check(!text.contains("sk-secret-test") && !text.contains("10.0.0.9/private"),
                "status 文本不得输出密钥或 baseUrl");

        JSONObject injected = new JSONObject(true);
        injected.putAll(status);
        injected.put("apiKey","sk-extra-secret");
        injected.put("baseUrl","http://10.0.0.9/extra");
        injected.put("token","tok-extra-secret");
        String formatted = RoleplayModelCommandHandler.formatStatus(injected);
        check(!formatted.contains("sk-extra-secret") && !formatted.contains("tok-extra-secret")
                        && !formatted.contains("10.0.0.9/extra"),
                "命令格式化器不得透传未知敏感字段");

        backend.status = catalog("default",profile("default","openai",65536));
        status = service.status(GROUP_ID);
        check(status.getBooleanValue("fallback"),"运行时缺失 profile 应在 status 中标记回退");
        text = RoleplayModelCommandHandler.formatStatus(status);
        check(text.contains("回退原因") && text.contains("65536 Token"),
                "status 文本应说明回退原因和实际默认窗口");
        backend.status = null;
        status = service.status(GROUP_ID);
        check(!status.getBooleanValue("available") && !status.getBooleanValue("contextWindowKnown"),
                "MBB-AI status 失败时应明确 unavailable 且不能猜测窗口");
        text = RoleplayModelCommandHandler.formatStatus(status);
        check(text.contains("无法读取"),"status 文本应明确 MBB-AI 列表读取失败");
    }

    private static void testOtherProfilesAndCallBoundaries() {
        RoleplayConfig config = new RoleplayConfig();
        config.aiProfile = "default";
        config.routerProfile = "router";
        config.replyReviewProfile = "review";
        config.memoryProfile = "memory";
        config.conversationCompactionProfile = "compact";
        config.imageUnderstandingProfile = "vision";
        config.stickerVisionProfile = "sticker";
        config.drawPromptProfile = "draw";

        FakeBackend backend = new FakeBackend();
        backend.status = catalog("default",profile("default","openai",1_000_000),
                profile("large","openai",32768));
        RoleplayGroupReplyProfileService service = new RoleplayGroupReplyProfileService(backend);
        check(service.set(GROUP_ID,"large").success && service.reset(GROUP_ID).success,
                "profile 操作边界测试失败");
        check("default".equals(config.aiProfile) && "router".equals(config.routerProfile)
                        && "review".equals(config.replyReviewProfile)
                        && "memory".equals(config.memoryProfile)
                        && "compact".equals(config.conversationCompactionProfile)
                        && "vision".equals(config.imageUnderstandingProfile)
                        && "sticker".equals(config.stickerVisionProfile)
                        && "draw".equals(config.drawPromptProfile),
                "群回复 profile 操作不得修改其他调用点的配置 profile");

        String replySource = readSource("RoleplayReplyGenerationService.java");
        int resolveIndex = replySource.indexOf("groupReplyProfileService().resolve(groupID)");
        int dynamicIndex = replySource.indexOf("buildDynamicContext(");
        int prepareIndex = replySource.indexOf(".prepare(\"group\"");
        check(resolveIndex >= 0 && resolveIndex < dynamicIndex && dynamicIndex < prepareIndex,
                "必须先解析实际 profile 和有效预算，再构建动态提示词与执行 prepare");
        check(replySource.contains("contextBudget,pendingChars,inlineImage")
                        && replySource.contains("stablePrompt,contextBudget")
                        && replySource.contains("contextBudget.initialRequestFits(messages,maxTokens)"),
                "主回复必须把同一有效预算贯穿 prepare、buildMessages 和最终请求检查");
        check(replySource.contains("contextBudget.writeToParams(params)")
                        && replySource.contains("toolLoopService().run(groupID,toolContext,messages,params)"),
                "同一回合工具循环必须继承主回复预算参数");

        String promptSource = readSource("RoleplayPromptAssembler.java");
        check(promptSource.contains("budget.dynamicMaterialBudget")
                        && promptSource.contains("memoryDedupService().begin(\"group\",groupID,contextProfile)"),
                "动态资料预算和记忆去重轮次必须按实际 profile 计算");
        String loopSource = readSource("RoleplayToolLoopService.java");
        check(loopSource.contains("RoleplayContextBudget.fromParams(service,params)")
                        && loopSource.contains("RoleplayContextBudget.fromParams(service,turn.params)")
                        && loopSource.contains("fitMessagesForRequest")
                        && loopSource.contains("remainingToolResultChars")
                        && !loopSource.contains("put(\"profile\""),
                "工具循环及恢复必须按落库 profile 预算裁切且不得覆盖 profile");

        String contextSource = readSource("RoleplayConversationContextService.java");
        String stateSource = readSource("RoleplayConversationStateStore.java");
        check(!contextSource.contains("Math.max(40000")
                        && contextSource.contains("stateStore.saveCompaction")
                        && contextSource.contains("stateStore.deleteChannelStates")
                        && contextSource.contains("stateStore.exportProfileStates")
                        && contextSource.contains("stateStore.restoreProfileStates")
                        && contextSource.contains("profileStates"),
                "上下文服务必须取消 40k 下限并读写 profile 独立压缩状态");
        check(stateSource.contains("PROFILE_STATE_TABLE")
                        && stateSource.contains("replyProfile")
                        && !stateSource.contains("plugin_mbb_roleplay_conversation_message"),
                "独立压缩状态应使用新表，不修改消息表唯一约束");
        check(contextSource.contains("service.groupReplyProfileService().operationProfile(channelID,fallback)")
                        && contextSource.contains("\"group\".equals(channelType)")
                        && contextSource.contains("RoleplayGroupReplyProfileService.isolateSessionId(sessionId,profile)")
                        && contextSource.contains("conversationCompactionProfile")
                        && readSource("RoleplayMemoryDedupService.java")
                        .contains("channelType,channelID,contextProfile"),
                "只有群上下文压缩使用群覆盖并隔离会话，状态与去重仍按上下文 profile");

        String backupSource = readSource("RoleplayMemoryBackupService.java");
        check(backupSource.contains("conversationContextService().exportAll()")
                        && backupSource.contains("conversationContextService().restoreAll(conversationContext)"),
                "记忆备份必须继续包含并恢复扩展后的 conversationContext 状态");

        String pokeSource = readSource("RoleplayPokeService.java");
        check(pokeSource.contains("service.reply(groupID") && !pokeSource.contains("groupReplyProfileService"),
                "戳一戳应复用群主回复链路并自动跟随群文本推理模型");
        String routerSource = readSource("RoleplayRouter.java");
        check(routerSource.contains("groupReplyProfileService().operationProfile")
                        && routerSource.contains("routerProfile")
                        && routerSource.contains("isolateSessionId(sessionId,profile)"),
                "群路由必须优先使用群覆盖，未覆盖时保留 routerProfile fallback");
        String reviewSource = readSource("RoleplayReplyReviewService.java");
        check(reviewSource.contains("groupReplyProfileService().operationProfile")
                        && reviewSource.contains("replyReviewProfile")
                        && reviewSource.contains("sessionId = sessionId+\"-group-\"+groupID")
                        && reviewSource.indexOf("sessionId = sessionId+\"-group-\"+groupID")
                        < reviewSource.indexOf("isolateSessionId(sessionId,profile)")
                        && reviewSource.contains("isolateSessionId(sessionId,profile)"),
                "群回复复核必须使用含群号的 sessionId 基数并按群覆盖隔离，未覆盖时保留 replyReviewProfile fallback");
        String memorySource = readSource("RoleplayMemoryUpdateService.java");
        check(count(memorySource,"operationProfile(") == 2
                        && memorySource.contains("memoryProfile")
                        && memorySource.contains("isolateSessionId("),
                "群记忆整理与长期记忆合并都必须使用统一群覆盖解析");
        String dailySource = readSource("RoleplayDailyReviewService.java");
        check(dailySource.contains("groupReplyProfileService().operationProfile")
                        && dailySource.contains("memoryProfile")
                        && dailySource.contains("isolateSessionId("),
                "群每日复盘必须使用统一群覆盖解析");
        String emotionSource = readSource("RoleplayEmotionAnalyzer.java");
        check(emotionSource.contains("groupReplyProfileService()")
                        && emotionSource.contains(".operationProfile(groupID,fallback)")
                        && emotionSource.contains("emotionAnalyzeProfile")
                        && emotionSource.contains("isolateSessionId("),
                "群情绪分析必须使用统一群覆盖解析");
        String expressionSource = readSource("RoleplayExpressionReviewService.java");
        check(expressionSource.contains("groupReplyProfileService().operationProfile")
                        && expressionSource.contains("expressionReviewProfile")
                        && expressionSource.contains("isolateSessionId("),
                "群表达候选审核必须使用统一群覆盖解析");
        String randomTickSource = readSource("RoleplayRandomTickService.java");
        check(randomTickSource.contains("JSONObject decision = decide(candidates,now,recentOwner,plannedGroupID)")
                        && randomTickSource.contains("boolean groupAction")
                        && count(randomTickSource,"operationProfile(") == 2
                        && randomTickSource.contains("operationProfile(targetID,config.aiProfile)")
                        && randomTickSource.contains("ACTION_MORNING_GREETING.equals(action)")
                        && randomTickSource.contains("isolateSessionId(sessionId,profile)"),
                "含群候选的随机刻决策和群内容生成必须使用目标群覆盖，私聊与 Qzone 保持全局 profile");
        String reminderSource = readSource("RoleplayReminderService.java");
        check(count(reminderSource,"operationProfile(") == 3
                        && reminderSource.contains("isolateSessionId("),
                "提醒解析、创建确认和触发文案都必须使用所在群覆盖并隔离会话");
        String drawPromptSource = readSource("RoleplayDrawPromptService.java");
        check(drawPromptSource.contains("groupReplyProfileService().operationProfile")
                        && drawPromptSource.contains("drawPromptProfile")
                        && drawPromptSource.contains("isolateSessionId("),
                "群内生图 prompt 编译必须使用群覆盖，未覆盖时保留 drawPromptProfile fallback");
        String drawNotifySource = readSource("RoleplayDrawNotifyService.java");
        check(drawNotifySource.contains("groupReplyProfileService().operationProfile")
                        && drawNotifySource.contains("isolateSessionId("),
                "群内生图回调文案必须使用群覆盖并隔离会话");

        String[] excludedSources = new String[]{
                "RoleplayImageContextService.java","RoleplayStickerVisualSelector.java",
                "RoleplayExpressionVectorService.java","RoleplayPrivateChatService.java",
                "RoleplayFriendMemoryService.java","RoleplayFriendRequestService.java",
                "RoleplayGlobalMemoryService.java","RoleplayEvalService.java"
        };
        for (String excludedSource : excludedSources) {
            String source = readSource(excludedSource);
            check(!source.contains("groupReplyProfileService")
                            && !source.contains("operationProfile("),
                    excludedSource+" 属于视觉、向量、私聊或非群后台任务，不得套用群文本模型");
        }
        check(readSource("RoleplayPrivateChatService.java")
                        .contains("params.put(\"profile\",config.aiProfile)"),
                "私聊生成必须继续使用原 profile");

        String commandSource = readSource("RoleplayCommand.java");
        int permissionIndex = commandSource.indexOf("sender.hasPermission(CommandPermission.BOT_ADMIN)");
        int modelIndex = commandSource.indexOf("\"model\".equals(action)");
        check(permissionIndex >= 0 && modelIndex > permissionIndex,
                "model 子命令必须位于 BOT_ADMIN 权限检查之后");
        check(commandSource.contains("compactNow("),"context compact 必须使用当前群有效预算");
        String modelHandler = readSource("RoleplayModelCommandHandler.java");
        check(modelHandler.contains("sender.getGroupID()") && modelHandler.contains("请在群聊中使用")
                        && modelHandler.contains("有效窗口"),
                "model 命令必须只操作当前群并展示有效窗口");

        String schemaSource = readSource("RoleplaySchemaService.java");
        check(schemaSource.contains("ensureColumn(RoleplayService.GROUP_TABLE,\"replyProfile\"")
                        && schemaSource.contains("`replyProfile` TEXT NOT NULL DEFAULT ''"),
                "群表必须包含 replyProfile 自动补列迁移");
    }

    private static JSONObject catalog(String defaultProfile,ProfileSpec... profiles) {
        JSONObject root = new JSONObject(true);
        root.put("status",true);
        root.put("defaultProfile",defaultProfile);
        JSONArray array = new JSONArray();
        for (ProfileSpec spec : profiles) {
            if (spec == null) continue;
            JSONObject item = new JSONObject(true);
            item.put("name",spec.name);
            if (spec.provider != null) item.put("provider",spec.provider);
            if (spec.includeWindow) item.put("contextWindow",spec.window);
            item.put("model","secret-model");
            item.put("baseUrl","http://10.0.0.9/private");
            item.put("apiKey","sk-secret-test");
            array.add(item);
        }
        root.put("profiles",array);
        return root;
    }

    private static ProfileSpec profile(String name,String provider,int window) {
        return new ProfileSpec(name,provider,window,true);
    }

    private static ProfileSpec profileWithoutWindow(String name,String provider) {
        return new ProfileSpec(name,provider,null,false);
    }

    private static ProfileSpec profileRawWindow(String name,String provider,Object window) {
        return new ProfileSpec(name,provider,window,true);
    }

    private static final class ProfileSpec {
        private final String name;
        private final String provider;
        private final Object window;
        private final boolean includeWindow;

        private ProfileSpec(String name,String provider,Object window,boolean includeWindow) {
            this.name = name;
            this.provider = provider;
            this.window = window;
            this.includeWindow = includeWindow;
        }
    }

    private static String repeat(char value,int count) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < count; i++) builder.append(value);
        return builder.toString();
    }

    private static int count(String source,String token) {
        if (source == null || token == null || token.isEmpty()) return 0;
        int result = 0;
        int index = 0;
        while ((index = source.indexOf(token,index)) >= 0) {
            result++;
            index += token.length();
        }
        return result;
    }

    private static String readSource(String fileName) {
        Path path = Paths.get("MBB-Roleplay","src","main","java","org","moboxlab","mbb","roleplay",fileName);
        if (!Files.exists(path)) {
            path = Paths.get("src","main","java","org","moboxlab","mbb","roleplay",fileName);
        }
        try {
            return new String(Files.readAllBytes(path),StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new AssertionError("无法读取源码进行调用边界检查："+path,e);
        }
    }

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class FakeBackend implements RoleplayGroupReplyProfileService.Backend {
        private String defaultProfile = "default";
        private final Map<Long,String> saved = new LinkedHashMap<>();
        private final List<String> warnings = new ArrayList<>();
        private final AtomicInteger saveCalls = new AtomicInteger();
        private JSONObject status;
        private long now = 1000000L;
        private long globalTokenLimit = 1_000_000L;
        private long minimumContextWindow = 20_000L;
        private long lastMinimumGroupID = -1L;

        @Override
        public String defaultProfile() {
            return defaultProfile;
        }

        @Override
        public String savedProfile(long groupID) {
            String profile = saved.get(groupID);
            return profile == null ? "" : profile;
        }

        @Override
        public void saveProfile(long groupID,String profile) {
            saveCalls.incrementAndGet();
            saved.put(groupID,profile == null ? "" : profile);
        }

        @Override
        public JSONObject aiStatus() {
            return status == null ? null : JSONObject.parseObject(status.toJSONString());
        }

        @Override
        public void warn(String message) {
            warnings.add(message);
        }

        @Override
        public long now() {
            return now;
        }

        @Override
        public long globalTokenLimit() {
            return globalTokenLimit;
        }

        @Override
        public long minimumContextWindow(long groupID) {
            lastMinimumGroupID = groupID;
            return minimumContextWindow;
        }
    }
}
