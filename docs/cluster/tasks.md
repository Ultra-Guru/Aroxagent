# Agent 集群 · 任务清单（Tasks）

> 增量落地记录（全部经 GitHub Actions 编译反馈，本地不编译）。✓ = 已并入本 PR。

## 增量 1：数据模型 `core:cluster-model` ✓

- ✓ 62 个工具 id 常量（七族分组 + 导航入口 6 + UI 内部 3）与 `isClusterTool`
- ✓ 角色卡 10 张（职责 / 允许工具 / 禁写路径 / 验收口径 / 并发上限）
- ✓ 授权（allow/deny 名单 / 风险上限 / 一次性 nonce）、信封、黑板条目、事件流、ticker 尾句、用量
- ✓ 枚举（八相 / 拓扑 / 证据类型 / 失败类别 / 可见性 / 风险三档）

## 增量 2：认知循环 `core:cluster-cognition` ✓

- ✓ 八相循环（拆解成环断链 / 策略选择 / 证据门 / 恢复路由 / 停止条件 / 预算档）
- ✓ `CognitionPhaseHost` 端口与轨迹落点

## 增量 2c：运行时原语 `core:cluster-engine` ✓

- ✓ 黑板（receiptId 幂等 / CAS / 容量拒新键）、槽位钱包（CAS 原子扣减 / 预留-结算）
- ✓ 工作区租约（同路径互斥 / 续租 / 撤销）、事件日志（seq 单调 / 游标 fail-closed / JSONL 往返 / 回放脱敏）
- ✓ 审计信封（写失败 BLOCKED_AUDIT）、检查点（tmp+rename）、运行状态机（问询 / 暂停旁路）、调度（disjoint audit / 并发钳制）、运行作用域（N-09 未派发记账）、斜杠命令
- ✓ 首轮 CI 编译修复：`ClusterStreamEvent` 包名、协程内部 API（`parent.job` → `coroutineContext[Job]`）、测试源码四错

## 增量 3：工具族 `core:cluster-tools` ✓

- ✓ 62 个工具类（字面量 id 首参、英文模型面描述、可执行 schema）
- ✓ 授权表（族 / 风险 / 面向 / 相位 / 角色）、槽位私有装配（上限 8 / 截断收窄）、授权闸（fail-closed / 审计阻断）
- ✓ 数字口径：251 → 313（Agent 集群域 62 / CORE 常驻 0），README / canon / CI 登记

## 增量 4：运行时缝合 + app 侧 ✓

- ✓ `ClusterRuntime`（CognitionPhaseHost + ClusterToolHost + 六家族处理器 + UI 快照 / 用户命令直通口）
- ✓ `ClusterSlotAgent` 端口 + app 实现（每回合独立 ApexAgentEngine，fork 冷启动，增量文本只进 ticker）
- ✓ `ClusterViewModel`（事件分流 STREAM/TICKER/DETAIL、问答复答、确认弹窗、终止 / 置顶 / ticker 模式）
- ✓ DI（ClusterModule）+ app 依赖 cluster-engine

## 增量 5：页面 ✓

- ✓ 主流只出结论 / 槽位最小卡 / 底部小字 ticker / 详情折叠 / 置顶标签（≤6）/ 启动表单（目标 + 验收）
- ✓ testTag `cluster_slot_<slotId>` / `cluster_pin_<slotId>`；抽屉入口（Coding 正下方，增量 1 已落）

## 增量 6：设置 ✓

- ✓ `ClusterSettingsStore`（槽位上限 / 默认后端 / 置顶上限 / ticker 速度 / 回放级别；无档位键）
- ✓ 设置页分区 `agent.cluster`（注册表 + 路由 + 中英文案）

## 增量 7：文档 / 门禁 / 收尾 ✓

- ✓ `docs/agent-cluster.md` + `docs/cluster/{requirements,design,tasks}.md` + changelog 片段
- ✓ 隔离门禁 `scripts/check_cluster_boundaries.sh`（CI 登记）
- ✓ PR 验证表（真机项如实标注未验证）

## 后续（不在本 PR）

- 本地闸门 / SSH / 浏览器租约的宿主接线（端口已留，fail-closed 拒绝中）
- 对等问答跨回合等待队列；Negotiate / Vote 的真投票计数
- 检查点跨进程恢复（当前 in-memory + 文件存储已备）
