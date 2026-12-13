package com.apex.agent.cluster.tools

import com.apex.agent.core.tools.ToolCategory
import com.apex.agent.core.tools.ToolMetadata
import com.apex.agent.core.tools.ToolRisk
import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.cluster.model.ClusterToolIds
import com.apex.agent.cluster.model.CognitionPhase

/** 七个工具族（与方案表 18–24 一一对应）；只决定宿主的分组展示，风险另算 */
enum class ClusterToolFamily(val category: ToolCategory) {
    TASK_GRAPH(ToolCategory.AGENT),
    CONTEXT(ToolCategory.CONTEXT),
    COMMS(ToolCategory.AGENT),
    COGNITION(ToolCategory.AGENT),
    VERIFY(ToolCategory.SECURITY),
    WORKSPACE(ToolCategory.TERMINAL),
    OBSERVE(ToolCategory.CONTEXT),
}

/** 工具面向谁：MODEL = 按相位 / 角色注入模型；USER = 只由用户在页面触发；UI_INTERNAL = 页面内部命令 */
enum class ClusterToolAudience { MODEL, USER, UI_INTERNAL }

/** 一个集群工具的授权契约：族 / 风险 / 面向 / 可见相位 / 可用角色 */
data class ClusterToolSpec(
    val id: String,
    val family: ClusterToolFamily,
    val risk: ClusterRiskLevel,
    val audience: ClusterToolAudience,
    val phases: Set<CognitionPhase>,
    val roles: Set<String>,
)

/**
 * 62 个工具的授权表（唯一事实源；工具类只引用，不各自声明风险）。
 * roles 为空表示不限角色；NAVIGATION_ENTRY 六个入口不受 phases 限制。
 */
object ClusterToolSpecs {

    private val INTAKE = setOf(CognitionPhase.INTAKE)
    private val DECOMPOSE = setOf(CognitionPhase.DECOMPOSE)
    private val CONTRACT = setOf(CognitionPhase.CONTRACT)
    private val DELEGATE = setOf(CognitionPhase.DELEGATE)
    private val EXECUTE = setOf(CognitionPhase.EXECUTE)
    private val VERIFY = setOf(CognitionPhase.VERIFY)
    private val ARBITRATE = setOf(CognitionPhase.ARBITRATE)
    private val SYNTHESIZE = setOf(CognitionPhase.SYNTHESIZE)
    private val PLAN = INTAKE + DECOMPOSE + DELEGATE
    private val PLAN_AND_DECOMPOSE = INTAKE + DECOMPOSE
    private val DELEGATE_AND_EXECUTE = DELEGATE + EXECUTE
    private val BUILD = EXECUTE + VERIFY
    private val REVIEW = VERIFY + ARBITRATE
    private val EXECUTE_REVIEW = EXECUTE + VERIFY + ARBITRATE
    private val RESEARCH = EXECUTE_REVIEW + SYNTHESIZE
    private val ALL_PHASES = CognitionPhase.entries.toSet()

    private val LEAD = setOf(ClusterToolRoles.LEAD)
    private val ARBITER = setOf(ClusterToolRoles.ARBITER)
    private val SYNTHESIZER = setOf(ClusterToolRoles.SYNTHESIZER)
    private val LEAD_AND_VERIFIER = setOf(ClusterToolRoles.LEAD, ClusterToolRoles.VERIFIER)
    private val REVIEWER_AND_VERIFIER = setOf(ClusterToolRoles.REVIEWER, ClusterToolRoles.VERIFIER)
    private val TERMINAL = setOf(ClusterToolRoles.TERMINAL_ENGINEER)
    private val BROWSER = setOf(ClusterToolRoles.BROWSER_ENGINEER)
    private val LEASE_ROLES = setOf(
        ClusterToolRoles.TERMINAL_ENGINEER,
        ClusterToolRoles.BROWSER_ENGINEER,
        ClusterToolRoles.SECURITY_AUDITOR,
    )
    private val QUARANTINE_ROLES = setOf(ClusterToolRoles.VERIFIER, ClusterToolRoles.SECURITY_AUDITOR)
    private val USER = setOf(ClusterToolRoles.USER)

    private val RO = ClusterRiskLevel.READ_ONLY
    private val CR = ClusterRiskLevel.CONFIRM_REQUIRED

    private fun model(id: String, family: ClusterToolFamily, risk: ClusterRiskLevel, phases: Set<CognitionPhase>, roles: Set<String> = emptySet()) =
        ClusterToolSpec(id, family, risk, ClusterToolAudience.MODEL, phases, roles)

    private fun user(id: String, family: ClusterToolFamily) =
        ClusterToolSpec(id, family, CR, ClusterToolAudience.USER, emptySet(), USER)

    private fun ui(id: String, family: ClusterToolFamily) =
        ClusterToolSpec(id, family, RO, ClusterToolAudience.UI_INTERNAL, emptySet(), emptySet())

    /** 族内顺序即默认装配优先级 */
    val ALL: List<ClusterToolSpec> = listOf(
        // 任务与图
        model(ClusterToolIds.CREATE_TASK, ClusterToolFamily.TASK_GRAPH, CR, INTAKE, LEAD),
        model(ClusterToolIds.UPDATE_TOPOLOGY, ClusterToolFamily.TASK_GRAPH, CR, DECOMPOSE + CONTRACT, LEAD),
        model(ClusterToolIds.DECOMPOSE, ClusterToolFamily.TASK_GRAPH, RO, DECOMPOSE, LEAD),
        model(ClusterToolIds.ASSIGN_SLOT, ClusterToolFamily.TASK_GRAPH, CR, DELEGATE, LEAD),
        model(ClusterToolIds.MATERIALIZE_CONTEXT, ClusterToolFamily.TASK_GRAPH, RO, DELEGATE, LEAD),
        model(ClusterToolIds.DISPATCH, ClusterToolFamily.TASK_GRAPH, CR, DELEGATE, LEAD),
        model(ClusterToolIds.SYNTHESIZE, ClusterToolFamily.TASK_GRAPH, RO, SYNTHESIZE, SYNTHESIZER),
        model(ClusterToolIds.PAUSE, ClusterToolFamily.TASK_GRAPH, CR, ALL_PHASES, LEAD),
        model(ClusterToolIds.RESUME, ClusterToolFamily.TASK_GRAPH, CR, ALL_PHASES, LEAD),
        model(ClusterToolIds.TAKEOVER, ClusterToolFamily.TASK_GRAPH, CR, EXECUTE + ARBITRATE, LEAD + ARBITER),
        user(ClusterToolIds.TERMINATE, ClusterToolFamily.TASK_GRAPH),
        model(ClusterToolIds.REPLAN, ClusterToolFamily.TASK_GRAPH, CR, EXECUTE_REVIEW, LEAD),
        // 上下文与黑板
        model(ClusterToolIds.FORK_CONTEXT, ClusterToolFamily.CONTEXT, RO, DELEGATE_AND_EXECUTE),
        model(ClusterToolIds.PUBLISH_CONTRACT, ClusterToolFamily.CONTEXT, CR, CONTRACT, LEAD),
        model(ClusterToolIds.READ_BLACKBOARD, ClusterToolFamily.CONTEXT, RO, ALL_PHASES),
        model(ClusterToolIds.PUBLISH_FACT, ClusterToolFamily.CONTEXT, RO, RESEARCH),
        model(ClusterToolIds.COMPARE_AND_SWAP_FACT, ClusterToolFamily.CONTEXT, RO, EXECUTE_REVIEW),
        model(ClusterToolIds.SUBMIT_ARTIFACT, ClusterToolFamily.CONTEXT, CR, BUILD),
        model(ClusterToolIds.GET_ARTIFACT, ClusterToolFamily.CONTEXT, RO, RESEARCH),
        model(ClusterToolIds.LIST_ARTIFACTS, ClusterToolFamily.CONTEXT, RO, RESEARCH),
        model(ClusterToolIds.ATTACH_EVIDENCE, ClusterToolFamily.CONTEXT, RO, BUILD),
        user(ClusterToolIds.EXPORT_EVIDENCE_PACK, ClusterToolFamily.CONTEXT),
        // 通信与协商
        model(ClusterToolIds.SEND_MESSAGE, ClusterToolFamily.COMMS, RO, ALL_PHASES),
        model(ClusterToolIds.BROADCAST, ClusterToolFamily.COMMS, RO, EXECUTE_REVIEW, LEAD),
        model(ClusterToolIds.ASK_PEER, ClusterToolFamily.COMMS, RO, BUILD),
        model(ClusterToolIds.ASK_USER, ClusterToolFamily.COMMS, CR, ALL_PHASES),
        model(ClusterToolIds.NEGOTIATE, ClusterToolFamily.COMMS, RO, EXECUTE + ARBITRATE, LEAD),
        model(ClusterToolIds.VOTE, ClusterToolFamily.COMMS, RO, ARBITRATE, ARBITER),
        model(ClusterToolIds.ARBITRATE, ClusterToolFamily.COMMS, CR, ARBITRATE, ARBITER),
        model(ClusterToolIds.HANDOFF, ClusterToolFamily.COMMS, CR, EXECUTE + ARBITRATE, LEAD),
        // 认知策略
        model(ClusterToolIds.SET_PHASE, ClusterToolFamily.COGNITION, CR, ALL_PHASES, LEAD),
        model(ClusterToolIds.ESTIMATE_TOKEN_BUDGET, ClusterToolFamily.COGNITION, RO, PLAN, LEAD),
        model(ClusterToolIds.SELECT_TOPOLOGY, ClusterToolFamily.COGNITION, RO, PLAN_AND_DECOMPOSE, LEAD),
        model(ClusterToolIds.SELECT_STRATEGY, ClusterToolFamily.COGNITION, RO, DELEGATE_AND_EXECUTE + VERIFY, LEAD),
        model(ClusterToolIds.ESCALATE, ClusterToolFamily.COGNITION, CR, ALL_PHASES),
        model(ClusterToolIds.SET_STOP_CONDITION, ClusterToolFamily.COGNITION, CR, PLAN, LEAD),
        model(ClusterToolIds.LOAD_COGNITION_POLICY, ClusterToolFamily.COGNITION, CR, PLAN, LEAD),
        // 验证链
        model(ClusterToolIds.DISJOINT_AUDIT, ClusterToolFamily.VERIFY, RO, CONTRACT + DELEGATE + VERIFY, LEAD_AND_VERIFIER),
        model(ClusterToolIds.RUN_LOCAL_GATE, ClusterToolFamily.VERIFY, CR, BUILD),
        model(ClusterToolIds.SUBMIT_EVIDENCE, ClusterToolFamily.VERIFY, RO, BUILD),
        model(ClusterToolIds.REQUEST_REVIEW, ClusterToolFamily.VERIFY, RO, BUILD),
        model(ClusterToolIds.MERGE_QUEUE, ClusterToolFamily.VERIFY, CR, VERIFY + SYNTHESIZE, LEAD),
        model(ClusterToolIds.REJECT_PARALLEL, ClusterToolFamily.VERIFY, CR, REVIEW, LEAD),
        model(ClusterToolIds.VERIFY_ARTIFACT, ClusterToolFamily.VERIFY, CR, VERIFY, REVIEWER_AND_VERIFIER),
        // 工作区与远端
        model(ClusterToolIds.ACQUIRE_WORKTREE, ClusterToolFamily.WORKSPACE, CR, EXECUTE),
        model(ClusterToolIds.ACQUIRE_TMUX_SESSION, ClusterToolFamily.WORKSPACE, CR, EXECUTE),
        model(ClusterToolIds.RELEASE_WORKSPACE, ClusterToolFamily.WORKSPACE, RO, BUILD),
        model(ClusterToolIds.ACQUIRE_PTY, ClusterToolFamily.WORKSPACE, CR, EXECUTE),
        model(ClusterToolIds.SYNC_REMOTE_ARTIFACT, ClusterToolFamily.WORKSPACE, CR, EXECUTE, TERMINAL),
        model(ClusterToolIds.RUN_REMOTE_COMMAND, ClusterToolFamily.WORKSPACE, CR, EXECUTE, TERMINAL),
        model(ClusterToolIds.BROWSER_LEASE, ClusterToolFamily.WORKSPACE, CR, EXECUTE, BROWSER),
        model(ClusterToolIds.A11Y_LEASE, ClusterToolFamily.WORKSPACE, CR, EXECUTE, LEASE_ROLES),
        // 可观测与记忆
        model(ClusterToolIds.QUERY_AUDIT, ClusterToolFamily.OBSERVE, RO, ALL_PHASES),
        user(ClusterToolIds.EXPORT_TRACE, ClusterToolFamily.OBSERVE),
        model(ClusterToolIds.GET_COST, ClusterToolFamily.OBSERVE, RO, ALL_PHASES),
        model(ClusterToolIds.GET_CAPACITY, ClusterToolFamily.OBSERVE, RO, ALL_PHASES),
        ui(ClusterToolIds.PIN_TAB, ClusterToolFamily.OBSERVE),
        ui(ClusterToolIds.UNPIN_TAB, ClusterToolFamily.OBSERVE),
        ui(ClusterToolIds.SET_TICKER, ClusterToolFamily.OBSERVE),
        model(ClusterToolIds.RECALL, ClusterToolFamily.OBSERVE, RO, RESEARCH),
        model(ClusterToolIds.SAVE_FACT, ClusterToolFamily.OBSERVE, CR, BUILD),
        model(ClusterToolIds.QUARANTINE, ClusterToolFamily.OBSERVE, ClusterRiskLevel.BLOCKED, VERIFY, QUARANTINE_ROLES),
    )

    private val byId: Map<String, ClusterToolSpec> = ALL.associateBy { it.id }

    fun of(toolId: String): ClusterToolSpec? = byId[toolId]

    /** 某相位某角色可见的模型工具（不含用户 / UI 内部工具），不含授权过滤 */
    fun forModel(phase: CognitionPhase, roleId: String): List<ClusterToolSpec> =
        ALL.filter { spec ->
            spec.audience == ClusterToolAudience.MODEL &&
                (spec.id in ClusterToolIds.NAVIGATION_ENTRY || phase in spec.phases) &&
                (spec.roles.isEmpty() || roleId in spec.roles)
        }
}
