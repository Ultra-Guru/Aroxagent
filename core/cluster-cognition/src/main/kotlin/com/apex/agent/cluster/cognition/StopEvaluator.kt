package com.apex.agent.cluster.cognition

import kotlinx.serialization.Serializable

/** 停止条件评估快照：全部是引擎 / 宿主可观测的计数 */
@Serializable
data class StopSnapshot(
    val allVerified: Boolean = false,
    val budgetFraction: Float = 0f,
    val consecutiveFailures: Int = 0,
    val elapsedMs: Long = 0,
    val abortRequested: Boolean = false,
    val emptyProbes: Int = 0,
    val confirmedFacts: Int = 0,
    val acceptancePassed: Boolean = false,
)

/** 命中的停止条件与人话原因 */
@Serializable
data class StopVerdict(val condition: StopCondition, val reason: String)

/**
 * 停止条件评估器：按策略给出的条件顺序逐条判定，首个命中即返回。
 * 一个评估器同时服务 Lead（八相循环边界）与 Scout / Worker（宿主在回合内调用）。
 */
object StopConditionEvaluator {

    fun firstHit(conditions: List<StopCondition>, snapshot: StopSnapshot): StopVerdict? {
        for (condition in conditions) {
            if (matches(condition, snapshot)) return StopVerdict(condition, reason(condition, snapshot))
        }
        return null
    }

    fun matches(condition: StopCondition, snapshot: StopSnapshot): Boolean = when (condition) {
        is StopCondition.AllVerified -> snapshot.allVerified
        is StopCondition.BudgetThreshold -> snapshot.budgetFraction >= condition.fraction
        is StopCondition.ConsecutiveFailures -> snapshot.consecutiveFailures >= condition.max
        is StopCondition.WallClock -> snapshot.elapsedMs >= condition.maxMs
        is StopCondition.UserAbort -> snapshot.abortRequested
        is StopCondition.NoProgress -> snapshot.emptyProbes >= condition.maxEmptyProbes
        is StopCondition.FactsSufficient -> snapshot.confirmedFacts >= condition.minFacts
        is StopCondition.AcceptancePass -> snapshot.acceptancePassed
    }

    fun reason(condition: StopCondition, snapshot: StopSnapshot): String = when (condition) {
        is StopCondition.AllVerified -> "DAG 全部验证通过"
        is StopCondition.BudgetThreshold -> "预算已用 ${(snapshot.budgetFraction * 100).toInt()}%"
        is StopCondition.ConsecutiveFailures -> "连续失败 ${snapshot.consecutiveFailures} 次"
        is StopCondition.WallClock -> "已运行 ${snapshot.elapsedMs} ms，到达时间上限"
        is StopCondition.UserAbort -> "用户请求中止"
        is StopCondition.NoProgress -> "连续 ${snapshot.emptyProbes} 次没有新事实"
        is StopCondition.FactsSufficient -> "已确认 ${snapshot.confirmedFacts} 条事实，足够收尾"
        is StopCondition.AcceptancePass -> "验收条件已通过"
    }
}
