# MBB-Plugins

MoBoxBot 独立插件仓库。

插件统一命名 `MBB-xxx`，每个插件独立构建、独立 `plugin.json`、独立版本号。

## 插件列表

| 插件 | 指令/触发 | 权限 | 说明 |
|---|---|---|---|
| [MBB-Admin](docs/MBB-Admin.md) | `/admin` | `OWNER` | 增删查管理员 |
| [MBB-AntiSpam](docs/MBB-AntiSpam.md) | `/antispam ...` | `BOT_ADMIN` | 群聊刷屏治理：连发、复读、超长文本与艾特刷屏 |
| [MBB-AI](docs/MBB-AI.md) | `/ai status/usage/reload` | `OWNER` | 公用 AI 服务，OpenAI 兼容协议 |
| [MBB-AIGuard](docs/MBB-AIGuard.md) | `/guard ...` | `BOT_ADMIN` | AI 群聊风险审查，支持规则、行为画像和白名单 |
| [MBB-BotHub](docs/MBB-BotHub.md) | `/hub ...` | `BOT_ADMIN` | 多机器人协作中枢：peer 注册与选主、共享识图缓存、回合权、任务去重与互聊熔断 |
| [MBB-Chat](docs/MBB-Chat.md) | `/chat <内容>`、`/chat new`、`/chat persona` | 管理员或白名单 | AI 对话，每人独立上下文与人设 |
| [MBB-ChatStat](docs/MBB-ChatStat.md) | `/chatstat group/user` | `BOT_ADMIN` | 统计群聊内容或某人在所有可见群的发言，可接 AI 总结 |
| [MBB-ComfyUI](docs/MBB-ComfyUI.md) | `/comfyui status/reload/test` | `BOT_ADMIN` | 按群独立冷却的 ComfyUI 生图服务，供 Roleplay 的 `draw` 工具调用 |
| [MBB-QQ](docs/MBB-QQ.md) | `/qq status/audit/members/qzone/reload` | `BOT_ADMIN` | QQ 群资料、成员导出、互动与媒体、好友/群管理、owner 退群、Qzone 和群事件通知 |
| [MBB-Help](docs/MBB-Help.md) | `/help` | `EVERYONE` | 按权限分区的命令帮助图片 |
| [MBB-Leave](docs/MBB-Leave.md) | `/leave [消息]` | `OWNER` | 发送退群消息后退出当前群 |
| [MBB-PigHub](docs/MBB-PigHub.md) | `来只猪猪` | `EVERYONE` | 随机 PigHub 猪猪图片 |
| [MBB-Ping](docs/MBB-Ping.md) | `/ping` | `BOT_ADMIN` | 测试机器人是否运行中 |
| [MBB-Plugins](docs/MBB-Plugins.md) | `/plugins` | `OWNER` | 插件列表与管理 |
| [MBB-Poke](docs/MBB-Poke.md) | 戳一戳 | 无 | 多行回复序列、回戳、图片 |
| [MBB-Poll](docs/MBB-Poll.md) | `/poll`、`/vote` | `BOT_ADMIN` / `EVERYONE` | 群投票 |
| [MBB-Random](docs/MBB-Random.md) | `/random` | `EVERYONE` | 指定范围随机数 |
| [MBB-Reload](docs/MBB-Reload.md) | `/reload` | `OWNER` | 重载主程序配置 |
| [MBB-Remind](docs/MBB-Remind.md) | `/remind` | `BOT_ADMIN` | 定时提醒 |
| [MBB-Roleplay](docs/MBB-Roleplay.md) | `/role ...` | `BOT_ADMIN` | 按角色设定参与群聊和私聊，支持跨群语义记忆、随机刻主动互动、情绪、原生工具、联网检索与私有工作区 |
| [MBB-Status](docs/MBB-Status.md) | `/status` | `BOT_ADMIN` | 系统运行状态 |
| [MBB-Sticker](docs/MBB-Sticker.md) | `/sticker ...` | `EVERYONE` / `BOT_ADMIN` | 表情包收录、AI 情绪标签检索、随机发送与角色主动收藏 |
| [MBB-Trpg](docs/MBB-Trpg.md) | `/trpg ...`、`/r`、`/roll` | `EVERYONE` / `GROUP_ADMIN` / `BOT_ADMIN` | 群内跑团主持：d100 检定、局面状态机、剧本导入与生成、可选 AI 主持叙述 |
| [MBB-Vision](docs/MBB-Vision.md) | `/vision ...` | `BOT_ADMIN` | 公用识图与本地缓存，供表情包和角色扮演调用 |
| [MBB-Version](docs/MBB-Version.md) | `/version` | `BOT_ADMIN` | 版本信息图片 |
| [MBB-Web](docs/MBB-Web.md) | `/web status/reload` | `BOT_ADMIN` | 单实例 Web 运维控制台：运行总览、事件计数、插件管理和命令清单 |
| [MBB-Welcome](docs/MBB-Welcome.md) | `/welcome` | `BOT_ADMIN` | 群进群退群消息 |

## 依赖

插件编译只依赖主程序 JAR：

```text
D:\CodeX\Projects\MoBoxBot\out\MoBoxBot.jar
```

插件运行时不要打包 MoBoxLib、fastjson、sqlite-jdbc、Java-WebSocket。

## 构建单个插件

```powershell
cd MBB-Ping
.\build.ps1
```

可用 `-Bot` 指定主程序 JAR：

```powershell
.\build.ps1 -Bot "D:\CodeX\Projects\MoBoxBot\out\MoBoxBot.jar"
```

产物：

```text
MBB-Ping\out\MBB-Ping.jar
```

## 构建全部插件

```powershell
.\build-all.ps1 -Bot "D:\CodeX\Projects\MoBoxBot\out\MoBoxBot.jar"
```

全部构建成功后，脚本会把所有插件 JAR 汇总复制到：

```text
out\
```

同时生成插件版本清单：

```text
out\versions.json
```

将清单放到 `./MoBoxBot/plugins/MBB-Plugins/versions.json` 后，可使用 `/plugins check` 检查更新。

例如：

```text
out\MBB-Ping.jar
out\MBB-Status.jar
```

## 安装插件

复制到主程序运行目录：

```text
D:\CodeX\Projects\MoBoxBot\out\MoBoxBot\plugins\
```

新插件首次加载需要重启 MoBoxBot。已加载插件可以在控制台执行：

```text
plugin reload MBB-Ping
```

## 发布

插件仓库使用根目录 `version.txt` 作为 Release 版本。

推送 `master` 后，GitHub Actions 会：

1. 检出并构建 MoBoxBot。
2. 批量构建全部插件。
3. 从根目录 `out/` 读取全部插件 JAR，并打包为 `MBB-Plugins.zip`。
4. 自动创建或更新 Release，并上传压缩包。

Release 中只保留一个下载项 `MBB-Plugins.zip`，解压后可以得到全部 `MBB-*.jar`。

## 文档

- [CONTRIBUTING.md](CONTRIBUTING.md)：开发与提交规范
- [AGENTS.md](AGENTS.md)：协作约束
- [update.md](update.md)：插件仓库更新日志
- MoBoxBot 主程序文档：`D:\CodeX\Projects\MoBoxBot`

## 许可证

Apache License 2.0，见 [LICENSE](LICENSE)。

第三方声明见 [NOTICE](NOTICE)。
