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
| E4 | 不往终端会话里写 heredoc | 仅提示词；工具层只有「不阻断执行」的事后警告（实录 #7 挂死后 JOB 范围信号救不回来） | **代码强制** | `platform:terminal` 的 `AgentGuidance.heredocRejection`：`TerminalRun` / `TerminalWrite` 在写入任何字节之前拒绝；here-string（`<<<`）、普通命令、补送终结符的自救写入放行 | `AgentGuidanceTest` 3 例 |
| E5 | 提问没拿到答案不等于默许 | `skipped`（超时也被折叠进来）回一句成功文案「Choose the safest reasonable default or stop」，`timedOut` 被忽略 | **代码强制** | `app` 的 `AskUserChoiceOutcome`：超时 / 跳过 / 空答各自成句并以 `Error: ` 开头（引擎判为失败），明确要求不得替用户选择；与 AskUser 的三态收场（#509）对齐 | `AskUserChoiceOutcomeTest` 7 例 |
| S1 | 技能文件要合规范 | 解析器只检查「名字是否只含字母数字」 | **代码强制** | `core:tool-registry` 的 `SkillMdParser`：`name` 1–64 个字符、小写字母数字、连字符只在中间且不连续、须与目录名一致；`description` ≤1024；随包释放时不合规范即跳过并记日志 | `SkillMdParserTest` 新增 5 例 |
| E6 | 交互式程序要走会话，不走一次性执行 | 仅提示词（「Interactive programs REQUIRE a session」）与工具描述；`python3` 照样启动，空等到超时才被杀 | **代码强制** | `platform:terminal` 的 `AgentGuidance.interactiveLaunchRejection`：`TerminalExec` 与宿主 `ShellExecute` 启动前判定裸解释器 / 交互式 shell / 全屏程序 / `tail -f` / 终端登录，直接回带改法的拒绝；带脚本或 `-c` 的写法放行 | `AgentGuidanceInteractiveTest` 11 例、`TerminalExecToolTest` 新增 2 例、`InteractiveLaunchWiringTest` 2 例 |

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

### E4 细则

- **判定**：与既有警告共用同一个起始符探测（`<<` / `<<-`，排除 `<<<` here-string）——被警告过的输入必然被拒绝，
  不会出现「警告了却照常执行」。
- **落点**：`TerminalRunTool` / `TerminalWriteTool` 在调用运行时之前抛出拒绝文案，经 `SafeAgentTool` 渲染为
  `Error: execution failed: …`，模型照指引改走「先落文件再执行」。
- **保留**：`heredocAdvisory` 文案仍用于挂死后的自救提示。

### E5 细则

- **三态**：超时（`timedOut`）、跳过（`skipped`）、空答（无选择且无自定义文本）分别成句；真实选择、多选、
  自定义回答原样回填（自定义优先于选项 id，并做 trim）。
- **失败语义**：以 `Error: ` 开头 → 引擎判为调用失败，进入既有的失败统计，不会被当作「用户同意了某个默认项」。

### E6 细则

- **判定的依据**：只有可确定的事实——程序名，以及它是否带脚本或代码实参。`python3` / `node` / `psql`
  这类不带实参（或只带开关）的解释器、裸 `bash`、`vim` / `less` / `man` / `watch`、`tail -f`、
  `gh auth login` / `npm login` / `docker login`、不带远程命令的 `ssh`，一律拒绝。
- **放行**：`python3 script.py`、`python3 -c '…'`、`python3 - <<EOF`、`node -e '…'`、`--version` 这类信息开关、
  `tail -n 20`、`top -bn1`、`ssh host 'cmd'`、`gh auth login --with-token`；引号里的分隔符不拆段，
  环境赋值 / `sudo` / 控制流关键字之后才是程序名。
- **取舍**：宁可漏判（退回原来的超时路径），也不误拦正常命令。
- **落点**：`TerminalExec` 在审批门之前判定——不会执行的命令不该先向用户弹确认；返回结构化结果，
  `error` 为 `interactive_program_rejected`（区别于 `permission_denied`：这是换写法，不是找用户放行）。
  宿主 `ShellExecute` 的执行通道包在同一判定外层，以 `Error: ` 开头返回。

## 三、尚未改造（按风险排序）

盘点共识别约 60 条只靠文字约束的行为规则，其中约 10 条在本轮之前已有代码强制。本轮已强制
E1–E6 与 S1（见第二节）。仍只靠文字约束的优先项：

1. 工具输出里的不可信内容被当作指令（目前只有一句固定提示，没有结构化标记）；
2. 工具链命令先确认 Ubuntu 环境（提示词要求先调 `TerminalUbuntuEnsure`）；
3. 记忆整理「每个任务调一次」（`MemoryConsolidateExperience`）——直接拒绝第二次会丢掉后面新学到的
   东西，要先设计合并语义，不能照搬 E2 的做法；
4. 评审类提示「只评审真实存在的事实」「不顺手改代码」（工作流挂载时的只读面）。

提示词与代码行为不一致的表述已单独立项更正（终端策略占位符、ToolOpen 可调用时机、完全自主模式下宿主
确认框的说明）。Fusion 目录被每次发送抹掉的问题已修复（Coding 层重写 `additionalSystemContext` 时保留
成对标记段 `<!-- NAME -->…<!-- /NAME -->`）。

### 相关的安全加固（不是提示词问题，同源于「不要相信自报信息」）

- **MCP 服务器注解不可信**：MCP 规范明确要求客户端不得依据不可信服务器自报的 `ToolAnnotations` 做工具
  使用决策。此前服务器声明 `readOnlyHint: true` 即可免确认执行。现改为按服务器由用户显式授予信任
  （#1022；默认不信任，仅应用内置的进程内服务器默认可信）。经 `McpCall` 代理入口的同类约束
  已补齐：`McpCall` 的目标服务器只在调用参数里，由工具在调用期申报（`McpServerProxyCall`），
  `RiskAwareToolGate` 按目标服务器走同一确认面与服务器级会话放行；代理本身恒为非只读 / 非幂等，
  且不消费工具级会话放行（覆盖测试 `RiskAwareToolGateUntrustedMcpTest` 代理 7 例、
  `McpAnnotationTrustTest` 代理 3 例；规则见 `docs/mcp-sandbox.md`）。BYPASS / ACCEPT_EDITS 档位
  按既有策略不进确认面，未在此次改动范围内。
- 竞品与规范调研见 `docs/competitor-and-standards-2026-12.md`。

## 四、来源

- Anthropic《Writing effective tools for agents》：机械性细节与安全护栏应放在工具实现里，
  让工具「替模型把事做对」，而不是在提示词里叮嘱。
- Claude Code 等编码智能体的 `Edit` 契约：会话内未 `Read` 过的文件不允许 `Edit`。
