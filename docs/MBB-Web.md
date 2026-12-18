# MBB-Web

`MBB-Web` 是 MoBoxBot 的单实例 Web 运维控制台。每个 MoBoxBot 进程独立运行一份，不设计多账号切换；
需要多个机器人时运行多个实例，每个实例配置自己的端口和访问口令。

## 功能

| 区域 | 内容 |
|---|---|
| 总览 | OneBot 连接、进程运行时间、JVM 内存、线程、Owner、管理员、插件与命令统计 |
| 事件计数 | 本次控制台启动后的群消息、私聊、通知、请求和元事件数量，不保存消息正文 |
| 插件管理 | 插件版本、API 版本、依赖、监听器、命令、任务，以及启用、停用、重载 |
| 命令清单 | 当前已注册命令、别名、权限、来源、说明和用法 |
| 操作审计 | 最近的网页插件启停和重载记录，不保存访问口令 |

## 配置

```yaml
enable: true
bindHost: "127.0.0.1"
port: 18766
accessToken: ""
sessionHours: 12
workerThreads: 4
maxBodyBytes: 65536
maxLoginFailures: 8
loginWindowSecond: 300
secureCookie: false
```

`accessToken` 留空或少于 24 个字符时，插件会生成新的随机口令并写回 `config.yml`。

## 安全边界

- 默认只监听 `127.0.0.1`。
- 会话 Cookie 使用 `HttpOnly` 和 `SameSite=Strict`，默认不启用 `Secure`，适配本机 HTTP。
- 远程访问必须放在 HTTPS 反向代理后，并设置 `secureCookie: true`。
- 登录失败按来源限速，内存会话有数量和有效期上限。
- 写操作必须来自当前页面的 `X-MBB-Web` 请求头，页面不提供跨域访问。
- 响应启用 CSP、`X-Frame-Options: DENY`、`nosniff` 和 `no-referrer`。
- 网页不执行任意 SQL、Shell 或 Java 表达式，也不直接操作数据库。
- `MBB-Web` 自身不能从网页停用或重载，避免操作过程中断开管理入口。

## HTTP 实现

使用 JDK 8 自带的 `com.sun.net.httpserver.HttpServer`，响应统一按 4KB 分块写入；写失败会把异常交回 HttpServer
清理连接。启动时还会在首次引用 HttpServer 前设置连接数、响应时间、空闲连接和请求读取时间上限。

## 命令

| 命令 | 权限 | 说明 |
|---|---|---|
| `/web status` | `BOT_ADMIN` | 查看控制台运行状态和地址 |
| `/web reload` | `BOT_ADMIN` | 重新读取配置并重启控制台 |

## 页面

- `/`：登录和控制台单页应用。
- `/app.css`：内置样式，不使用 CDN 或前端框架。
- `/app.js`：概览、插件、命令视图和会话处理。

页面轮询只刷新当前总览，插件和命令视图在需要时读取。插件表格在手机上使用容器横向滚动，不扩大整个页面宽度。
