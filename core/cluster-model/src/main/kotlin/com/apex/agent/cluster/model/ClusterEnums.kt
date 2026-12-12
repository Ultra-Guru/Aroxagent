package com.apex.agent.cluster.model

import kotlinx.serialization.Serializable

/**
 * 设备档位：决定热槽上限、全集群工具并发与可用拓扑。
 *
 * 持久化字段名统一用 deviceClass —— 集群 schema 不建任何档位/模式键（INV-01：
 * 旧持久化 thinking level 值在集群库不建列，从源头杜绝复活）。
 * 热槽数取自方案档位表：T0 低端 2 热；T1（8–12 GB）4 热；
 * T2（≥12 GB）6 热；T3（≥16 GB + 旗舰 SoC）8 热。
 */
@Serializable
enum class DeviceTier {
    T0,
    T1,
    T2,
    T3;

    /** 该档位的常驻热槽上限 */
    val hotSlots: Int
        get() = when (this) {
            T0 -> 2
            T1 -> 4
            T2 -> 6
            T3 -> 8
        }

    /** 稀疏激活下并行扇出才有收益的最低档位（其余档位并行只会放大成本） */
    val supportsFanOut: Boolean
        get() = this >= T2
}

/** 单 slot 工具并发（方案硬指标：单 slot 工具并发 2） */
const val PER_SLOT_TOOL_CONCURRENCY: Int = 2

/** 全集群工具并发上限：min(6, availableProcessors)，至少为 1 */
fun clusterToolConcurrency(availableProcessors: Int): Int =
    minOf(6, availableProcessors.coerceAtLeast(1))

/** 默认任务预算 1,000,000 token */
const val DEFAULT_TASK_TOKEN_BUDGET: Long = 1_000_000L

/** 单次综合上限 200,000 token */
const val MAX_SYNTHESIS_TOKENS: Long = 200_000L

/** 集群存储 schema 版本（只增列不删列；v2 增 agent_slot.cognition_policy_id、pinned_tab、stream_event.visibility） */
const val CLUSTER_SCHEMA_VERSION: Int = 2

/** 集群拓扑（方案 §6.1） */
@Serializable
enum class ClusterTopology { STAR, PIPELINE, PARALLEL_FAN_OUT, DEBATE, HIERARCHICAL }

/**
 * slot 运行后端。NATIVE = 本应用内置引擎链（ApexAgentEngine，默认）；
 * ADK = 条件后端（默认关闭，RuntimeBackend=ADK 时才启用）。
 */
@Serializable
enum class RuntimeBackend { NATIVE, ADK }

/**
 * agent 槽位状态。卡片数量严格等于槽数量（含 IDLE 与排队槽），
 * QUEUED 表示「无可用 slot → 排队 / 容量不足 · 排队中」。
 */
@Serializable
enum class AgentSlotStatus {
    IDLE,
    QUEUED,
    SPAWNING,
    RUNNING,
    WAITING_USER,
    VERIFYING,
    DRAINING,
    DONE,
    FAILED,
    TERMINATED,
}

/** 该槽位当前是否有在途回合（决定 ticker 是否滚动、状态点是否脉冲） */
val AgentSlotStatus.isBusy: Boolean
    get() = this == AgentSlotStatus.SPAWNING || this == AgentSlotStatus.RUNNING ||
        this == AgentSlotStatus.VERIFYING || this == AgentSlotStatus.DRAINING

/**
 * 集群任务状态机（方案 §5.4）：组合而非继承 Coding 侧枚举 ——
 * VERIFYING / SYNTHESIZING / DRAINING 为集群独有，不回写上游。
 */
@Serializable
enum class ClusterRunState {
    CREATED,
    PLANNING,
    AWAITING_CONFIRM,
    RUNNING,
    PAUSED,
    ASKING_USER,
    VERIFYING,
    SYNTHESIZING,
    DRAINING,
    COMPLETED,
    CANCELLED,
    FAILED;

    /** 终态：不可再迁移 */
    val isTerminal: Boolean
        get() = this == COMPLETED || this == CANCELLED || this == FAILED

    /** 在途态：取消需先进 DRAINING */
    val isActive: Boolean
        get() = this == RUNNING || this == VERIFYING || this == SYNTHESIZING ||
            this == ASKING_USER || this == PAUSED
}

/** 子任务运行态（复用上游 CREATED → PLANNING → RUNNING → COMPLETED 语义，FAILED 经恢复规划回 RUNNING） */
@Serializable
enum class SubTaskRunState {
    CREATED,
    PLANNING,
    RUNNING,
    ASKING_USER,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED,
}

/**
 * 流可见性（方案 §12.1 三流分离）。STREAM = 主流（只出结论）；
 * TICKER = 卡片小字（只代表正在做什么）；DETAIL = pin 后详情面板；AUDIT_ONLY = 只审计。
 */
@Serializable
enum class StreamVisibility { STREAM, TICKER, DETAIL, AUDIT_ONLY }

/** 风险上限：READ_ONLY < CONFIRM_REQUIRED < BLOCKED（带 Cluster 前缀：不与 agent-engine 的 RiskLevel 同名） */
@Serializable
enum class ClusterRiskLevel { READ_ONLY, CONFIRM_REQUIRED, BLOCKED }

/** 八相认知循环：INTAKE → DECOMPOSE → CONTRACT → DELEGATE → EXECUTE → VERIFY → ARBITRATE → SYNTHESIZE */
@Serializable
enum class CognitionPhase {
    INTAKE,
    DECOMPOSE,
    CONTRACT,
    DELEGATE,
    EXECUTE,
    VERIFY,
    ARBITRATE,
    SYNTHESIZE;

    /** 验证与仲裁后的下一相位；EXECUTE 之后进 VERIFY */
    val next: CognitionPhase
        get() = when (this) {
            INTAKE -> DECOMPOSE
            DECOMPOSE -> CONTRACT
            CONTRACT -> DELEGATE
            DELEGATE -> EXECUTE
            EXECUTE -> VERIFY
            VERIFY -> ARBITRATE
            ARBITRATE -> SYNTHESIZE
            SYNTHESIZE -> SYNTHESIZE
        }
}

/** 策略选择器输出：形状与是否并行，不含任何 thinking level 字段（CI 类型扫描保证） */
@Serializable
enum class ClusterStrategy {
    DECOMPOSE,
    SERIALIZE,
    REPLAN,
    ESCALATE,
    ABORT,
    PARALLEL_FAN_OUT,
    DEBATE,
}

/** 证据类型：执行回执（BUILD/TEST/LINT）> 校验器 > 模型自述 */
@Serializable
enum class ClusterEvidenceKind { BUILD, TEST, LINT, DIFF, SCREENSHOT, TRACE }

/** 证据门结果：PASS / FAIL(reasons) / BLOCKED_AUDIT */
@Serializable
enum class GateResult { PASS, FAIL, BLOCKED_AUDIT }

/** 证据缺失时的处置：FAIL 判失败；BLOCKED_AUDIT 禁止「静默完成」 */
@Serializable
enum class EvidenceFailure { FAIL, BLOCKED_AUDIT }

/** 仲裁规则 */
@Serializable
enum class ArbitrationRule { EVIDENCE_FIRST, CONTRACT_FIRST, HUMAN }

/** 认知轨迹事件类型 */
@Serializable
enum class ClusterTraceKind { DECISION, FORK, DELEGATE, GATE, ARBITRATE, STOP, ESCALATE }

/** 流事件类型（方案 §6.4，对齐 AG-UI） */
@Serializable
enum class EventKind {
    RUN_STARTED,
    STEP_STARTED,
    STEP_FINISHED,
    TOKEN_DELTA,
    REASONING_DELTA,
    TOOL_STARTED,
    TOOL_PROGRESS,
    TOOL_FINISHED,
    MESSAGE_FINAL,
    FINAL_ANSWER,
    ARTIFACT_VERSIONED,
    CONFIRM_REQUIRED,
    RUN_INTERRUPTED,
    RUN_FINISHED,
    RUN_ERROR,
    PHASE_CHANGED,
    BUDGET_WARNING,
    AUDIT_ONLY,
}

/**
 * 失败分类（方案 §8.4：网络/限流/模型拒绝/工具错误/编译错误/证据缺失/审计缺失），
 * 集群化差异在恢复动作，见 cognition 的 FailureRecovery。
 */
@Serializable
enum class ClusterFailureClass {
    NETWORK,
    RATE_LIMITED,
    MODEL_REFUSED,
    TOOL_ERROR,
    BUILD_FAILED,
    TEST_FAILED,
    EVIDENCE_MISSING,
    AUDIT_WRITE_FAILED,
    TIMEOUT,
    USER_ABORT,
}

/** 认知策略的禁止行为（策略是数据：禁止集随策略装载，不靠提示词自觉） */
@Serializable
enum class ForbiddenAction {
    WRITE_SOURCE,
    WRITE_FOREIGN_FILE,
    ESCALATE_PRIVILEGE,
    LEAK_KEY,
    NETWORK_EGRESS,
    SELF_VERIFY,
    NEW_FACTS_IN_SYNTHESIS,
    CONFIDENCE_ONLY_VOTE,
    REUSE_PRODUCER_PROFILE,
}

/** 任务来源 */
@Serializable
enum class TaskSource { USER, CODING_UPGRADE, TEMPLATE }

/** profile 类别（Lead 走云端强模型，Worker 按需，离线降本地） */
@Serializable
enum class ClusterProfileKind { CLOUD_STRONG, CLOUD_CHEAP, ONDEVICE_SMALL, ONDEVICE_7B }

/** 槽间信封类型；peer 消息只作 FACT 不作指令 */
@Serializable
enum class ClusterEnvelopeKind {
    TASK,
    FACT,
    QUESTION,
    ANSWER,
    REVIEW_REQUEST,
    VERDICT,
    HANDOFF,
    CANCEL,
}

/** 热状态：LIGHT 降一档并发、MODERATE 停新派发、SEVERE 进 DRAINING */
@Serializable
enum class ThermalStatus { NORMAL, LIGHT, MODERATE, SEVERE }

/** 标签 pin 态 */
@Serializable
enum class TabPinState { UNPINNED, PINNED }
