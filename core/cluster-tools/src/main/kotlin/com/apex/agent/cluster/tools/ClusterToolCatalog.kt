package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ClusterRoleCatalog
import com.apex.agent.cluster.model.ClusterToolGrant
import com.apex.agent.cluster.model.ClusterToolIds
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.core.tools.AgentTool
import com.apex.agent.core.tools.DefaultToolExecutor
import com.apex.agent.core.tools.DefaultToolRegistry
import com.apex.agent.core.tools.SafeAgentTool
import com.apex.agent.core.tools.ToolExecutor
import com.apex.agent.core.tools.ToolMetadata
import com.apex.agent.core.tools.ToolRegistry

/** 一个槽位拿到的私有工具面：集群工具 + 角色卡里的通用工具，都只在这个槽位的注册表里 */
data class ClusterSlotTools(
    val registry: ToolRegistry,
    val executor: ToolExecutor,
    val clusterToolIds: List<String>,
    val globalToolIds: List<String>,
    val droppedToolIds: List<String>,
    val narrowed: Boolean,
)

/**
 * 集群工具目录。工具永不进 Coding 的全局注册表：每个槽位调用 [forSlot] 得到自己的私有注册表与执行器，
 * 未授权的工具整行不注册（模型看不到，而不是看到后报无权限）。
 */
class ClusterToolCatalog(private val host: ClusterToolHost) {

    private val tools: List<AgentTool> by lazy {
        listOf(
            ClusterCreateTaskTool(host), ClusterUpdateTopologyTool(host), ClusterDecomposeTool(host),
            ClusterAssignSlotTool(host), ClusterMaterializeContextTool(host), ClusterDispatchTool(host),
            ClusterSynthesizeTool(host), ClusterPauseTool(host), ClusterResumeTool(host), ClusterTakeoverTool(host),
            ClusterTerminateTool(host), ClusterReplanTool(host),
            ClusterForkContextTool(host), ClusterPublishContractTool(host), ClusterReadBlackboardTool(host),
            ClusterPublishFactTool(host), ClusterCompareAndSwapFactTool(host), ClusterSubmitArtifactTool(host),
            ClusterGetArtifactTool(host), ClusterListArtifactsTool(host), ClusterAttachEvidenceTool(host),
            ClusterExportEvidencePackTool(host),
            ClusterSendMessageTool(host), ClusterBroadcastTool(host), ClusterAskPeerTool(host),
            ClusterAskUserTool(host), ClusterNegotiateTool(host), ClusterVoteTool(host), ClusterArbitrateTool(host),
            ClusterHandoffTool(host),
            ClusterSetPhaseTool(host), ClusterEstimateTokenBudgetTool(host), ClusterSelectTopologyTool(host),
            ClusterSelectStrategyTool(host), ClusterEscalateTool(host), ClusterSetStopConditionTool(host),
            ClusterLoadCognitionPolicyTool(host),
            ClusterDisjointAuditTool(host), ClusterRunLocalGateTool(host), ClusterSubmitEvidenceTool(host),
            ClusterRequestReviewTool(host), ClusterMergeQueueTool(host), ClusterRejectParallelTool(host),
            ClusterVerifyArtifactTool(host),
            ClusterAcquireWorktreeTool(host), ClusterAcquireTmuxSessionTool(host), ClusterReleaseWorkspaceTool(host),
            ClusterAcquirePtyTool(host), ClusterSyncRemoteArtifactTool(host), ClusterRunRemoteCommandTool(host),
            ClusterBrowserLeaseTool(host), ClusterA11yLeaseTool(host),
            ClusterQueryAuditTool(host), ClusterExportTraceTool(host), ClusterGetCostTool(host),
            ClusterGetCapacityTool(host), ClusterPinTabTool(host), ClusterUnpinTabTool(host),
            ClusterSetTickerTool(host), ClusterRecallTool(host), ClusterSaveFactTool(host), ClusterQuarantineTool(host),
        )
    }

    fun all(): List<AgentTool> = tools

    /** UI 内部三件（pin / unpin / ticker）：只给页面用，永不进模型 */
    fun uiInternal(): List<AgentTool> = tools.filter { it.id in ClusterToolIds.UI_INTERNAL }

    /** 用户动作三件（终止 / 导出证据包 / 导出 trace）：只由页面触发，不进模型 */
    fun userActions(): List<AgentTool> =
        tools.filter { ClusterToolSpecs.of(it.id)?.audience == ClusterToolAudience.USER }

    /**
     * 为一个槽位装配工具面。
     *
     * 可见 = 相位与角色允许 ∩ 授权的 allow/deny；角色卡里的通用工具经 [global] 取到后委托 [globalExecutor] 执行。
     * 集群工具超过 [SLOT_TOOL_CAP] 个时按「授权显式列出 > 角色卡 > 导航入口 > 其余」截断，被截掉的记入
     * droppedToolIds 并置 narrowed（工具面收窄）。[grant] 用提供者，授权续租后闸门即时生效。
     */
    fun forSlot(
        roleId: String,
        grant: () -> ClusterToolGrant,
        phase: CognitionPhase,
        global: (String) -> AgentTool?,
        globalExecutor: ToolExecutor?,
        clock: () -> Long = System::currentTimeMillis,
        confirm: suspend (ClusterToolCall) -> Boolean = { false },
        audit: ClusterToolAudit? = null,
    ): ClusterSlotTools {
        val current = grant()
        val roleAllowed = (ClusterRoleCatalog.find(roleId)?.allowedTools ?: emptyList()).toSet()
        val visible = ClusterToolSpecs.forModel(phase, roleId).filter { spec ->
            spec.id !in current.denyTools && (current.allowTools.isEmpty() || spec.id in current.allowTools)
        }
        fun rank(id: String): Int = when {
            id in current.allowTools -> 0
            id in roleAllowed -> 1
            id in ClusterToolIds.NAVIGATION_ENTRY -> 2
            else -> 3
        }
        val kept = visible.sortedBy { rank(it.id) }.take(SLOT_TOOL_CAP)
        val keptIds = kept.map { it.id }
        val droppedIds = visible.map { it.id }.filter { it !in keptIds }

        val registry = DefaultToolRegistry()
        val byId = tools.associateBy { it.id }
        kept.mapNotNull { byId[it.id] }.forEach { registry.register(SafeAgentTool(it)) }

        val delegate = globalExecutor
        val globalTools = if (delegate == null) {
            emptyList()
        } else {
            roleAllowed.filter { !ClusterToolIds.isClusterTool(it) }.distinct().sorted().mapNotNull { id ->
                global(id)?.let { SafeAgentTool(GlobalToolDelegate(it, delegate)) }
            }
        }
        globalTools.forEach { registry.register(it) }

        val executor = DefaultToolExecutor(
            registry,
            ClusterGrantGate(roleId, grant, clock, confirm, audit),
            null,
            schemaValidation = true,
        )
        return ClusterSlotTools(
            registry = registry,
            executor = executor,
            clusterToolIds = keptIds,
            globalToolIds = globalTools.map { it.id },
            droppedToolIds = droppedIds,
            narrowed = droppedIds.isNotEmpty(),
        )
    }

    companion object {
        /** 单槽集群工具上限（schema 合计预算约 8KB） */
        const val SLOT_TOOL_CAP = 8
    }
}

/** 角色卡通用工具的委托：契约取自源工具，执行走全局执行器，集群 host 不参与 */
private class GlobalToolDelegate(
    private val source: AgentTool,
    private val executor: ToolExecutor,
) : AgentTool {
    override val id: String get() = source.id
    override val name: String get() = source.name
    override val description: String get() = source.description
    override val parametersSchema: String get() = source.parametersSchema
    override val metadata: ToolMetadata get() = source.metadata
    override suspend fun execute(arguments: String): String = executor.execute(source.id, arguments)
}
