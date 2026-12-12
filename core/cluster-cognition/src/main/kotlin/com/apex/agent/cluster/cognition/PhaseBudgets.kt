package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.CognitionPhase
import kotlinx.serialization.Serializable

/** 相位超时 / 超预算后的处置 */
@Serializable
enum class PhaseTimeoutAction {
    ASK_USER,
    SERIALIZE,
    REJECT_PARALLEL,
    QUEUE,
    RECOVERY_PLAN,
    REQUEST_REVIEW,
    TIE_TO_HUMAN,
    PARTIAL_ANSWER,
}

/**
 * 相位预算：token 占比 + 无进展超时 + 超限处置。
 * timeoutMs 是「无进展超时」而不是墙钟硬上限：相位内只要还在产出 token 就不算超时，
 * 整个超时窗口内零产出才按 onTimeout 处置（LLM 一回合几十秒很常见，硬超时只会误杀）。
 */
data class PhaseBudget(
    val phase: CognitionPhase,
    val owner: CognitionRole,
    val tokenShare: Float,
    val timeoutMs: Long,
    val onTimeout: PhaseTimeoutAction,
)

/** 八相预算表（方案 §8.3）：token 占比合计 100% */
object PhaseBudgets {
    val ALL: List<PhaseBudget> = listOf(
        PhaseBudget(CognitionPhase.INTAKE, CognitionRole.LEAD, 0.03f, 10_000L, PhaseTimeoutAction.ASK_USER),
        PhaseBudget(CognitionPhase.DECOMPOSE, CognitionRole.LEAD, 0.07f, 30_000L, PhaseTimeoutAction.SERIALIZE),
        PhaseBudget(CognitionPhase.CONTRACT, CognitionRole.LEAD, 0.05f, 20_000L, PhaseTimeoutAction.REJECT_PARALLEL),
        PhaseBudget(CognitionPhase.DELEGATE, CognitionRole.LEAD, 0.02f, 5_000L, PhaseTimeoutAction.QUEUE),
        // EXECUTE 按 slot 租约计（每 slot 自己的超时），没有相位级墙钟
        PhaseBudget(CognitionPhase.EXECUTE, CognitionRole.WORKER, 0.60f, 0L, PhaseTimeoutAction.RECOVERY_PLAN),
        // VERIFY 同理：按每个产物的评审超时计
        PhaseBudget(CognitionPhase.VERIFY, CognitionRole.REVIEWER, 0.15f, 0L, PhaseTimeoutAction.REQUEST_REVIEW),
        PhaseBudget(CognitionPhase.ARBITRATE, CognitionRole.ARBITER, 0.05f, 15_000L, PhaseTimeoutAction.TIE_TO_HUMAN),
        PhaseBudget(CognitionPhase.SYNTHESIZE, CognitionRole.SYNTHESIZER, 0.03f, 60_000L, PhaseTimeoutAction.PARTIAL_ANSWER),
    )

    /** token 占比合计（单测锁定 = 1.0） */
    val TOTAL_SHARE: Float = ALL.sumOf { it.tokenShare.toDouble() }.toFloat()

    private val byPhase: Map<CognitionPhase, PhaseBudget> = ALL.associateBy { it.phase }

    fun forPhase(phase: CognitionPhase): PhaseBudget = byPhase.getValue(phase)
}
