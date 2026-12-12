package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.core.tools.ToolMetadata
import com.apex.agent.core.tools.ToolResult
import com.apex.agent.core.tools.builtin.BaseTool
import com.apex.agent.core.tools.toolSchema

private val CR = ClusterRiskLevel.CONFIRM_REQUIRED
private val RO = ClusterRiskLevel.READ_ONLY

/** 相位取值（SetPhase 的 phase） */
private val PHASES = CognitionPhase.entries.map { it.name }

/** 设相位（Lead）：force 跳过闸门检查，审计留痕 */
class ClusterSetPhaseTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSetPhase",
    name = "ClusterSetPhase",
    description = "Move the task to a phase. force skips the gate check and is written to the audit trail.",
    declaredSchema = toolSchema {
        string("phase", required = true, description = "Target phase", enumValues = PHASES)
        boolean("force", description = "Skip the gate check", defaultValue = false)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COGNITION, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 预算估算（Lead，只读） */
class ClusterEstimateTokenBudgetTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterEstimateTokenBudget",
    name = "ClusterEstimateTokenBudget",
    description = "Estimate the token budget of a draft under the task context.",
    declaredSchema = toolSchema {
        objectParam("draft", required = true, description = "Draft plan or prompt to estimate")
        string("context", description = "Extra context that counts toward the budget")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COGNITION, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/**选拓扑（Lead，只读）：按输入推荐协作拓扑 */
class ClusterSelectTopologyTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSelectTopology",
    name = "ClusterSelectTopology",
    description = "Recommend a collaboration topology for the described input.",
    declaredSchema = toolSchema {
        string("input", required = true, description = "Task shape: parallelism, coupling, risk")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COGNITION, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 选策略（Lead，只读） */
class ClusterSelectStrategyTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSelectStrategy",
    name = "ClusterSelectStrategy",
    description = "Recommend a delegation strategy (policy ids, verify rounds) for the strategy input.",
    declaredSchema = toolSchema {
        objectParam("input", required = true, description = "Strategy input: task shape, budget, risk, roles")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COGNITION, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 上报（全相位，需确认）：升级给用户或 lead，阻塞到有答复或超时 */
class ClusterEscalateTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterEscalate",
    name = "ClusterEscalate",
    description = "Escalate to the user or the lead with a reason. Blocks until answered or timed out.",
    declaredSchema = toolSchema {
        string("reason", required = true, description = "What blocks the slot")
        string("target", description = "user or lead; defaults to the lead")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COGNITION, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 设停止条件（Lead） */
class ClusterSetStopConditionTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSetStopCondition",
    name = "ClusterSetStopCondition",
    description = "Set the stop conditions of the task, such as budget_exhausted or evidence_complete.",
    declaredSchema = toolSchema {
        stringArray("conditions", required = true, description = "Stop condition names")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COGNITION, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 载入认知策略（Lead） */
class ClusterLoadCognitionPolicyTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterLoadCognitionPolicy",
    name = "ClusterLoadCognitionPolicy",
    description = "Load a cognition policy by id and optional version into the lead's context.",
    declaredSchema = toolSchema {
        string("policyId", required = true, description = "Policy id, such as reviewer.adversarial@v1")
        string("version", description = "Pin a policy version")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COGNITION, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}
