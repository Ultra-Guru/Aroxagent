package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.ForbiddenAction
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 认知角色：八相循环里的六类职责（Lead / Scout / Worker / Reviewer / Synthesizer / Arbiter） */
@Serializable
enum class CognitionRole { LEAD, SCOUT, WORKER, REVIEWER, SYNTHESIZER, ARBITER }

/** 触发条件：全部是可观测事实，是策略规则表的自变量（策略是数据，随模板装载） */
@Serializable
enum class CognitionTrigger {
    GOAL_UNVERIFIABLE,
    DECOMPOSE_CYCLE,
    DECOMPOSE_EMPTY,
    FILE_OVERLAP,
    NO_FREE_SLOT,
    ACCEPTANCE_PASS,
    BUDGET_WARNING,
    BUDGET_EXHAUSTED,
    EVIDENCE_MISSING,
    EVIDENCE_CONFLICT,
    ALL_VERIFIED,
    PROBE_EMPTY,
    PEER_ANSWERED,
    REVIEW_REJECTED,
    DEPENDENCY_STUCK,
    LOCAL_GATE_RED,
    PRODUCER_PROFILE_REUSE,
    TIMEOUT,
}

/** 认知动作：策略规则表的因变量 */
@Serializable
enum class CognitionAction {
    PROCEED,
    ASK_USER,
    SERIALIZE,
    REJECT_PARALLEL,
    QUEUE,
    REPLAN,
    REQUEST_REVIEW,
    ESCALATE,
    STOP,
    PARTIAL_ANSWER,
    SWITCH_PROFILE,
    RETRY,
}

/**
 * 停止条件。方案表列了六种（AllVerified / BudgetThreshold / ConsecutiveFailures /
 * WallClock / UserAbort / NoProgress）；策略表另有两句口语化描述 ——
 * 「Scout 事实够了就停」「Worker 验收通过即停」—— 这里补成 FactsSufficient 与
 * AcceptancePass 两个具体条件，保证策略表逐句可执行。
 */
@Serializable
sealed interface StopCondition {
    /** DAG 全部验证通过即停（Lead：不再追加重规划） */
    @Serializable
    @SerialName("allVerified")
    data object AllVerified : StopCondition

    /** 预算用量达到该比例即停（80% = 收尾中，100% = DRAINING） */
    @Serializable
    @SerialName("budgetThreshold")
    data class BudgetThreshold(val fraction: Float) : StopCondition

    /** 同一子任务连续失败达到该次数即停 */
    @Serializable
    @SerialName("consecutiveFailures")
    data class ConsecutiveFailures(val max: Int) : StopCondition

    /** 墙上时钟超过该时长即停 */
    @Serializable
    @SerialName("wallClock")
    data class WallClock(val maxMs: Long) : StopCondition

    /** 用户请求中止 */
    @Serializable
    @SerialName("userAbort")
    data object UserAbort : StopCondition

    /** 连续空探（没有新事实）达到该次数即停 */
    @Serializable
    @SerialName("noProgress")
    data class NoProgress(val maxEmptyProbes: Int) : StopCondition

    /** 已确认事实数达到该条数即停（Scout：事实够了就停） */
    @Serializable
    @SerialName("factsSufficient")
    data class FactsSufficient(val minFacts: Int) : StopCondition

    /** 验收条件通过即停（Worker） */
    @Serializable
    @SerialName("acceptancePass")
    data object AcceptancePass : StopCondition
}

/** 策略规则表的一行：触发条件 → 动作 */
@Serializable
data class PolicyRule(val trigger: CognitionTrigger, val action: CognitionAction)

/**
 * 认知策略：数据而非代码分支 —— 可装载、可版本化（@ 后为策略版本）。
 * decide 是规则表查表，forbidden 是禁止集（执行层强制，不靠提示词自觉）。
 */
@Serializable
data class CognitionPolicy(
    val id: String,
    val role: CognitionRole,
    val phase: CognitionPhase,
    val rules: List<PolicyRule> = emptyList(),
    val stopConditions: List<StopCondition> = emptyList(),
    val forbidden: List<ForbiddenAction> = emptyList(),
    /** 用到总预算的这一比例即收尾（Worker 硬指标 80%） */
    val budgetStopFraction: Float = 0.8f,
    /** Scout：连续空探多少次即认定没有新事实 */
    val emptyProbeLimit: Int = 3,
) {
    /** 查表：命中第一条规则的动作；未登记的触发条件默认放行 */
    fun decide(trigger: CognitionTrigger): CognitionAction =
        rules.firstOrNull { it.trigger == trigger }?.action ?: CognitionAction.PROCEED

    fun forbids(action: ForbiddenAction): Boolean = action in forbidden
}
