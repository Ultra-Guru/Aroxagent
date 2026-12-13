package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ArbitrationRule
import com.apex.agent.cluster.model.ClusterEvidenceKind

/** 一个待裁定的候选结论：来自某个 slot 的产物 / 判断及其证据情况 */
data class ArbitrationCandidate(
    val slotId: String,
    val profileId: String,
    val summary: String = "",
    val evidenceCount: Int = 0,
    val receiptKinds: Set<ClusterEvidenceKind> = emptySet(),
    val acceptancePassed: Int = 0,
    val acceptanceTotal: Int = 0,
    val modelFamily: String? = null,
) {
    val acceptanceRatio: Float
        get() = if (acceptanceTotal <= 0) 0f else acceptancePassed.toFloat() / acceptanceTotal

    val receiptCount: Int
        get() = receiptKinds.size
}

/** 仲裁结论：胜出候选；needsHuman 表示平票交人；leadRuling 表示超时后由 Lead 裁定并标注 */
data class ArbitrationVerdict(
    val rule: ArbitrationRule,
    val winner: ArbitrationCandidate?,
    val needsHuman: Boolean,
    val rationale: String,
    val leadRuling: Boolean = false,
    val dissent: String = "",
) {
    val winnerSlotId: String?
        get() = winner?.slotId
}

/**
 * 仲裁器（方案 §8.3）：EVIDENCE_FIRST 按执行回执数、证据数排序；CONTRACT_FIRST 按验收通过率排序。
 * 硬约束：不做只凭置信度的投票 —— 平票一律交人；仲裁超时由 Lead 裁定并标注；
 * 候选全部同源（同一模型家族）时平票没有信息量，同样交人。
 */
object ConflictArbiter {

    fun arbitrate(
        candidates: List<ArbitrationCandidate>,
        rule: ArbitrationRule = ArbitrationRule.EVIDENCE_FIRST,
        timedOut: Boolean = false,
    ): ArbitrationVerdict {
        if (rule == ArbitrationRule.HUMAN) {
            return ArbitrationVerdict(rule, null, true, "按约定交由人裁定")
        }
        if (candidates.isEmpty()) {
            return ArbitrationVerdict(rule, null, true, "没有候选结论，交人裁定")
        }
        val comparator = rank(rule)
        val ranked = candidates.sortedWith(comparator).asReversed()
        val top = ranked.first()
        if (candidates.size == 1) {
            return ArbitrationVerdict(rule, top, false, "只有一个候选结论，直接采纳")
        }
        val tied = ranked.filter { comparator.compare(it, top) == 0 }
        val dissent = ranked.filter { it != top }.joinToString("；") { it.summary.ifBlank { it.slotId } }

        if (timedOut) {
            return ArbitrationVerdict(
                rule = rule,
                winner = top,
                needsHuman = false,
                rationale = "仲裁超时 · Lead 裁定并标注（取证据最多者）",
                leadRuling = true,
                dissent = dissent,
            )
        }
        if (tied.size > 1) {
            val family = tied.first().modelFamily
            val sameSource = family != null && tied.all { it.modelFamily == family }
            return ArbitrationVerdict(
                rule = rule,
                winner = null,
                needsHuman = true,
                rationale = if (sameSource) "平票且候选同源（同一模型家族），交人裁定" else "平票，不凭置信度投票，交人裁定",
            )
        }
        return ArbitrationVerdict(rule, top, false, "证据占优者胜出（${rule}）", dissent = dissent)
    }

    private fun rank(rule: ArbitrationRule): Comparator<ArbitrationCandidate> = when (rule) {
        ArbitrationRule.CONTRACT_FIRST ->
            compareBy<ArbitrationCandidate> { it.acceptanceRatio }.thenBy { it.evidenceCount }

        else ->
            compareBy<ArbitrationCandidate> { it.receiptCount }.thenBy { it.evidenceCount }
    }
}
