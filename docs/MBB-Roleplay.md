# MBB-Roleplay

MoBoxBot 角色扮演插件。插件读取 persona 文件，让角色以普通群成员的方式参与群聊，并维护记忆、情绪、用户关系和外部技能。

本页是总览。命令、记忆、情绪、集成、配置和多角色部署分别见分册。

## 功能分区

| 分区 | 主要能力 | 详细文档 |
|---|---|---|
| 会话与回复 | 群聊与 owner/好友制私聊、追加式频道上下文与 1M 窗口压缩、稳定缓存前缀与识图、参与概率、消息合批、路由判断、引用回复 | [回复架构](roleplay/architecture.md) |
| 记忆系统 | 跨群短期、长期、永久、个人记忆；私聊私有长期记忆、来源保留、相关性注入、合并、备份与恢复 | [记忆系统](roleplay/memory.md) |
| 统一大脑与活动 | `self / shared / group / user` 访问边界、全局自我记忆、外部活动插件 `activity_plan / activity_run` 协议 | [记忆系统](roleplay/memory.md) / [插件集成](roleplay/integrations.md) |
| 情绪与关系 | 群级情绪、好感、信任、厌烦、黑名单、用户关系原因 | [情绪与关系](roleplay/emotion.md) |
| 反馈与表达 | 主动发言反馈、注意力漂移、每日复盘、群内表达候选提取与管理员复核 | [回复架构](roleplay/architecture.md) |
| 资料与提示词 | persona、台词语料、知识库、提示词缓存前缀 | [回复架构](roleplay/architecture.md) / [技能与集成](roleplay/integrations.md) |
| 技能与外部插件 | 提醒、识图、表情包、ComfyUI 生图、戳回去 | [技能与集成](roleplay/integrations.md) |
| 多角色部署 | 其他角色机器人 QQ、接话概率、连续往返限制、名称识别 | [多角色部署](roleplay/multi-role.md) |
| 免打扰 | 群员自助加入名单，角色不再主动搭话，只回应主动叫到自己的消息 | [命令](roleplay/commands.md) |
| 命令与配置 | 全部管理命令、配置项、按群文本推理模型覆盖、默认性能、构建和升级 | [命令](roleplay/commands.md) / [配置与部署](roleplay/configuration.md) |
| 训练语料采集 | `/role learn` 把任意群消息和前后文存成训练样本，供后续微调使用 | [技能与集成](roleplay/integrations.md) |
| 本地模型实验 | `/role train` 仍可把群消息导出成 ShareGPT 交给本地 MBB-Model 训练；独立风格层已合并到回复复核，训练能力保留供后续评估 | [技能与集成](roleplay/integrations.md) |
| 工具与工作区 | 按需加载原生工具、QQ 工具、表情包主动收藏、图片导入与媒体索引、结构化笔记、草稿归档、多轮检索、私有工作区版本/回收站、工具回合恢复 | [工具与工作区](roleplay/tools.md) |
| 待办与时间 | 用户待办、角色自身待办、完成与延后、提醒联动、时区时间计算 | [工具与工作区](roleplay/tools.md) |

## 核心流程

```mermaid
flowchart TD
    subgraph ENTRY["事件入口 RoleplayListener"]
        E1["群消息 GroupMessageEvent"]
        E2["戳一戳 NoticeEvent notice/poke"]
        E3["私聊 PrivateMessageEvent"]
    end

    E2 --> POKE{"MBB-Poke 已启用？"}
    POKE -->|是| POKE1["交给 MBB-Poke，本插件跳过"]
    POKE -->|否| T0["提交插件任务线程"]
    E1 --> T0
    E3 --> PCHAT["RoleplayPrivateChatService：稳定前缀 / 识图 / 私聊记忆"]

    T0 --> GATE{"插件开关 + 群级开关"}
    GATE -->|关闭| END0["本轮结束"]
    GATE -->|开启| BATCH["按群自适应消息防抖（默认 natural）"]

    BATCH --> SERIAL["同群串行：同一时刻只有一个回合"]
    SERIAL --> PREP["准备阶段 prepareMessage()"]

    subgraph PREP_STAGE["准备阶段"]
        P1["黑名单 / 免打扰名单过滤"]
        P2["指令、空消息、其他角色机器人的图片与表情过滤"]
        P3["指向判定：艾特 > 引用 > 称呼 > 续聊"]
        P4["图片上下文记录（原图留给 MBB-Vision）"]
        P5["消息流水 + 话题疲劳 + 情绪观察"]
        P6["提醒识别 RoleplayReminderService"]
    end

    PREP --> P1 --> P2 --> P3 --> P4 --> P5 --> P6
    P6 --> RRATE["rateLimited()：回复冷却与每小时频控"]
    RRATE -->|冷却中| END1["保持沉默"]
    RRATE --> ROUTE["路由层 RoleplayRouter → MBB-AI"]

    ROUTE --> RR{"需要回复？"}
    RR -->|否| END2["保持沉默"]
    RR -->|是| CHANCE["概率判定 + 情绪修正 adjustReplyChance()"]
    CHANCE --> ASSEMBLE["资料装配：persona / 记忆 / 群员印象 / 语料 / 知识库"]
    ASSEMBLE --> GEN["生成层 → MBB-AI chat + tools"]
    GEN --> TOOL{"tool_search / tool_calls？"}
    TOOL -->|是| TOOLLOOP["执行工具 → 结果回模型"]
    TOOLLOOP --> GEN
    TOOL -->|否| PARSE["解析最终结构化结果"]
    PARSE --> STYLE["重复拦截 + 回复复核"]
    STYLE --> SEND["发送：文本 / 引用 / 分段"]

    SEND --> SKILL["兼容技能执行 RoleplaySkillRegistry"]
    SKILL --> SK1["sticker → MBB-Sticker"]
    SKILL --> SK2["draw → MBB-ComfyUI"]
    SKILL --> SK3["reminder / memory / global-memory / poke-back"]

    SEND --> ASYNC["异步后处理"]
    ASYNC --> AS1["情绪分析：心情 / 精力 / 耐心"]
    ASYNC --> AS2["好感 / 信任 / 厌烦 + 群员个人记忆"]
    ASYNC --> AS3["记忆整理：短期 / 长期 / 永久"]
```

路由层只判断“要不要回复、带哪些技能、带哪些资料”，固定规则保留否决权。被直接艾特、被引用回复、冷却状态等硬规则不会被模型推翻。

## 记忆结构

```mermaid
flowchart TD
    MSG["已过滤的群聊消息"] --> EXTRACT["记忆整理：MBB-AI 分批提取"]
    EXTRACT --> ST["短期记忆：跨群滚动摘要，原群状态保留"]
    EXTRACT --> LT["长期记忆：跨群读取，保留来源和 subjectID"]
    EXTRACT --> GM["永久记忆：跨群共享，仅白名单群学习"]

    EMO["情绪分析（异步，MBB-AI）"] --> MM["群员个人记忆：每个 QQ 一份全局档案"]
    EMO --> REL["关系状态：好感 / 信任 / 厌烦 + 情绪原因"]
    PRIVATE["私聊消息达到阈值"] --> FM["好友长期记忆：偏好 / 相处 / 边界 / 重要信息"]

    ST --> ASSEMBLE["本轮资料装配"]
    LT --> ASSEMBLE
    GM --> ASSEMBLE
    MM --> ASSEMBLE
    FM --> ASSEMBLE
    REL --> ASSEMBLE
    ASSEMBLE --> PROMPT["角色系统提示词（动态块）"]

    LT -->|超过 maxLongMemories| MERGE["相似排序 + 分批 AI 合并"]
    GM -->|超过 globalMemoryMaxItems| GMERGE["分批 AI 合并"]
    ST --> BACKUP["/role memory backup 全量快照"]
    LT --> BACKUP
    GM --> BACKUP
    EMO --> BACKUP
```

记忆只作为背景资料注入，不等于每轮都要复述。短期记忆在 `groupID=0` 维护跨群滚动摘要，群级结构化上下文单独维护当前群的话题、背景、进展、待办和约定，长期记忆保留来源群后跨群读取，永久记忆继续跨群共享，群员个人记忆按 QQ 维护，好友长期记忆只在和本人交流时注入；其他群的原始流水不会直接注入当前群。用户明确纠正称呼或偏好时可以用 `profile_update` 修订档案，普通群员不能修改他人档案。好感按 QQ 跨群取最高值，信任、厌烦和情绪原因仍按群隔离。

## 私聊与随机刻

私聊由 `PrivateMessageEvent` 进入独立的 `RoleplayPrivateChatService`。默认只响应 owner 和机器人 QQ 好友，
好友列表通过 `get_friend_list` 缓存，查询失败时拒绝非 owner 私聊；旧 `privateChatWhitelist` 仅保留配置兼容。
私聊按用户串行排队，图片和表情包会短暂等待补充文字；`input_status` 会在最后一次输入状态后继续等待 3 秒，
并受 10 秒绝对上限约束。生成期间的新消息会合并重生成或进入下一轮，不再直接丢弃。
私聊不会进入群消息合批或群话题疲劳。
私聊提示词分为固定前缀和动态块，关系、记忆和近期私聊放在固定人设之后，当前时间进入 user 消息，
以提高服务端提示词缓存命中率。
私聊图片会先经过 `MBB-Vision`，私聊长期结论以 `visibility=private` 写入记忆表，只在同一用户的私聊中读取。

`RoleplayRandomTickService` 每隔 10 到 30 分钟检查普通随机刻，`00:00-08:00` 只调度不执行。群话题先做群主动频率和去重判断，再由模型选择；主动群话题由程序从最近 24 小时活跃群中按角色发言量加权选择。正文只使用该群自己的近期上下文和群短期摘要，并使用群独立的 AI 会话，禁止把 A 群内容带到 B 群。8:00 到 10:00 还会检查主动早安：昨天至少有 3 条真人消息的群按活跃度加权，默认当天有 80% 概率启用，每个早晨最多 3 个群、每个群每天一次，并且每个随机刻只处理一个群。

私聊主动追问是独立通道，不依赖普通随机刻的 10 到 30 分钟间隔：每条新的用户私聊事件在 2 分钟后获得一次追问机会；模型可以判断这次不发送，发送、跳过或失败都会把该事件标记为已处理，同一事件不会重复追问，只有用户发来新的私聊消息才会开启下一次机会。若最近用户或角色消息已经表达晚安、睡了、关灯、明天见等收尾含义，则该事件直接结束且只记录一次状态。Qzone 随机刻按白天、晚间、深夜概率进入候选，晚间概率最高；随机刻通道当日最多 2 条，其他 Qzone 入口不受这条随机刻上限限制，只统一计入 MBB-QQ 的发布计数。

外部活动插件使用独立的 `RoleplayActivityScheduler`，不会挤占普通随机刻的间隔。插件通过 `activity_plan` 声明 3-6 小时等运行间隔、每日上限和优先级，通过 `activity_run` 返回活动摘要、自我记忆和可选分享候选。调度器同一时间只执行一个活动，写入统一大脑 `self` 记忆，并负责私聊、群聊或 Qzone 的最终发送；B 站、购物等平台 API 保留在各自插件。

## 分层回复

```mermaid
flowchart LR
    A["当前消息或合批文本"] --> B["路由层：MBB-AI 小提示词"]
    B --> C{"reply = true？"}
    C -->|否| D["沉默"]
    C -->|是| E["资料装配：稳定前缀 + 动态资料"]
    E --> F["生成层：MBB-AI chat + core tools"]
    F --> T{"需要更多能力？"}
    T -->|是| S["tool_search 加载工具 → 多轮工具调用"]
    S --> F
    T -->|否| G["最终结构化结果 text / quote / segments"]
    G --> H["执行层：回复清洗 / 复核 / 发送"]
    H --> I["发送文本 / 引用 / 分段"]
    H --> J["技能：sticker / draw / reminder / memory / poke-back"]
    I --> K["情绪与记忆异步更新"]
    J --> K
```

- 路由层：判断指向、兴趣、技能提示和资料，保持轻量。
- 资料层：persona、记忆、群员印象、最近上下文、语料、知识库按优先级和单项预算注入。
- 生成层：原生工具调用与最终回复共用同一套协议；旧 `actions` 只做兼容。
- 执行层：发送文本、引用、工具结果和旧技能动作。
- 回复复核与风格后处理：独立风格层已合并到复核层，统一处理角色口吻、AI 味、链接、长句简写、换行、分句和句号规则；任何心情都用换行代替句号，固定关系称呼由本地校验保护。

## 按群文本推理模型

管理员可以在群聊中使用 `/role model status`、`/role model set <profile>` 和 `/role model reset`
为当前群切换文本推理模型。覆盖持久化在 `plugin_mbb_roleplay_group.replyProfile`，空字符串继承
各调用点原有专用 profile 和 `config.aiProfile`；`set` 会通过 MBB-AI `status` 实时校验 profile、
provider 和有效的 `contextWindow`。显式覆盖生效时，该群的路由、主回复与工具循环、戳一戳、回复复核、
上下文压缩、群记忆整理/合并、每日复盘、情绪分析、表达审核、含群候选时的随机刻决策与群内容、群提醒和生图文案
统一使用实际生效 profile；没有显式覆盖时仍使用原有专用配置。无群候选的 Qzone 随机刻、私聊、
好友记忆与好友申请、全局永久记忆维护和评测保持原逻辑；图片理解、表情视觉选择和向量调用保持独立
profile，不会被群文本模型覆盖。

每回合按 `min(全局窗口, profile.contextWindow)` 计算有效窗口，并贯穿动态资料、图片余量、压缩、
最终请求和工具循环；工具超限时成对裁掉旧工具调用并保留最新配对，仍不足则无工具收尾。切换模型
不会清空群聊历史；显式覆盖 profile 使用独立摘要和压缩游标，群聊 provider `sessionId` 同时按实际
profile 隔离。切回原 profile 会恢复它的压缩状态和会话命名空间。已保存 profile 在运行时缺失、
窗口无效时回退 `aiProfile` 并限频告警，不写回数据库，profile 恢复后自动继续生效；私聊和非群后台
任务不读取该覆盖。

## 按群回复复核

管理员可用 `/role reply-review status|on|off` 为当前群单独关闭或重新开启回复复核层。该覆盖保存在
`plugin_mbb_roleplay_group.replyReviewEnabled`，缺省跟随全局 `replyReviewEnable`。关闭后本群的
普通回复、合批回复和戳一戳回复都不再发送复核 AI 请求，也不执行复核层改写；发送前的结构解析、
去舞台化清洗、链接过滤、句号规范和最终分句仍作为安全与投递兜底保留。`/role review [now]`
每日复盘、私聊和其他调用点不受此开关影响。

## 按群记忆、persona 与互聊上限

管理员可以在当前群使用 `/role memory global-inject status|on|off` 控制跨群/全局记忆的提示词注入和
`memory_search` 可见性，关闭后保留当前群上下文、个人印象、好友档案、群记忆和工具记忆，且不停写记忆。
`/role persona group status|set <文件名>|reset` 支持按群选择数据目录内的合法 persona，群覆盖优先于
全局，文件失效时回退并自动恢复；群 persona 覆盖本群提示词、称呼、情绪、记忆/复盘、随机刻、提醒、生图
和语料，但沿用全局角色命名空间以免已有历史失联。`/role bot group-max status|set <1-10>|reset`
为当前群设置机器人互聊连续回应上限，全局 `/role bot max` 保持原行为。三者持久化在群表新列，
旧库自动迁移，并进入记忆备份 `version=11`。

## 提示词装配

系统提示词按稳定性排序：persona、规则、工具分类和输出格式放在前缀，情绪、记忆、工具结果、最近群聊和当前消息依次靠后。

群聊固定规则保存在数据目录的 `system-prompt.json`，与 `persona-*.json` 同级。插件首次加载时只在该文件
不存在时释放 JAR 默认模板，已有文件不会覆盖；执行 `/role reload` 或重载插件会重新读取磁盘文件、
替换内存模板并更新稳定提示词指纹。模板使用 `sections` 数组和逐行 `lines`，保留
`{{INITIAL_AFFINITY}}`、`{{REPLY_SEGMENT_MAX_CHARS}}`、`{{KNOWLEDGE_ANSWER_RULE}}` 占位符。
文件缺失、JSON 解析失败、结构无效或 `sections` 为空时记录明确中文告警并回退 JAR 默认模板，不影响启动和回复。
每回合只渲染内存模板，不重复读盘；动态资料、persona、工具能力索引、本轮指令和输出格式仍由代码拼接。

```mermaid
flowchart TB
    subgraph PREFIX["稳定前缀"]
        P1["persona 核心 / 外貌 / 学生摘要"]
        P2["通用规则 / 工具分类 / 输出格式"]
    end

    subgraph DYNAMIC["动态上下文"]
        D1["关系 / 情绪 / 注意力"]
        D2["群员印象 / 工具结果 / 短期记忆"]
        D3["长期与永久记忆 / 台词 / 知识库"]
        D4["user：当前时间 / 最近群聊背景 → 当前消息"]
    end

    P2 --> D1 --> D2 --> D3 --> D4
```

- 短期记忆和群级结构化上下文已经移出缓存前缀，避免每 `memoryUpdateMessages` 条消息或每次复盘就把前缀从中间打断。
- 角色自我描述、主回复和私聊规则默认使用第一人称；爱丽丝是明确例外，台词保留“爱丽丝明白了”这类第三人称自称。路由、复核、记忆整理等辅助模型提示保留任务说明口吻。
- 旧会话历史只保存 user / assistant / tool，不会保存 system 提示词。新请求会重新注入当前稳定前缀并过滤历史中的旧 system 记录，因此人设或提示词修改后无需清空旧对话即可在下一轮生效。
- 记忆和工具结果默认按当前消息相关性排序，属于动态内容。
- 首轮只发送核心 `tools` schema；`tool_search` 命中后，下一步请求增量加入新 schema，已加载工具不重排，消息历史继续沿用同一份追加式上下文。
- 群聊、工具、动态状态、当前消息、私聊和复核提示词均按功能标题与空行分区；回复只设单条上限，不设最低字数。
- 各资料保留单项上限；关闭 `contextHardLimitEnable` 只关闭总硬预算，不等于无限。
- `MBB-Persona/prompts/mbb-roleplay-system.md` 是可读审阅参考；实际运行时修改 `system-prompt.json`，执行 `/role reload` 即可生效。
- 当前消息放在用户消息最后，最近群聊只作为背景，降低模型回复旧消息的概率。
- 完整清单、每个资料 id 的优先级与字符上限见 [回复架构](roleplay/architecture.md)。

## 插件协作

Roleplay 自身不实现模型、识图和生图能力，而是通过插件服务名调用同仓库的其他 `MBB-*` 插件。下图标出当前实际的协作关系，可把它当作插件间集成的参考示例。

```mermaid
flowchart LR
    RP["MBB-Roleplay"]

    RP ==>|"chat：路由 / 回复 / 风格 / 记忆 / 情绪 / 提醒"| AI["MBB-AI（必需）"]
    RP ==>|"describe：图片与表情包识图 + 本地缓存"| VIS["MBB-Vision（可选）"]
    RP ==>|"tags / random / add：表情包发送与主动收藏"| ST["MBB-Sticker（可选）"]
    RP ==>|"status / generate：生图与群级冷却"| CU["MBB-ComfyUI（可选）"]
    RP -.->|"isEnabled：避免戳一戳重复响应"| POKE["MBB-Poke（可选）"]
    RP -.->|"复用同一套 AI profile 与并发限制"| CHAT["MBB-Chat（同生态参考）"]
    RP -.->|"内容风控交由独立插件，互不依赖"| GUARD["MBB-AIGuard（同生态参考）"]
```

协作要点：

1. Roleplay 只依赖服务名和 JSON 契约，`MBB-AI`、`MBB-Vision`、`MBB-Sticker`、`MBB-ComfyUI` 都是可插拔的：拿掉可选插件后，文本聊天、记忆、情绪和提醒仍然可用。
2. `MBB-AIGuard` 与 Roleplay 的分工是内容风险与角色扮演各管各的，二者互不依赖，可以同时启用；需要风控时不必改 Roleplay。
3. `MBB-Chat` 与 Roleplay 共用 `MBB-AI` 的 profile 与并发上限，多个 AI 插件同开时要注意 `MBB-AI` 的 `maxConcurrent` 需要覆盖它们的总并发。
4. `MBB-Poke` 与 Roleplay 的戳一戳能力互斥：检测到 `MBB-Poke` 启用时，Roleplay 主动让位，避免同一件事回两次。

## 快速开始

```text
/role enable
/role status
/role persona
/role reload
```

详细命令见 [命令分册](roleplay/commands.md)。

## 依赖与集成

| 插件 | 关系 | 用途 |
|---|---|---|
| `MBB-AI` | 必需 | 路由、回复、记忆、情绪、提醒识别等模型调用 |
| `MBB-Vision` | 可选 | 图片与表情包识图、缓存和原图上下文 |
| `MBB-Sticker` | 可选 | 表情包标签检索、随机发送与主动收藏 |
| `MBB-ComfyUI` | 可选 | 生图技能与生成完成回调 |

没有可选插件时，Roleplay 仍可使用文本聊天、记忆、情绪和提醒功能。

## 免打扰名单

名单内的群员不会被角色主动搭话：只有对方主动叫到角色（艾特、引用角色消息或用到角色名）时才回复，其他消息一律保持沉默，其他群员不受影响。与黑名单的区别是黑名单完全屏蔽该用户的消息和戳一戳，免打扰只关闭主动搭话。

```text
/role quiet add
/role quiet remove
/role quiet list
```

群员可以自己加入和退出名单；把他人加入名单、开关名单和清空名单需要机器人管理员。名单按群隔离，每个群的开关用 `/role quiet on|off` 单独保存；`quietReplyEnable` 只决定新群的默认开关。被免打扰的消息不进入上下文、不触发记忆整理和识图，角色不会记住这些内容。

推荐知识库：

[MossCG/MBB-Knowledge](https://github.com/MossCG/MBB-Knowledge)

把仓库中的 `knowledge/` 复制到 `plugins/MBB-Roleplay/knowledge/`，再执行 `/role kb reload` 即可使用。

persona 与台词语料由 `MBB-Persona` 私有仓库单独维护：`personas/` 复制到 `plugins/MBB-Roleplay/`，`corpus/` 复制到 `plugins/MBB-Roleplay/speech-corpus/`。

## 文档分册

| 文档 | 内容 |
|---|---|
| [回复架构](roleplay/architecture.md) | 路由、分层处理、消息合批、结构化输出、提示词缓存、重复拦截 |
| [记忆系统](roleplay/memory.md) | 四份记忆的分工、永久记忆、记忆标记、备份与清空 |
| [情绪与关系](roleplay/emotion.md) | 情绪基线、好感、信任、厌烦、黑名单和关系命令 |
| [技能与集成](roleplay/integrations.md) | 戳一戳、引用、提醒、台词语料、知识库和外部插件 |
| [多角色部署](roleplay/multi-role.md) | 多个角色机器人同群的识别和接话控制 |
| [命令分册](roleplay/commands.md) | 全部 `/role`、`/reminder` 命令 |
| [配置与部署](roleplay/configuration.md) | persona、配置项、默认性能、依赖、构建和升级 |

## 构建

```powershell
.\build.ps1
```

产物：

```text
out\MBB-Roleplay.jar
```
