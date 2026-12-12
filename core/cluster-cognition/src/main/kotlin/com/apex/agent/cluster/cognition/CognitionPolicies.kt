package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ClusterPolicyIds
import com.apex.agent.cluster.model.ClusterPolicyIds.ARBITER_EVIDENCE
import com.apex.agent.cluster.model.ClusterPolicyIds.LEAD_BALANCED
import com.apex.agent.cluster.model.ClusterPolicyIds.SCOUT_READONLY
import com.apex.agent.cluster.model.ClusterPolicyIds.SYNTHESIZER_EVIDENCE
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.ForbiddenAction
import com.apex.agent.cluster.model.ForbiddenAction.CONFIDENCE_ONLY_VOTE
import com.apex.agent.cluster.model.ForbiddenAction.ESCALATE_PRIVILEGE
import com.apex.agent.cluster.model.ForbiddenAction.LEAK_KEY
import com.apex.agent.cluster.model.ForbiddenAction.NETWORK_EGRESS
import com.apex.agent.cluster.model.ForbiddenAction.NEW_FACTS_IN_SYNTHESIS
import com.apex.agent.cluster.model.ForbiddenAction.REUSE_PRODUCER_PROFILE
import com.apex.agent.cluster.model.ForbiddenAction.SELF_VERIFY
import com.apex.agent.cluster.model.ForbiddenAction.WRITE_FOREIGN_FILE
import com.apex.agent.cluster.model.ForbiddenAction.WRITE_SOURCE

/**
 * 内置认知策略表（13 条，ID 与 ClusterPolicyIds 一一对应）。
 * 六类角色的硬约束逐句落成规则与禁止集：
 * Lead 不写文件、DAG 全验证即停、失败升级重规划；Scout 只读、事实够了或连续 3 次空探即停；
 * Worker 验收通过或预算 80% 即停；Reviewer 不得复用生产者 profile；Synthesizer 不引入新事实，
 * 给不出完整结论就交部分答案与缺口；Arbiter 不搞置信度投票，平票交人，超时由 Lead 裁定并标注。
 */
object CognitionPolicies {

    val LEAD: CognitionPolicy = CognitionPolicy(
        id = LEAD_BALANCED,
        role = CognitionRole.LEAD,
        phase = CognitionPhase.INTAKE,
        rules = listOf(
            PolicyRule(CognitionTrigger.GOAL_UNVERIFIABLE, CognitionAction.ASK_USER),
            PolicyRule(CognitionTrigger.DECOMPOSE_CYCLE, CognitionAction.REPLAN),
            PolicyRule(CognitionTrigger.DECOMPOSE_EMPTY, CognitionAction.REPLAN),
            PolicyRule(CognitionTrigger.FILE_OVERLAP, CognitionAction.REJECT_PARALLEL),
            PolicyRule(CognitionTrigger.NO_FREE_SLOT, CognitionAction.QUEUE),
            PolicyRule(CognitionTrigger.EVIDENCE_CONFLICT, CognitionAction.ESCALATE),
            PolicyRule(CognitionTrigger.DEPENDENCY_STUCK, CognitionAction.REPLAN),
            PolicyRule(CognitionTrigger.ALL_VERIFIED, CognitionAction.STOP),
            PolicyRule(CognitionTrigger.BUDGET_EXHAUSTED, CognitionAction.PARTIAL_ANSWER),
        ),
        stopConditions = listOf(
            StopCondition.AllVerified,
            StopCondition.ConsecutiveFailures(2),
            StopCondition.UserAbort,
            StopCondition.NoProgress(3),
        ),
        forbidden = listOf(WRITE_SOURCE, SELF_VERIFY),
    )

    val SCOUT: CognitionPolicy = CognitionPolicy(
        id = SCOUT_READONLY,
        role = CognitionRole.SCOUT,
        phase = CognitionPhase.DECOMPOSE,
        rules = listOf(
            PolicyRule(CognitionTrigger.GOAL_UNVERIFIABLE, CognitionAction.ASK_USER),
            PolicyRule(CognitionTrigger.PROBE_EMPTY, CognitionAction.STOP),
            PolicyRule(CognitionTrigger.PEER_ANSWERED, CognitionAction.PROCEED),
            PolicyRule(CognitionTrigger.BUDGET_WARNING, CognitionAction.STOP),
        ),
        stopConditions = listOf(
            StopCondition.FactsSufficient(3),
            StopCondition.NoProgress(3),
            StopCondition.BudgetThreshold(0.8f),
            StopCondition.UserAbort,
        ),
        forbidden = listOf(WRITE_SOURCE, WRITE_FOREIGN_FILE, NETWORK_EGRESS, SELF_VERIFY),
    )

    private fun worker(id: String): CognitionPolicy = CognitionPolicy(
        id = id,
        role = CognitionRole.WORKER,
        phase = CognitionPhase.EXECUTE,
        rules = listOf(
            PolicyRule(CognitionTrigger.ACCEPTANCE_PASS, CognitionAction.STOP),
            PolicyRule(CognitionTrigger.BUDGET_WARNING, CognitionAction.STOP),
            PolicyRule(CognitionTrigger.LOCAL_GATE_RED, CognitionAction.RETRY),
            PolicyRule(CognitionTrigger.ACCEPTANCE_MISSING, CognitionAction.REQUEST_REVIEW),
            PolicyRule(CognitionTrigger.EVIDENCE_MISSING, CognitionAction.REQUEST_REVIEW),
        ),
        stopConditions = listOf(
            StopCondition.AcceptancePass,
            StopCondition.BudgetThreshold(0.8f),
            StopCondition.ConsecutiveFailures(2),
            StopCondition.UserAbort,
        ),
        forbidden = listOf(WRITE_FOREIGN_FILE, ESCALATE_PRIVILEGE, LEAK_KEY, SELF_VERIFY),
    )

    private fun reviewer(id: String, extraForbidden: ForbiddenAction? = null): CognitionPolicy =
        CognitionPolicy(
            id = id,
            role = CognitionRole.REVIEWER,
            phase = CognitionPhase.VERIFY,
            rules = listOf(
                PolicyRule(CognitionTrigger.EVIDENCE_MISSING, CognitionAction.REQUEST_REVIEW),
                PolicyRule(CognitionTrigger.LOCAL_GATE_RED, CognitionAction.REQUEST_REVIEW),
                PolicyRule(CognitionTrigger.PRODUCER_PROFILE_REUSE, CognitionAction.REQUEST_REVIEW),
                PolicyRule(CognitionTrigger.ALL_VERIFIED, CognitionAction.STOP),
            ),
            stopConditions = listOf(
                StopCondition.AllVerified,
                StopCondition.ConsecutiveFailures(2),
                StopCondition.UserAbort,
            ),
            forbidden = listOf(REUSE_PRODUCER_PROFILE, SELF_VERIFY) + listOfNotNull(extraForbidden),
        )

    // 属性名与策略 ID 常量同名时一律写全限定名：对象成员优先于 import，裸名会解析到属性自身
    val WORKER_TDD: CognitionPolicy = worker(ClusterPolicyIds.WORKER_TDD)
    val WORKER_IMPL: CognitionPolicy = worker(ClusterPolicyIds.WORKER_IMPL)
    val WORKER_DOCS: CognitionPolicy = worker(ClusterPolicyIds.WORKER_DOCS)
    val WORKER_HARNESS: CognitionPolicy = worker(ClusterPolicyIds.WORKER_HARNESS)
    val WORKER_TERMINAL: CognitionPolicy = worker(ClusterPolicyIds.WORKER_TERMINAL)
    val WORKER_BROWSER: CognitionPolicy = worker(ClusterPolicyIds.WORKER_BROWSER)

    val REVIEWER_ADVERSARIAL: CognitionPolicy = reviewer(ClusterPolicyIds.REVIEWER_ADVERSARIAL)
    val REVIEWER_SECURITY: CognitionPolicy = reviewer(ClusterPolicyIds.REVIEWER_SECURITY, LEAK_KEY)
    val REVIEWER_PERF: CognitionPolicy = reviewer(ClusterPolicyIds.REVIEWER_PERF)

    val SYNTHESIZER: CognitionPolicy = CognitionPolicy(
        id = SYNTHESIZER_EVIDENCE,
        role = CognitionRole.SYNTHESIZER,
        phase = CognitionPhase.SYNTHESIZE,
        rules = listOf(
            // 证据缺失一律退回重新验证，绝不直接综合
            PolicyRule(CognitionTrigger.EVIDENCE_MISSING, CognitionAction.REQUEST_REVIEW),
            PolicyRule(CognitionTrigger.BUDGET_EXHAUSTED, CognitionAction.PARTIAL_ANSWER),
            PolicyRule(CognitionTrigger.ALL_VERIFIED, CognitionAction.STOP),
        ),
        stopConditions = listOf(
            StopCondition.BudgetThreshold(1.0f),
            StopCondition.UserAbort,
        ),
        forbidden = listOf(NEW_FACTS_IN_SYNTHESIS, WRITE_SOURCE, SELF_VERIFY),
    )

    val ARBITER: CognitionPolicy = CognitionPolicy(
        id = ARBITER_EVIDENCE,
        role = CognitionRole.ARBITER,
        phase = CognitionPhase.ARBITRATE,
        rules = listOf(
            PolicyRule(CognitionTrigger.EVIDENCE_CONFLICT, CognitionAction.ESCALATE),
            // 仲裁超时 → 交给 Lead 裁定并在轨迹里标注
            PolicyRule(CognitionTrigger.TIMEOUT, CognitionAction.PROCEED),
        ),
        stopConditions = listOf(StopCondition.UserAbort),
        forbidden = listOf(CONFIDENCE_ONLY_VOTE, REUSE_PRODUCER_PROFILE),
    )

    val ALL: List<CognitionPolicy> = listOf(
        LEAD,
        SCOUT,
        WORKER_TDD,
        WORKER_IMPL,
        WORKER_DOCS,
        WORKER_HARNESS,
        WORKER_TERMINAL,
        WORKER_BROWSER,
        REVIEWER_ADVERSARIAL,
        REVIEWER_SECURITY,
        REVIEWER_PERF,
        SYNTHESIZER,
        ARBITER,
    )

    private val byId: Map<String, CognitionPolicy> = ALL.associateBy { it.id }

    fun find(policyId: String): CognitionPolicy? = byId[policyId]

    fun mustFind(policyId: String): CognitionPolicy =
        find(policyId) ?: throw IllegalArgumentException("未登记的认知策略: $policyId")

    fun forRole(role: CognitionRole): List<CognitionPolicy> = ALL.filter { it.role == role }

    /** 相位负责人：前四相归 Lead，执行归 Worker，验证归 Reviewer，仲裁归 Arbiter，综合归 Synthesizer */
    fun ownerRole(phase: CognitionPhase): CognitionRole = when (phase) {
        CognitionPhase.INTAKE,
        CognitionPhase.DECOMPOSE,
        CognitionPhase.CONTRACT,
        CognitionPhase.DELEGATE,
            -> CognitionRole.LEAD

        CognitionPhase.EXECUTE -> CognitionRole.WORKER
        CognitionPhase.VERIFY -> CognitionRole.REVIEWER
        CognitionPhase.ARBITRATE -> CognitionRole.ARBITER
        CognitionPhase.SYNTHESIZE -> CognitionRole.SYNTHESIZER
    }

    fun forPhase(phase: CognitionPhase): List<CognitionPolicy> = forRole(ownerRole(phase))
}
