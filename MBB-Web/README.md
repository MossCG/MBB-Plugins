# MBB-Web

MoBoxBot 的单实例 Web 运维控制台。默认只监听 `127.0.0.1:18766`，不依赖 Node、CDN、前端框架或外部数据库。

## 功能

- OneBot 连接状态、进程运行时间、JVM 内存和线程数。
- 插件数量、启用数量、监听器、任务和命令统计。
- 本次控制台运行期间的群消息、私聊、通知、请求和元事件计数，不保存正文。
- 插件列表、依赖、版本、API 版本和资源数量。
- 插件启用、停用和重载，操作写入 `plugin_mbb_web_audit`。
- 命令清单、权限来源和用法。

## 配置

首次启动会释放 `config.yml`。`accessToken` 留空时会自动生成并写回配置。

```yaml
enable: true
bindHost: "127.0.0.1"
port: 18766
accessToken: ""
sessionHours: 12
```

远程访问必须放在 HTTPS 反向代理后，并将 `secureCookie` 改为 `true`。不要直接暴露 HTTP 端口到公网。

## 命令

| 命令 | 权限 | 说明 |
|---|---|---|
| `/web status` | `BOT_ADMIN` | 查看控制台地址和运行状态 |
| `/web reload` | `BOT_ADMIN` | 重新加载配置并重启控制台 |

`MBB-Web` 自身不能从网页停用或重载，避免操作中途断开管理入口。
