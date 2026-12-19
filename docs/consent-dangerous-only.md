# 工具确认策略：只有危险操作才询问（2026-12）

> 用户规格：「每次调用工具不要都问用户是否同意，只有危险命令才能问。」
> 本文是工具调用确认面的单一事实源说明；门禁实现见
> `app/.../tools/RiskAwareToolGate.kt`、`app/.../permission/PermissionModeGate.kt`、
> `core/agent-engine/.../CommandPermissionGate.kt`、`DeviceIntentGate.kt`。

## 决策树（默认档 DEFAULT）

```
模型发出 tool_call
├─ 自带确认流程的工具（ShellExecute / DeviceOps）
│    └─ 通用确认面直通 → 各自专用门：
│         ShellExecute → CommandPermissionGate（危险命令才问）
│         DeviceOps    → DeviceIntentGate（READ/LOW/MEDIUM 放行；HIGH 问；CRITICAL/不可逆必问 + confirm_token）
├─ 用户规则命中（ALLOW / ASK / DENY，按序首匹配）→ 规则说了算
├─ sensitiveAction（付费 / 逐次明示同意类）→ 询问
├─ HIGH 风险（删除 / 卸载 / 强制停止 / 任意脚本等不可逆或高破坏面）→ 询问（可选「本次会话不再问」）
├─ 未受信任 MCP 服务器的工具（含经 McpCall 代理触达的调用）→ 询问（「本会话允许」按服务器记账）
└─ 其余（只读、写文件、编辑、普通命令、受信任 MCP 的只读工具、技能…）→ 直接执行，不打扰
```

自由文本命令（`ShellExecute` / `TerminalExec`）另有一道**危险命令门**
（`CommandPermissionGate.highRiskPatterns`）：`rm` / `mkfs` / `dd` /
`reboot` / `pm uninstall|clear|disable` / `settings put|delete` / `am force-stop` /
重定向到 `/dev` `/etc` `/system` `/proc` / `chmod 777` / `git reset --hard` /
`push --force` / `git config` 等——命中才询问（整条命令「本次允许 / 本次会话允许 / 拒绝」）。

## 仍然询问的动作（穷举口径）

| 类别 | 判定依据 | 例 |
| --- | --- | --- |
| 高破坏 / 不可逆 | `ToolRisk.HIGH` | `AppUninstall` `AppForceStop` `DeleteFile` `AppInstall*` `CopyMoveFile` `SmsSend` `BrowserExecuteJs` `VaultDelete` |
| 敏感动作 | `annotations.sensitiveAction` | 付费、凭据读取等显式声明类 |
| 危险 shell 命令 | `CommandPermissionGate.isHighRisk` | 见上表 |
| 设备不可逆意图 | `DeviceIntentGate`（CRITICAL / 不可逆） | `package.uninstall` `file.delete(purge)` |
| 用户规则 | `permissionRules` 的 ASK | 用户点名要问的工具 |
| 未受信任 MCP 工具 | tag `mcp-annotations-untrusted`（`McpAnnotationTrust`）；`McpCall` 代理按调用参数申报目标（`McpServerProxyCall`） | 第三方 MCP 服务器的全部工具，以及经 `McpCall` 触达未受信任服务器的调用；规则见 `docs/mcp-sandbox.md`「服务器注解是未受信任的提示」 |

## 不再询问的动作

写文件、编辑、创建分支 / 提交、普通命令、下载、剪贴板、UI 操作、输入文字、
受信任 MCP 服务器的只读工具与技能调用、闹钟 / 通知 / 文件选择 / 拍照等 MEDIUM
副作用工具——它们可重放、可撤销，或另有细粒度门。「本次会话不再问」仍适用于
HIGH 类工具。

模型侧同步收紧：INTERACTIVE / SEMI 自主档的提示词明确「不要为『能不能用工具』
发问（no "shall I proceed?"）——直接决策执行，危险动作由宿主把关」。

## 历史（避免反复横跳）

| 时间 | 变更 | 结果 |
| --- | --- | --- |
| 2026-10 | 用户反馈「每个工具都要确认太烦」→ `PermissionDecider` DEFAULT 放行基础工具 | 风险门仍对 MEDIUM 副作用逐次弹窗 |
| main #390 | 风险门只拦 `sensitiveAction`，默认档翻成 BYPASS | 新装机即全自动 + 存量静默提权 |
| S-03 | 默认档回到 DEFAULT；风险门恢复 HIGH + MEDIUM 副作用确认 | 每个写操作 / 命令都要确认（本次反馈的来源） |
| 2026-12（本篇） | 默认档仍是 DEFAULT；风险门收敛为 **HIGH + 敏感动作**；`ShellExecute` / `DeviceOps` 归入自带门控，不再双重确认 | 只有危险操作才询问；危险命令门与高危确认面原样保留 |
| 2026-12（注解信任） | 未受信任 MCP 服务器的工具回到确认面（沿用服务器级会话放行）；受信任服务器（App 内置 / 用户显式打开开关）的只读工具照常静默 | 第三方服务器无法再用自报「只读」换免确认执行；其余收敛口径不变 |
| 2026-12（代理继承） | `McpCall` 代理在调用期继承目标服务器的信任态：触达未受信任 / 未配置服务器时进同一确认面（放行记在目标服务器上），触达受信任服务器时不变；代理不消费工具级会话放行 | 上一行的确认面不能再经 `McpCall` 绕过 |

与 S-03 的边界：不变更默认档位、不关闭危险命令门、不绕过 HIGH 与敏感动作确认。
