# MCP 沙箱（PRoot Ubuntu）使用指南

> Issue #163：`runInSandbox` 启用路径打通 + 优质开源 MCP 服务器预置。
> 前置实现见 Issue #149（`ProotMcpProcessLauncher` 执行器）。

## 什么是沙箱 MCP

MCP 官方生态里绝大多数 server 是**本地命令**（`command` + `args`，如
`npx -y @modelcontextprotocol/server-filesystem /tmp`），通过 stdin/stdout 的
换行分隔 JSON-RPC 通信 —— 并不需要一台真正的服务器。

问题：Android 的 app 进程里没有 node/npx/python。**沙箱 MCP** 就是把这条
命令放进 App 内嵌的 PRoot Ubuntu rootfs 里执行（沙箱内已装 nodejs/npm），
宿主与沙箱进程之间仍然走同样的 stdio 管道 —— 上层协议零变化。

对应配置字段：`McpServerConfig.runInSandbox`（默认 `false` = 宿主直接 fork，
桌面 JVM 行为不变；`@Serializable` 默认值保证旧配置向后兼容）。

## 三个启用入口

| 入口 | 用法 |
| --- | --- |
| 市场页添加对话框 | 「市场 · MCP · 添加工具源」选**本地命令**形态，出现「在 PRoot 沙箱中运行」开关。rootfs 就绪时默认开启；未就绪时开关禁用并提示「需先安装 Ubuntu 环境」 |
| Agent 工具 `McpConnect` | 参数加 `"run_in_sandbox": true`（可选，v5 起默认 true；显式 false 才走宿主进程）。Android 上 STDIO 建议开启 —— 宿主没有 npx/node |
| 批量导入配置 | 社区通用 `{"mcpServers": {...}}` JSON 的条目里写 `"runInSandbox": true`（严格 Boolean，缺失落 false） |

## 预置服务器清单

App 启动时**幂等预置**以下条目（`enabled=false`，只预置不连接，在
「已安装 · MCP」里手动启用）：

| 名称 | 命令 | 说明 |
| --- | --- | --- |
| `fs-sandbox` | `npx -y @modelcontextprotocol/server-filesystem /workspace` | 沙箱内文件读写（作用域 `/workspace`） |
| `memory-sandbox` | `npx -y @modelcontextprotocol/server-memory` | 官方知识图谱记忆 |
| `everything-sandbox` | `npx -y @modelcontextprotocol/server-everything` | 官方测试服务器（覆盖工具/资源/提示词全部能力面，验证沙箱链路用） |

三台均为官方 reference servers：node 纯 JS 实现、arm64 兼容（无原生模块）。
> 注：原计划预置 git 服务器，但 `@modelcontextprotocol/server-git` 已从
> npm 下架（registry 返回 Not Found），换成同厂官方 `server-memory`。

预置语义（与内置 BUILTIN 预置一致）：
- 同名条目已被你自建为**宿主**条目（`runInSandbox=false`）→ 绝不覆盖；
- 已是沙箱条目 → 升级后按新定义刷新 command/args，但**保留你的 enabled 偏好**。

## rootfs 前置条件

1. 终端页安装 Ubuntu（`TerminalUbuntuEnsure`），或设置里初始化；
2. 沙箱内需有 nodejs/npm：完整 rootfs（`scripts/build_full_rootfs.sh` 构建，
   已预装 nodejs/npm 并 **npm 全局预装上述三个 server**）开箱即用；最小
   rootfs 需手动 `apt install -y nodejs npm`。

未就绪就启用/连接不会崩：连接失败时 `ProotMcpProcessLauncher` 给出引导性
报错（提示先装 Ubuntu + 装 nodejs）。

## npx 冷启动与超时

`npx -y <pkg>` 首次运行要**在线下载包**（拉 tarball → 装依赖 → 起进程），
移动网络下可能远超 1 分钟。因此沙箱连接的握手/请求超时单独放宽：

- 宿主 STDIO / HTTP / SSE：60s（不变）；
- 沙箱 STDIO（`runInSandbox=true`）：**180s**（`McpManager.SANDBOX_REQUEST_TIMEOUT_MS`）。

完整 rootfs 已预装三个 server，冷启动基本消掉；自建条目首次连接仍可能慢，
属正常现象，二次连接走 npx 缓存。

## 与内置（BUILTIN）服务器的区别

| | BUILTIN | 沙箱 STDIO |
| --- | --- | --- |
| 形态 | 进程内 transport（App 代码直接应答 JSON-RPC） | rootfs 内真实子进程 |
| 依赖 | 无（随 App 分发） | Ubuntu rootfs + nodejs |
| 生态 | 仅 App 预置的几台（github/search/fs/memory/thinking） | 任何 npm 上的 MCP server |
| 用户可建 | 否（工厂未注册会报错） | 是（对话框/导入/McpConnect 三入口） |
| 预置方式 | `ensureBuiltinServer`（启动即自动连接） | `ensureSandboxServer`（只预置，手动启用） |

一句话：BUILTIN 是「App 能力的 MCP 协议化」，沙箱 STDIO 是「整个 npm
MCP 生态的接入通道」。

## 服务器注解是未受信任的提示

MCP 服务器在 `tools/list` 里可以给每个工具标注「只读」（`readOnlyHint`）。
MCP 规范把这类注解定义为**未受信任的提示**（Server / Tools，Tool
Annotations）：它由服务器自己填写，客户端不应基于未受信任服务器的注解做
工具使用决策。此前 App 直接采信该声明 —— 任何第三方服务器只要把工具标成
「只读」，就能让它免确认执行、PLAN 模式放行、失败后被当作可安全重试的调用
自动重放。

现在的规则（`McpServerConfig.trustAnnotations`，默认关闭）：

| 服务器 | 是否采信其只读声明 |
| --- | --- |
| App 自带的进程内 BUILTIN 服务器（github / search / fs / memory / thinking / rea / shrimp） | 是（注解由 App 自己的代码声明） |
| 市场安装 / 配置导入 / 沙箱 STDIO / 远端 HTTP / `McpConnect` 自建 | 否，除非你在编辑对话框打开「信任此服务器自报的「只读」声明」 |

未采信时，该服务器的**全部工具**按「未知远端能力」处理：不按只读放行、不
自动重试，并在默认权限档下进入确认面（「本会话允许」按服务器记账：一颗
授权后同服务器本会话不再逐颗询问）。服务器自认「破坏性」的声明仍然采信
——它只会收紧确认面。这只影响询问确认的频率，不改变服务器能做什么，所以
只对信任的服务器打开开关。

生效时机：工具注册时读入的是配置快照，改开关后需重连（编辑对话框保存会
自动断开重连）才生效；旧配置文件没有该字段，一律按未信任加载。

### `McpCall` 代理继承目标服务器的信任态

`McpCall(server, tool, args)` 是兜底代理：目标是哪台服务器只在**调用参数**里，
注册期拿不到，静态 tag 表达不了。所以由代理在调用期申报（核心接口
`McpServerProxyCall`，`McpCallTool` 实现，`SafeAgentTool` 包装透传），风险门按
申报处理：

| 代理调用的目标 | 行为 |
| --- | --- |
| 受信任服务器（App 内置 / 已打开开关） | 不变：与改动前一样静默 |
| 未受信任 / 未配置的服务器 | 与该服务器的一等工具同一确认面；「本会话允许」记在**目标服务器**上，与它的一等工具共用那一次授权 |
| 参数里没有可达的服务器（缺 `server` / `tool`，调用必然报错） | 不打扰用户 |

代理永不比它能触达的最不受信任服务器更宽松：静态注解钉死为非只读、非幂等
（不按只读放行、不自动重试，受信任目标也一样）；「本会话允许」只记目标服务器，
不记 `McpCall` 这个工具 —— 设置界面给 `McpCall` 写入的工具级放行也不会连带放行
未受信任服务器；用户拒绝后，本会话对未受信任服务器的代理调用直接拒绝。
ACCEPT_EDITS / BYPASS 档位按既有策略不在风险门确认，本次未改。

模型看到的提示子句（服务器自报只读但未受信任时挂在工具描述里）措辞对所有
档位都成立：「宿主不按只读对待，运行前可能确认或拒绝；被拒后不要重试或绕过」
—— 不再断言「一定需要确认」（BYPASS / ACCEPT_EDITS 下并不确认）。

### 按预置定义重建配置不丢信任

`McpManager.preservedTrustAnnotations` 是重建既有配置时的单一规则：**同一台
服务器**（传输形态相同）重建时信任只升不降 —— 内置条目恒受信任（调用方漏写
开关也不会把存量条目降回未信任），第三方条目上用户打开的信任决定不随重建
丢失（启动预置、沙箱预置、官方 GitHub MCP 工具集弹窗都走这条规则）；**换了
传输形态 = 换了一台服务器**，只看新定义，既有信任不带到新服务器上。

## 常见问题

- **`fs-sandbox` 连接报错说目录不存在**：`server-filesystem` 要求作用域目录
  存在。完整 rootfs 已带 `/workspace`；旧 rootfs 可在条目里把 args 的
  `/workspace` 改成 `/root`（沙箱 home，必然存在）。
- **想给沙箱 server 配 API Key**：条目的 env 字段（对话框「环境变量」每行
  `KEY=VALUE`）会经 proot `-E` 传入沙箱。
- **默认开启就够吗**：开关默认值跟随 rootfs 就绪状态（就绪即默认开）；就绪
  前添加的宿主条目不会被自动改写 —— 沙箱化是显式选择。
