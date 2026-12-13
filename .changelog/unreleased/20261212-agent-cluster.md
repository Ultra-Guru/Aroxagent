<!-- pr: feat/agent-cluster -->

- 「Agent 集群」：与 Coding 模式隔离的独立工作面（左侧抽屉「工作台」分区、Coding 正下方），独立导航目的地、独立状态与存储，不共享 ViewModel / 会话 / 流
- 八相认知循环（`core:cluster-cognition`）：INTAKE → DECOMPOSE → CONTRACT → DELEGATE → EXECUTE ↔ VERIFY → ARBITRATE → SYNTHESIZE；拆解成环自动断链改串行、预算 80% 收尾、连续失败路由恢复
- 62 个集群工具（`core:cluster-tools`）：任务图 / 黑板上下文 / 通信协商 / 认知策略 / 验证链 / 工作区 / 可观测七族，全部经 `ClusterToolHost` 端口作用；每槽私有注册表（未授权工具整行不注册、单槽上限 8），授权闸 fail-closed（过期 / 越权 / 越角色 / 超风险上限一律拒绝，审计写失败即阻断），0 个进 CORE 常驻集
- 运行时原语（`core:cluster-engine`）：黑板 CAS（receiptId 幂等）、槽位钱包（CAS 原子扣减、预留-结算两段式）、工作区租约（同路径互斥、续租 / 撤销）、事件日志（seq 全局单调、游标 fail-closed、重放脱敏三级）、审计信封（写失败 BLOCKED_AUDIT）、检查点（tmp+rename 原子写）、运行状态机（问询 / 暂停旁路回原在途态）
- 运行时缝合（`ClusterRuntime`）：实现 `CognitionPhaseHost`（plan = lead 回合，execute = worker 并发回合）与 `ClusterToolHost`（六家族处理器落到黑板 / 钱包 / 租约 / 审计 / 检查点）；每槽独立 `ApexAgentEngine` 回合（上下文 fork 冷启动，不带完整父历史）
- 集群页面：主流只出结论、槽位最小卡 + 底部小字 ticker、详情面板（默认折叠）、置顶标签（≤6）、目标 / 验收启动表单、问答复答与确认弹窗；testTag `cluster_slot_<slotId>` / `cluster_pin_<slotId>`
- 集群设置分区（设置 → agent.cluster）：槽位上限 / 默认后端 / 置顶上限 / ticker 速度 / 回放级别，SharedPreferences 持久化（无思考档位类键）
- 隔离门禁 `scripts/check_cluster_boundaries.sh`：集群模块不得 import 思考档位与 slash-logic 包、不得出现 /logic 字面量
