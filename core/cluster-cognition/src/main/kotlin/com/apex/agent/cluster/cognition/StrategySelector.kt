package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ClusterStrategy
import com.apex.agent.cluster.model.ClusterTopology
import com.apex.agent.cluster.model.DeviceTier
import com.apex.agent.cluster.model.ThermalStatus

/**
 * 策略选择器的输入（方案 §8.3）。全部是可观测事实：拓扑、依赖密度、预估输出规模、
 * 证据冲突数、失败史、设备档位、剩余预算、热状态、槽数、文件归属重叠率、上下文上限。
 */
data class StrategyInput(
    val topology: ClusterTopology = ClusterTopology.STAR,
    val dependencyDensity: Float = 0f,
    val predictedOutputTokens: Long = 0,
    val evidenceConflicts: Int = 0,
    val failureHistory: Int = 0,
    val deviceClass: DeviceTier = DeviceTier.T1,
    val remainingBudget: Float = 1f,
    val thermal: ThermalStatus = ThermalStatus.NORMAL,
    val slots: Int = 1,
    val fileOwnershipOverlap: Float = 0f,
    val contextCeiling: Long = 0,
)

/** 策略决定：选中的策略、命中的规则名、人话原因 */
data class StrategyDecision(
    val strategy: ClusterStrategy,
    val rule: String,
    val reason: String,
) {
    companion object {
        const val RULE_HEADROOM = "headroom<10%"
        const val RULE_THERMAL = "thermal=SEVERE"
        const val RULE_REPLAN = "failureHistory>=3"
        const val RULE_ESCALATE = "evidenceConflicts>=2"
        const val RULE_DENSITY = "dependencyDensity>0.6"
        const val RULE_CONTEXT = "predicted>ceiling*0.5"
        const val RULE_T0 = "T0&&slots>2"
        const val RULE_OVERLAP = "fileOwnershipOverlap>20%"
        const val RULE_DEBATE = "topology=DEBATE"
        const val RULE_FAN_OUT = "device>=T2"
        const val RULE_SERIAL = "default-serialize"
    }
}

/**
 * 策略选择器：规则按风险从高到低排序，命中即返回（没有置信度打分，可单测复现）。
 *
 * 规则表（方案 §8.3，逐条落地）：
 * 1. 剩余预算 < 10% → ABORT；
 * 2. 热状态 SEVERE → SERIALIZE（停新派发，只收尾）；
 * 3. 失败史 ≥ 3 → REPLAN；
 * 4. 证据冲突 ≥ 2 → ESCALATE（同源冲突靠投票解决不了，直接升级）；
 * 5. 依赖密度 > 0.6 → SERIALIZE；
 * 6. 预估输出 > 上下文上限 × 0.5 → DECOMPOSE；
 * 7. T0 且槽数 > 2 → SERIALIZE；
 * 8. 文件归属重叠 > 20% → SERIALIZE；
 * 9. DEBATE 拓扑且有冲突 → DEBATE；
 * 10. 设备档位 ≥ T2 → PARALLEL_FAN_OUT，否则 SERIALIZE 兜底。
 */
object ClusterStrategySelector {
    const val MIN_HEADROOM: Float = 0.10f
    const val DENSITY_SERIALIZE_ABOVE: Float = 0.6f
    const val CONTEXT_DECOMPOSE_FRACTION: Double = 0.5
    const val OVERLAP_SERIALIZE_ABOVE: Float = 0.20f
    const val T0_SLOT_LIMIT: Int = 2
    const val REPLAN_AFTER_FAILURES: Int = 3

    fun select(input: StrategyInput): StrategyDecision = when {
        input.remainingBudget < MIN_HEADROOM ->
            StrategyDecision(ClusterStrategy.ABORT, StrategyDecision.RULE_HEADROOM, "剩余预算不足 10%，中止收尾")

        input.thermal == ThermalStatus.SEVERE ->
            StrategyDecision(ClusterStrategy.SERIALIZE, StrategyDecision.RULE_THERMAL, "热状态严重，停止新派发")

        input.failureHistory >= REPLAN_AFTER_FAILURES ->
            StrategyDecision(ClusterStrategy.REPLAN, StrategyDecision.RULE_REPLAN, "失败史 ${input.failureHistory} 次，重规划")

        input.evidenceConflicts >= 2 ->
            StrategyDecision(
                ClusterStrategy.ESCALATE,
                StrategyDecision.RULE_ESCALATE,
                "证据冲突 ${input.evidenceConflicts} 处，升级处理",
            )

        input.dependencyDensity > DENSITY_SERIALIZE_ABOVE ->
            StrategyDecision(
                ClusterStrategy.SERIALIZE,
                StrategyDecision.RULE_DENSITY,
                "依赖密度过高，改串行",
            )

        input.contextCeiling > 0 && input.predictedOutputTokens > 0 &&
            input.predictedOutputTokens >
            (input.contextCeiling * CONTEXT_DECOMPOSE_FRACTION).toLong() ->
            StrategyDecision(
                ClusterStrategy.DECOMPOSE,
                StrategyDecision.RULE_CONTEXT,
                "预估输出超过上下文上限的一半，继续拆解",
            )

        input.deviceClass == DeviceTier.T0 && input.slots > T0_SLOT_LIMIT ->
            StrategyDecision(ClusterStrategy.SERIALIZE, StrategyDecision.RULE_T0, "低端设备槽数受限，改串行")

        input.fileOwnershipOverlap > OVERLAP_SERIALIZE_ABOVE ->
            StrategyDecision(
                ClusterStrategy.SERIALIZE,
                StrategyDecision.RULE_OVERLAP,
                "文件归属重叠超过 20%，改串行",
            )

        input.topology == ClusterTopology.DEBATE && input.evidenceConflicts > 0 ->
            StrategyDecision(ClusterStrategy.DEBATE, StrategyDecision.RULE_DEBATE, "辩论拓扑下存在争议，进入辩论")

        input.deviceClass.supportsFanOut ->
            StrategyDecision(ClusterStrategy.PARALLEL_FAN_OUT, StrategyDecision.RULE_FAN_OUT, "依赖稀疏，并行扇出")

        else ->
            StrategyDecision(ClusterStrategy.SERIALIZE, StrategyDecision.RULE_SERIAL, "低端档位并行无收益，串行执行")
    }
}
