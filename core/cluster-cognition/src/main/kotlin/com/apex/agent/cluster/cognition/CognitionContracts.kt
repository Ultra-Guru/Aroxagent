package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ClusterFailureClass
import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.model.ClusterSubTask
import com.apex.agent.cluster.model.ClusterTask
import com.apex.agent.cluster.model.ClusterToolGrant
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.ContextFork
import com.apex.agent.cluster.model.ExclusionProof
import com.apex.agent.cluster.model.GoalContract
import com.apex.agent.cluster.model.ThermalStatus

/** 一个相位内 host 的执行结果：token 数、是否无进展超时、拆出的子任务、修正后的目标、最终答案 */
data class CognitionPhaseOutcome(
    val ok: Boolean,
    val message: String = "",
    val tokens: Long = 0,
    val timedOut: Boolean = false,
    val subTasks: List<ClusterSubTask> = emptyList(),
    val goal: GoalContract? = null,
    val answer: String? = null,
)

enum class CognitionSubTaskStatus { DONE, ASKING_USER, FAILED, ABORTED }

/** 单个子任务的执行结果 */
data class CognitionSubTaskOutcome(
    val subTaskId: String,
    val slotId: String,
    val status: CognitionSubTaskStatus,
    val message: String = "",
    val tokens: Long = 0,
    val failure: ClusterFailureClass? = null,
    val artifactIds: List<String> = emptyList(),
)

/** 派发决定：哪个槽、哪套认知策略、带哪份 fork 与授权、给多少预算 */
data class CognitionDelegation(
    val subTaskId: String,
    val slotId: String,
    val policyId: String,
    val fork: ContextFork,
    val grant: ClusterToolGrant,
    val walletTokens: Long,
    val idempotencyKey: String,
)

/** 一组互相冲突的候选结论（待 ARBITRATE 裁定） */
data class CognitionEvidenceConflict(
    val subject: String,
    val candidates: List<ArbitrationCandidate>,
)

/** host 提供的任务现场快照：子任务、证据包、排除证明、冲突、热状态 */
data class CognitionSnapshot(
    val subTasks: List<ClusterSubTask>,
    val bundles: List<EvidenceBundle>,
    val exclusionProofs: Map<String, ExclusionProof> = emptyMap(),
    val conflicts: List<CognitionEvidenceConflict> = emptyList(),
    val failureHistory: Int = 0,
    val thermal: ThermalStatus = ThermalStatus.NORMAL,
    val predictedOutputTokens: Long = 0,
)

data class CognitionEscalationRequest(
    val reason: String,
    val question: String,
    val options: List<String> = emptyList(),
)

enum class CognitionEscalationStatus { APPROVED, REJECTED, ANSWERED, TIMEOUT }

data class CognitionEscalationOutcome(val status: CognitionEscalationStatus, val answer: String = "")

/**
 * 认知循环与运行时的边界：循环只做「想」（拆解、派发、验证、裁定、收尾），
 * 「做」（跑 LLM 回合、执行工具、落证据包、问用户）全部由 host 实现。
 */
interface CognitionPhaseHost {
    suspend fun plan(task: ClusterTask, phase: CognitionPhase, policyIds: List<String>): CognitionPhaseOutcome

    suspend fun execute(task: ClusterTask, decisions: List<CognitionDelegation>): List<CognitionSubTaskOutcome>

    suspend fun snapshot(): CognitionSnapshot

    suspend fun escalate(task: ClusterTask, request: CognitionEscalationRequest): CognitionEscalationOutcome

    fun isAbortRequested(): Boolean = false
}

data class CognitionRunOptions(
    val clock: () -> Long = System::currentTimeMillis,
    val maxVerifyRounds: Int = 2,
    val maxReplans: Int = 2,
    val maxRounds: Int = 24,
    val maxConcurrency: Int = 4,
    val leaseMs: Long = 120_000L,
    val gate: EvidenceGate = EvidenceGate(),
)

data class CognitionResult(
    val state: ClusterRunState,
    val phase: CognitionPhase,
    val finalAnswer: String,
    val gaps: List<String>,
    val tokensUsed: Long,
    val partial: Boolean,
    val reason: String,
    val stopCondition: StopCondition? = null,
)
