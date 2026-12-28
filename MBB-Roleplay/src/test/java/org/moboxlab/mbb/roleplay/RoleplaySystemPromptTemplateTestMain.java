package org.moboxlab.mbb.roleplay;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;

/**
 * 固定系统提示词 JSON 模板的释放、热加载、占位符和失败回退测试。
 */
public class RoleplaySystemPromptTemplateTestMain {
    public static void main(String[] args) throws Exception {
        testReleaseLoadAndReloadChange();
        testInvalidTemplatesFallback();
        testRenderPlaceholdersAndSections();
        testReloadWiring();
    }

    private static void testReleaseLoadAndReloadChange() throws Exception {
        Path directory = Files.createTempDirectory("mbb-roleplay-system-prompt-");
        try {
            RoleplaySystemPromptTemplate.ReleaseResult release =
                    RoleplaySystemPromptTemplate.ensureRuntimeFile(directory.toFile());
            Path file = directory.resolve(RoleplaySystemPromptTemplate.FILE_NAME);
            check(release.created && !release.existed && Files.isRegularFile(file),
                    "新数据目录必须自动释放 system-prompt.json");

            RoleplaySystemPromptTemplate.LoadResult first =
                    RoleplaySystemPromptTemplate.load(directory.toFile());
            check(!first.fallback && first.template.sections().size() >= 15,
                    "释放后的默认模板必须可以直接加载完整分区");

            String customOne = "{\"version\":1,\"description\":\"custom-one\",\"sections\":["
                    +"{\"title\":\"【自定义一】\",\"lines\":[\"第一条自定义规则\"]}]}";
            Files.write(file,customOne.getBytes(StandardCharsets.UTF_8));
            byte[] beforeEnsure = Files.readAllBytes(file);
            RoleplaySystemPromptTemplate.ReleaseResult again =
                    RoleplaySystemPromptTemplate.ensureRuntimeFile(directory.toFile());
            check(again.existed && !again.created
                            && Arrays.equals(beforeEnsure,Files.readAllBytes(file)),
                    "已有自定义模板绝不能被默认资源覆盖");

            RoleplaySystemPromptTemplate.LoadResult customFirst =
                    RoleplaySystemPromptTemplate.load(directory.toFile());
            String customTwo = "{\"version\":1,\"description\":\"custom-two\",\"sections\":["
                    +"{\"title\":\"【自定义二】\",\"lines\":[\"第二条自定义规则\"]}]}";
            Files.write(file,customTwo.getBytes(StandardCharsets.UTF_8));
            RoleplaySystemPromptTemplate.LoadResult customSecond =
                    RoleplaySystemPromptTemplate.load(directory.toFile());
            RoleplayConfig config = new RoleplayConfig();
            String firstPrompt = customFirst.template.render(config,true);
            String secondPrompt = customSecond.template.render(config,true);
            String firstFingerprint = RoleplayAiMetadata.fingerprint(firstPrompt);
            String secondFingerprint = RoleplayAiMetadata.fingerprint(secondPrompt);
            check(!firstPrompt.equals(secondPrompt)
                            && firstPrompt.contains("【自定义一】")
                            && secondPrompt.contains("【自定义二】")
                            && !firstFingerprint.equals(secondFingerprint),
                    "修改 JSON 后重新加载必须改变最终稳定提示词和 fingerprint");
        } finally {
            Files.deleteIfExists(directory.resolve(RoleplaySystemPromptTemplate.FILE_NAME));
            Files.deleteIfExists(directory);
        }
    }

    private static void testInvalidTemplatesFallback() throws Exception {
        Path directory = Files.createTempDirectory("mbb-roleplay-system-prompt-bad-");
        try {
            RoleplaySystemPromptTemplate.LoadResult missing =
                    RoleplaySystemPromptTemplate.load(directory.toFile());
            check(missing.fallback && missing.warning.contains("文件不存在"),
                    "缺少运行目录模板时必须明确告警并回退默认模板");

            Path file = directory.resolve(RoleplaySystemPromptTemplate.FILE_NAME);
            Files.write(file,"{bad json".getBytes(StandardCharsets.UTF_8));
            RoleplaySystemPromptTemplate.LoadResult invalidJson =
                    RoleplaySystemPromptTemplate.load(directory.toFile());
            check(invalidJson.fallback && invalidJson.warning.contains("JSON 解析失败"),
                    "非法 JSON 必须安全回退默认模板并给出解析告警");

            Files.write(file,"{\"version\":1,\"sections\":[]}".getBytes(StandardCharsets.UTF_8));
            RoleplaySystemPromptTemplate.LoadResult emptySections =
                    RoleplaySystemPromptTemplate.load(directory.toFile());
            check(emptySections.fallback && emptySections.warning.contains("sections 不能为空"),
                    "空 sections 必须安全回退默认模板并给出结构告警");

            Files.write(file,("{\"version\":1,\"sections\":[{\"title\":\"【测试】\","
                    +"\"lines\":[123]}]}").getBytes(StandardCharsets.UTF_8));
            RoleplaySystemPromptTemplate.LoadResult invalidStructure =
                    RoleplaySystemPromptTemplate.load(directory.toFile());
            check(invalidStructure.fallback && invalidStructure.warning.contains("必须是字符串"),
                    "非法行结构必须安全回退默认模板");

            RoleplaySystemPromptTemplate.LoadResult emergency =
                    RoleplaySystemPromptTemplate.load(file.toFile(),new byte[0]);
            check(emergency.fallback && "emergency".equals(emergency.source)
                            && !emergency.template.render(new RoleplayConfig(),true).trim().isEmpty(),
                    "打包默认模板也损坏时必须启用最小安全回退而不能崩溃");

            String fallbackPrompt = invalidJson.template.render(new RoleplayConfig(),true);
            check(fallbackPrompt.contains("拥抱、牵手、贴贴、依偎")
                            && fallbackPrompt.contains("现实隐私只做模糊处理"),
                    "回退模板必须保留当前完整默认规则");
        } finally {
            Files.deleteIfExists(directory.resolve(RoleplaySystemPromptTemplate.FILE_NAME));
            Files.deleteIfExists(directory);
        }
    }

    private static void testRenderPlaceholdersAndSections() {
        RoleplayConfig config = new RoleplayConfig();
        config.initialAffinity = 83;
        config.replySegmentMaxChars = 77;
        RoleplaySystemPromptTemplate template = RoleplaySystemPromptTemplate.bundled();
        String withLibrary = template.render(config,true);
        String withoutLibrary = template.render(config,false);
        check(withLibrary.contains("初始好感度为 83/100")
                        && withLibrary.contains("硬上限 77 字")
                        && !withLibrary.contains("{{INITIAL_AFFINITY}}")
                        && !withLibrary.contains("{{REPLY_SEGMENT_MAX_CHARS}}")
                        && !withLibrary.contains("{{KNOWLEDGE_ANSWER_RULE}}"),
                "初始好感、单条上限和知识库占位符必须完成替换");
        check(withLibrary.contains("优先用知识库里的学生条目回答")
                        && withoutLibrary.contains("优先参考“被提到的学生详细设定”")
                        && !withoutLibrary.contains("优先用知识库里的学生条目回答"),
                "KNOWLEDGE_ANSWER_RULE 必须按学生知识库开关渲染两套文案");
        check(withLibrary.contains("拥抱、牵手、贴贴、依偎这类非露骨亲密互动")
                        && withLibrary.contains("我不展开露骨或性化细节，也不主动升级话题")
                        && !withLibrary.contains("亲密内容只用含蓄和留白带过")
                        && !withLibrary.contains("不展开具体过程"),
                "默认 JSON 必须保留当前亲密边界且不得恢复旧回避句");

        String[] requiredSections = new String[]{
                "【我的视角】","【身份关系】","【亲密与边界】","【聊天身份】","【发言识别】",
                "【知识库回答】","【回复长度】","【用词与句法】","【表达节奏】","【幽默与谐音】",
                "【自然聊天边界】","【时间与话题】","【引用与媒体】","【表达锚点】","【输出纪律】"
        };
        for (String section : requiredSections) {
            check(withLibrary.contains(section),"默认模板缺少固定规则分区："+section);
        }
        check(RoleplayPromptAssembler.humorRulesText()
                        .equals(template.sectionText("【幽默与谐音】"))
                        && RoleplayPromptAssembler.naturalChatRulesText()
                        .equals(template.sectionText("【自然聊天边界】")),
                "兼容规则入口必须从同一份 JSON 默认模板读取，避免 Java 与 JSON 漂移");

        String assemblerSource = readSource("RoleplayPromptAssembler.java");
        check(!assemblerSource.contains("下面所有规则都在描述我自己")
                        && !assemblerSource.contains("拥抱、牵手、贴贴、依偎")
                        && assemblerSource.contains("template.render(service.config()")
                        && assemblerSource.contains("fingerprint(buildStableSystemPrompt(groupID))")
                        && assemblerSource.contains("assembleStableMaterials(groupID)+stableRulesText()+toolPolicyText()"),
                "群聊稳定提示词必须以已加载模板为运行时真源，不能在 Java 保留整段固定文案");
    }

    private static void testReloadWiring() {
        String pluginSource = readSource("RoleplayPlugin.java");
        String serviceSource = readSource("RoleplayService.java");
        check(count(pluginSource,"saveDefaultSystemPrompt();") >= 2
                        && pluginSource.contains("RoleplaySystemPromptTemplate.ensureRuntimeFile(new File(getDataFolder()))"),
                "onLoad 和 reloadRoleplay 都必须检查并释放缺失的系统提示词文件");
        check(serviceSource.contains("this.config = config;")
                        && serviceSource.contains("this.persona = persona;")
                        && serviceSource.contains("promptAssembler.reload();"),
                "RoleplayService.reload 必须在配置和角色更新后重新读取系统提示词模板");
    }

    private static int count(String source,String token) {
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
            throw new AssertionError("无法读取源码："+path,e);
        }
    }

    private static void check(boolean condition,String message) {
        if (!condition) throw new AssertionError(message);
    }
}
