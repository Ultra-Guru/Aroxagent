package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.DEFAULT_TASK_TOKEN_BUDGET
import kotlinx.serialization.Serializable

/** 预算水位：正常 / 80% 预警 / 100% 用尽 */
enum class BudgetLevel { NORMAL, WARNING, EXHAUSTED }

/** 80% 预警线（方案硬指标：用到 80% 即「预算 80% · 收尾中」） */
const val BUDGET_WARNING_FRACTION: Float = 0.8f

/**
 * 认知预算（运行期视图，不落盘；落盘的钱包是 model.ClusterBudget）。
 * task → slot → tool 三级中的第一级；reserveForVerify 是给 VERIFY 相的预留，
 * EXECUTE 相不得侵占（reserveIntact 为 false 即停止派发新工作）。
 */
@Serializable
data class CognitionBudget(
    val totalTokens: Long = DEFAULT_TASK_TOKEN_BUDGET,
    val usedTokens: Long = 0,
    val perSlotTokens: Map<String, Long> = emptyMap(),
    val wallClockMs: Long = 0,
    val currencyMicros: Long? = null,
    val reserveForVerify: Float = 0.15f,
) {
    init {
        require(reserveForVerify in 0f..1f) { "reserveForVerify 必须在 0..1：$reserveForVerify" }
    }

    /** 已用比例；没有预算时视为 100% */
    val spentFraction: Float
        get() = if (totalTokens <= 0) 1f else usedTokens.toFloat() / totalTokens.toFloat()

    /** 剩余比例（0..1），策略选择器的 remainingBudget */
    val headroomFraction: Float
        get() = (1f - spentFraction).coerceIn(0f, 1f)

    /** 给 VERIFY 相的预留 token 数 */
    val reserveTokens: Long
        get() = (totalTokens * reserveForVerify).toLong()

    val level: BudgetLevel
        get() = when {
            spentFraction >= 1f -> BudgetLevel.EXHAUSTED
            spentFraction >= BUDGET_WARNING_FRACTION -> BudgetLevel.WARNING
            else -> BudgetLevel.NORMAL
        }

    /** 预留是否完好：执行阶段还能否派发新工作 */
    val reserveIntact: Boolean
        get() = totalTokens - usedTokens > reserveTokens

    /** 记一笔用量（slotId 为空表示相位负责人的回合，只记到任务级） */
    fun charge(slotId: String?, tokens: Long): CognitionBudget {
        if (tokens <= 0) return this
        return copy(
            usedTokens = usedTokens + tokens,
            perSlotTokens = if (slotId == null) {
                perSlotTokens
            } else {
                perSlotTokens + (slotId to ((perSlotTokens[slotId] ?: 0L) + tokens))
            },
        )
    }

    /** 某个槽位可用多少：剩余额度与该槽位上限（没有上限就是全部剩余）取小 */
    fun allowance(slotId: String, slotCap: Long): Long {
        val remaining = (totalTokens - usedTokens).coerceAtLeast(0L)
        val spent = perSlotTokens[slotId] ?: 0L
        return if (slotCap <= 0) remaining else minOf(remaining, (slotCap - spent).coerceAtLeast(0L))
    }
}
