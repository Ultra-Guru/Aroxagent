# 行为约束：从提示词到代码强制（2026-12）

> 用户反馈：「我的软件中很多都是提示词注入，这点不能用提示词注入，必须改进升级。」
> 这里的「提示词注入」指把大段行为说明写进系统提示词、靠模型自觉遵守的做法。
> 本文是改造台账：哪些规则已经由代码强制、落在哪、还剩哪些。每合入一批更新一次。

## 一、原则

| 原则 | 含义 |
| --- | --- |
| 能判定的事交给代码 | 「编辑前先读」「同一条命令失败后不再重试」这类可判定规则，由工具层或引擎循环强制，不靠文字提醒 |
| 拒绝必须可行动 | 被拦下时返回结构化错误（`ToolErrorCode` + 出错字段 + 修正建议），模型照建议重试即可成功 |
| 文字只留事实与偏好 | 工具清单、环境状态、用户画像、输出风格这类无法判定的内容继续用提示词 |
| 说了就要兑现 | 提示词里声称「运行时强制」的规则，必须有对应代码；没有的要么补代码，要么删掉这句话 |

拒绝信息的形态统一走 `ToolResult.invalid(field, message, suggestion)`：
渲染后是 `Error: invalid argument: … (argument '<字段>'). <建议>`，引擎现有的
失败分类会把它归为「修正参数后可重试」。

## 二、台账

| # | 规则（原提示词说法） | 原先 | 现在 | 落点 | 覆盖测试 |
| --- | --- | --- | --- | --- | --- |
| E1 | 编辑前先读过目标文件 | 仅提示词；`CodeEdit` 描述还写着「运行时强制」，实际没有任何代码 | **代码强制** | `core:code-tools` 的 `FileReadLedger`：`CodeRead` 成功即登记；`CodeEdit` 改写、`CodeWrite` 覆盖前查账，没读过或读后被改过一律拒绝 | `FileReadLedgerTest`（6 例）、`CodeToolsTest` 先读后改 4 例 |
| E2 | 不要原样重试失败的调用 | 仅提示词 + 事后注入一段换路提示；被点名的调用照样每次都执行 | **代码强制** | `core:agent-engine` 的 `FailingCallGate`：自上次任何成功以来，同一条调用（工具 + 实参相同）失败两次后不再执行，直接回结构化失败；只读 / 幂等工具不经此门；成功即清窗 | `FailingCallGateTest`（7 例）、`EngineFailingCallGateTest`（4 例） |
| E3 | 改完要验证再宣布完成 | 仅提示词（「Do not claim success you have not verified」） | **代码强制**（每任务至多催促一次） | `core:agent-engine` 的 `EditVerifyTracker`：`CodeEdit` / `CodeWrite` 成功后，若没有任何其它工具调用成功就试图以纯文本收尾 → 追加一条 System 催促再跑一轮；最后一轮不催；Agent 模式的 `Write` 不在跟踪范围 | `EditVerifyTrackerTest`（8 例）、`EngineVerifyBeforeSuccessTest`（5 例） |

### E1 细则

- **登记**：`CodeRead` 成功读取、`CodeWrite` / `CodeEdit` 成功写入后，记下文件此刻的
  「修改时间 + 长度」。刚被工具写出的文件视为已知内容，可以立刻再改。
- **查账**：登记后只要文件被其它途径改动（shell、Git、编辑器），登记即失效，
  下一次 `CodeEdit` / `CodeWrite` 覆盖会被拒绝，要求重新 `CodeRead`。
- **不适用**：新建文件（`CodeEdit` 空 `old_string`、`CodeWrite` 新文件）不需要先读；
  超过 `CodeRead` 可读上限（5MB）的文件读不进来，`CodeWrite` 对它只保留 `overwrite` 标志这道门。
- **范围**：进程级 LRU，上限 512 个文件，不需要会话生命周期管理。
- **时间戳粒度**：部分文件系统修改时间只有秒级粒度，戳里同时带长度作为补充；
  它是防盲改的工程护栏，不是访问控制。

### E2 细则

- **判定口径**：自上一次任何工具调用成功以来，同一条调用（工具 id + 实参完全相同，首尾空白不计）失败
  达到 2 次 → 再来时不执行，直接回 `Error: repeated failure: …`，并写明该怎么改。
- **任何一次成功都会清空连败窗口**：环境可能已经变了，允许重试。
- **不经此门**：只读 / 幂等工具（`ToolAnnotations.retrySafe`）——轮询、等待类的重复调用是合法的；
  元数据解析不到时保持旧行为。阈值在 `EngineResiliencePolicy.maxIdenticalFailingCalls`（`DISABLED` 预设不拦）。
- **被拦下的调用仍有配对的 ToolResult 与 ToolCallComplete 事件**，历史配对不变量不受影响。

### E3 细则

- **跟踪的最小事实**：本任务里最近一次成功的调用是不是「改工作区文件」，之后是否又有任何其它工具调用成功
  （回读、诊断、跑测试 / 构建、任何命令都算）。这是保守口径：只在「改完就直接宣布完成」时才催促。
- **催促形态**与「承诺未执行催促」相同：本轮回答照常收口（Assistant 落盘 + ResponseComplete，UI 不拼泡），
  再追加一条 System 催促进入下一轮；催促后仍然收尾 = 合法收尾。
- **只在 BUILD 模式生效**；最后一轮不催（否则收不了尾）。

## 三、尚未改造（按风险排序）

盘点共识别约 60 条只靠文字约束的行为规则，其中约 10 条已有代码强制。除 E1–E3 外，
优先改造项（进行中，逐项合入后在第二节登记）：

1. 宿主 shell 里的多行 heredoc、交互式程序、工具链命令（应改走 `TerminalExec`）；
2. 工具输出里的不可信内容被当作指令（结构化标记）；
3. `AskUserChoice` 超时被读成「可以继续」（与 `AskUser` 已修的 #509 对齐）；
4. 提示词与代码行为不一致的表述（已单独立项更正：终端策略占位符、ToolOpen 可调用时机、
   完全自主模式下宿主确认框的说明）；
5. Fusion 注入被 `refreshContext` 覆盖而丢失。

## 四、来源

- Anthropic《Writing effective tools for agents》：机械性细节与安全护栏应放在工具实现里，
  让工具「替模型把事做对」，而不是在提示词里叮嘱。
- Claude Code 等编码智能体的 `Edit` 契约：会话内未 `Read` 过的文件不允许 `Edit`。
