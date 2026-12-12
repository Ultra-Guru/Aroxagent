package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.cluster.model.ClusterTopology
import com.apex.agent.core.tools.ToolMetadata
import com.apex.agent.core.tools.ToolResult
import com.apex.agent.core.tools.builtin.BaseTool
import com.apex.agent.core.tools.toolSchema

private val CR = ClusterRiskLevel.CONFIRM_REQUIRED
private val RO = ClusterRiskLevel.READ_ONLY

/** 族内共享的相位字面量取值（模型直接写相位名） */
private val PHASES = com.apex.agent.cluster.model.CognitionPhase.entries.map { it.name }

/** 建任务（Lead，INTAKE）：登记目标与验收口径，返回全集群引用的 taskId */
class ClusterCreateTaskTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterCreateTask",
    name = "ClusterCreateTask",
    description = "Register the lead's goal and acceptance as a new cluster task. Returns the taskId every slot refers to.",
    declaredSchema = toolSchema {
        string("goal", required = true, description = "One-sentence goal with measurable acceptance")
        string(
            "topology",
            description = "Collaboration topology; omit to let the lead select",
            enumValues = ClusterTopology.entries.map { it.name },
        )
        string("acceptance", description = "Checks the verifier will run before the task can close")
        integer("budgetTokens", description = "Token budget for the whole task", minimum = 1.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 改拓扑（Lead）：给出理由，记入审计 */
class ClusterUpdateTopologyTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterUpdateTopology",
    name = "ClusterUpdateTopology",
    description = "Switch the collaboration topology of a running task, for example STAR to DEBATE. " +
        "The reason is written to the audit trail.",
    declaredSchema = toolSchema {
        string("taskId", required = true, description = "Task returned by ClusterCreateTask")
        string("topology", required = true, description = "New topology", enumValues = ClusterTopology.entries.map { it.name })
        string("reason", required = true, description = "Why the topology changes")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 分解（Lead，只读，计 token）：产出带文件所有权的子任务列表 */
class ClusterDecomposeTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterDecompose",
    name = "ClusterDecompose",
    description = "Split the task into sub-tasks with file ownership and acceptance. " +
        "Returns the sub-task list to assign with ClusterAssignSlot.",
    declaredSchema = toolSchema {
        string("taskId", required = true, description = "Task to decompose")
        integer("depth", description = "Decomposition depth, 1 to 3", minimum = 1.0, maximum = 3.0)
        stringArray(
            "subTaskSpecs",
            required = true,
            description = "One entry per sub-task: objective :: assignee(role) :: files(globs separated by ;)",
        )
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 派单（Lead）：把子任务绑到槽位与策略，返回派单决定 */
class ClusterAssignSlotTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterAssignSlot",
    name = "ClusterAssignSlot",
    description = "Bind a sub-task to a slot and a cognition policy id. Returns an assignment decision id " +
        "for ClusterDispatch.",
    declaredSchema = toolSchema {
        string("subTaskId", required = true, description = "Sub-task from ClusterDecompose")
        string("slotId", required = true, description = "Free or reusable slot")
        string("policyId", required = true, description = "Cognition policy, such as worker.tdd@v1")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 上下文物化（Lead，只读）：按 fork 计划切出只读上下文视图，返回 fork 与排除证明 */
class ClusterMaterializeContextTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterMaterializeContext",
    name = "ClusterMaterializeContext",
    description = "Fork a read-only context view for a slot from a fork plan. " +
        "Returns the fork id and its exclusion proof.",
    declaredSchema = toolSchema {
        objectParam("forkPlan", required = true, description = "Which checkpoint and refs to include per slot")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 派发（Lead）：把派单决定发到槽位，返回 runId */
class ClusterDispatchTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterDispatch",
    name = "ClusterDispatch",
    description = "Dispatch an assignment decision to its slot. Returns the run id to poll.",
    declaredSchema = toolSchema {
        string("decisionId", required = true, description = "Decision returned by ClusterAssignSlot")
        string("slotId", description = "Overrides the slot of the decision")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 汇总（Synthesizer，只读）：把已验证的证据与产物合成最终答复 */
class ClusterSynthesizeTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSynthesize",
    name = "ClusterSynthesize",
    description = "Merge verified evidence and artifacts into the final answer of the task. " +
        "Only evidence-backed claims are kept.",
    declaredSchema = toolSchema {
        string("taskId", required = true, description = "Task to synthesize")
        string("format", description = "Output format", enumValues = listOf("markdown", "json", "plain"))
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 暂停（Lead）：整任务或单槽暂停并落检查点，返回 checkpointId */
class ClusterPauseTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterPause",
    name = "ClusterPause",
    description = "Pause the whole task or one slot and write a checkpoint. Returns the checkpoint id.",
    declaredSchema = toolSchema {
        string("taskId", description = "Pauses the whole task when given")
        string("slotId", description = "Pauses only this slot when given")
        string("reason", required = true, description = "Why the run is paused")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 续跑（Lead）：从检查点在原槽 / 对等槽 / 父槽恢复，返回 runId */
class ClusterResumeTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterResume",
    name = "ClusterResume",
    description = "Resume from a checkpoint on the same slot, a peer, or the parent. Returns the run id.",
    declaredSchema = toolSchema {
        string("checkpointId", required = true, description = "Checkpoint returned by ClusterPause")
        string("target", description = "Where to resume", enumValues = listOf("Self", "Peer", "Parent"))
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 接管（Lead + Arbiter）：换租约把一个槽的工作移给另一个槽，返回回执 */
class ClusterTakeoverTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterTakeover",
    name = "ClusterTakeover",
    description = "Move the work of one slot to another under a new lease. " +
        "Requires the arbiter consent and returns a receipt.",
    declaredSchema = toolSchema {
        string("fromSlot", required = true, description = "Slot that gives up the work")
        string("toSlot", required = true, description = "Slot that takes over")
        string("leaseId", required = true, description = "Workspace lease to transfer")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 终止（用户动作）：停掉集群任务并释放槽位；不进模型 */
class ClusterTerminateTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterTerminate",
    name = "ClusterTerminate",
    description = "User action. Stop a cluster task and release its slots. Graceful lets slots flush evidence first.",
    declaredSchema = toolSchema {
        string("taskId", required = true, description = "Task to terminate")
        boolean("graceful", description = "Flush evidence before stopping", defaultValue = true)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 重规划（Lead）：按失败类别从某相位重建剩余图，返回新图 */
class ClusterReplanTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterReplan",
    name = "ClusterReplan",
    description = "After a classified failure, rebuild the remaining graph from a phase. " +
        "Returns the new sub-task graph.",
    declaredSchema = toolSchema {
        string("fromPhase", required = true, description = "Phase to replan from", enumValues = PHASES)
        string("failureClass", required = true, description = "Failure class, such as BUILD_FAILED or EVIDENCE_MISSING")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.TASK_GRAPH, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}
