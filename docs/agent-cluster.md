# Agent 集群（Agent Cluster）

> 状态：v1（本 PR）。文内「方案」指元宝方案 §1–§13（拆解见 `docs/cluster/`）。

## 一句话

把一个目标交给一个**临时的多 agent 团队**：lead 拆解与派发，worker 各自带着私有工具面干活，产物与证据进黑板，验证链把关，最后只把**结论**交给用户 —— 与 Coding 模式完全隔离的独立工作面。

## 页面与隔离边界

- 入口：左侧抽屉「工作台」分区，紧跟 Coding 正下方（`DrawerDestination.Cluster`，route `cluster`）。
- 隔离（硬边界，`scripts/check_cluster_boundaries.sh` 在 CI 里盯）：
  - 集群页面自带状态与存储，不注入 `@Named("code")` 引擎，不与 Coding 共享 ViewModel / 会话 / 流；
  - 集群工具**永不进** Coding 的全局注册表（62 个 id 均不在 `ToolTierPolicy.CORE_TOOL_IDS`，单测锁死）；每槽一次 `ClusterToolCatalog.forSlot` 装配私有注册表，未授权工具**整行不注册**（模型看不到，而不是看到后报无权限）；
  - 集群代码不 import 思考档位体系（`thinking` 包）与 `/logic` 斜杠命令体系。

## 模块分层

| 模块 | 职责 | 关键类 |
| --- | --- | --- |
| `core:cluster-model` | 数据模型：62 个工具 id / 角色卡 / 授权 / 信封 / 黑板条目 / 枚举 | `ClusterToolIds`、`AgentCard`、`ClusterToolGrant` |
| `core:cluster-cognition` | 八相认知循环（只「想」）：策略选择、派发决定、证据门、恢复路由、停止条件 | `ClusterCognitionEngine`、`CognitionPhaseHost`、`EvidenceGate` |
| `core:cluster-tools` | 62 个工具类 + 授权表 + 槽位私有装配 + 授权闸（只契约与转发） | `ClusterToolCatalog`、`ClusterGrantGate`、`ClusterToolSpecs` |
| `core:cluster-engine` | 运行时原语（黑板 CAS / 槽位钱包 / 租约 / 事件日志 / 审计 / 检查点 / 状态机）+ `ClusterRuntime` 缝合层 + 槽位代理端口 | `ClusterRuntime`、`ClusterStreamJournal`、`WorkspaceLeaseRegistry` |
| app | 页面 / ViewModel / 每槽独立 `ApexAgentEngine` 回合 / 设置分区 | `ClusterViewModel`、`ApexClusterSlotAgent`、`ClusterScreen` |

## 运行时如何转

1. **启动**：用户给目标 + 验收条件（每条映射到一种证据类型；缺验收条件的任务会被拒并追问）→ `ClusterRuntime.run(task, trace)`。
2. **八相**：INTAKE（目标可验证化）→ DECOMPOSE（lead 用 `ClusterDecompose` 拆子任务，每条带文件所有权）→ CONTRACT（`ClusterPublishContract` 落契约，disjoint audit 查文件归属重叠，重叠即改串行）→ DELEGATE → EXECUTE ↔ VERIFY ↔ ARBITRATE → SYNTHESIZE。
3. **每槽回合**：`ClusterSlotAgent`（app 实现 = 每回合一个独立 `ApexAgentEngine`）拿到的只有：objective + 确认事实行（fork）+ 私有工具面；不带完整父历史。worker 的核心八件工具（交付 / 证据 / 评审 / 问答）钉进授权，角色卡差异不影响交付链。
4. **证据门**：子任务必须交出「执行回执级」证据（如测试退出码）+ 复核 profile（不得是生产者本人）+ 排除证明，缺一类即不放行；红灯回执直接 FAIL。
5. **事件流**：一切进 `ClusterStreamJournal`（seq 全局单调，断线重放锚点）——主流只出结论（STREAM），ticker 是小字过程（TICKER），详情面板默认折叠（DETAIL）。
6. **fail-closed**：授权过期 / 越权 / 超风险上限一律拒绝；审计写失败即阻断该次调用（BLOCKED_AUDIT）且该 run 不再静默恢复。

## 工具面（62 个，七族）

| 族 | 个数 | 代表工具 |
| --- | --- | --- |
| 任务与图 | 12 | `ClusterCreateTask`、`ClusterDecompose`、`ClusterDispatch`、`ClusterTakeover` |
| 上下文与黑板 | 10 | `ClusterReadBlackboard`、`ClusterCompareAndSwapFact`、`ClusterSubmitArtifact` |
| 通信与协商 | 8 | `ClusterSendMessage`、`ClusterAskUser`、`ClusterArbitrate` |
| 认知策略 | 7 | `ClusterSetPhase`、`ClusterSelectStrategy`、`ClusterEscalate` |
| 验证链 | 7 | `ClusterDisjointAudit`、`ClusterRunLocalGate`、`ClusterVerifyArtifact` |
| 工作区与远端 | 8 | `ClusterAcquireWorktree`、`ClusterRunRemoteCommand`、`ClusterBrowserLease` |
| 可观测与记忆 | 10 | `ClusterQueryAudit`、`ClusterExportTrace`、`ClusterQuarantine` |

风险三档（READ_ONLY / CONFIRM_REQUIRED / BLOCKED）映射到闸：只读放行，需确认默认拒绝（等用户批准），隔离仅验证 / 安全角色可用。单槽上限 8 个集群工具（schema 合计约 8KB），超出按「授权显式列出 > 角色卡 > 导航入口 > 其余」截断并记 `droppedToolIds`（工具面收窄）。

## v1 的诚实边界（后续工作）

- **本地闸门 / 远端 / 浏览器租约是宿主端口**：`ClusterRuntimeOptions.localGate / remote / browser` 未接线时对应工具直接拒绝（不静默降级）；真机接入后 `ClusterRunLocalGate` 才会真的跑命令。
- **对等问答（`ClusterAskPeer`）** v1 只登记问题并即时查现有答复，没有跨回合等待队列。
- **`Negotiate` / `Vote`** v1 记录议题与参与方（裁定由 lead / arbiter 用 `ClusterArbitrate` 显式做）。
- 真机联调项（RT-1..RT-6）见 PR 描述的验证表，未验证的如实标注。

## 测试

纯 JVM 单测：`cluster-model`（事件流 / ticker / 枚举）、`cluster-cognition`（八相 / 证据门 / 恢复路由 / 策略）、`cluster-tools`（62 工具契约 / 槽位装配 / 授权闸 fail-closed）、`cluster-engine`（黑板 / 钱包 / 租约 / 日志 / 状态机 / 调度 / `ClusterRuntime` 全闭环脚本化代理 + 确认闸反向）。全部经 GitHub Actions（本地不编译）。
