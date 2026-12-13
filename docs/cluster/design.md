# Agent 集群 · 设计（Design）

> 分层与关键决策。口径以代码为准；本文件解释「为什么」。

## 1. 边界：想与做分离

- `core:cluster-cognition`（八相循环）只「想」：策略选择、派发决定、证据门、恢复路由、停止条件。
- 「做」（跑 LLM 回合、执行工具、落证据、问用户）全部在 `CognitionPhaseHost` 端口后面 —— 生产实现是 `core:cluster-engine` 的 `ClusterRuntime`。
- `ClusterRuntime` 再把「跑一个 LLM 回合」抽成 `ClusterSlotAgent` 端口：app 层用每回合一个独立 `ApexAgentEngine` 实现；纯 JVM 单测用脚本化假代理。集群模块因此不依赖 agent-engine。

## 2. 工具：契约与作用分离

- 62 个工具类（`core:cluster-tools`）只有契约（id / 描述 / 可执行 schema / 风险 / 元数据），`executeStructured` 只转发 `host.invoke(call)`。
- 真实作用在 `ClusterRuntime` 的六家族处理器（Graph / Context+Comms / Verify / Workspace / Observe），落在会话原语上（黑板 / 钱包 / 租约 / 审计 / 检查点）。
- 槽位上下文经 `SlotHostAdapter` 绑定：工具类无状态，调用槽位与角色随适配器走，host 才知道「谁在调」。

## 3. 授权：每槽一张私有工具面

- `ClusterToolCatalog.forSlot(roleId, grantProvider, phase, …)`：可见 = 相位 ∧ 角色 ∧ 授权名单；未授权**整行不注册**。
- 上限 8：按「授权显式列出 > 角色卡 > 导航入口 > 其余」截断；被截的记 `droppedToolIds`（工具面收窄，如实暴露）。
- worker 回合的核心八件（读黑板 / 交付 / 证据 / 评审 / 附证据 / 问用户 / 发事实 / 本地闸门）钉进授权名单 —— 角色卡差异不影响交付链。
- 授权用「提供者」：闸每次检查都取最新授权，续租即时生效； CognitiveEngine 给的 120 s 租约由运行时按回合窗口续。

## 4. fail-closed 清单

- 确认闸默认拒绝（confirm 恒 false）；审计写失败即阻断该次调用且 run 不再静默恢复（BLOCKED_AUDIT）。
- 事件游标坏 / 越界 / 指向已淘汰历史：拒读，不降级为从头补。
- 黑板容量满：拒新键，已有键仍可更新，不淘汰旧条目。
- 宿主端口（本地闸门 / 远端 / 浏览器）未接线：对应工具直接拒绝，不静默降级。

## 5. 上下文 fork（不带完整父历史）

- worker 每回合冷启动：objective + 确认事实行 + 产物引用；槽位的持久现场在黑板与产物里，不在引擎会话里。
- 排除证明（不含父历史 / peer 原始思考 / 密钥 / 未授权记忆）随 fork 落，进证据门校验。

## 6. 事件流即重放契约

- `ClusterStreamJournal`：seq 单调（重放锚点）、订阅先回放快照再接实时（不丢不重）。
- 三层可见性直通 UI：STREAM（主流结论）/ TICKER（小字过程）/ DETAIL（详情面板）；`ClusterReplay` 三级脱敏管导出。

## 7. 状态机

- `ClusterRunMachine`：合法迁移表 + 取消路径（在途态先进 DRAINING）；问询与暂停是旁路 —— 答完 / 恢复回到原在途态（RUNNING / VERIFYING），不降级成从头跑。

## 8. 数字口径

- `tool_id_count` 313（「Agent 集群」域 62 个，`^Cluster` 前缀归域），`cluster_core_tool_count` 0；全部由 `scripts/mcode_baseline.py` 从源码推导，README / canon / 徽章对齐。
