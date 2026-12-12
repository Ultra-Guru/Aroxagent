package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.core.tools.ToolMetadata
import com.apex.agent.core.tools.ToolResult
import com.apex.agent.core.tools.builtin.BaseTool
import com.apex.agent.core.tools.toolSchema

private val CR = ClusterRiskLevel.CONFIRM_REQUIRED
private val RO = ClusterRiskLevel.READ_ONLY

/** 所有权审计（只读）：契约块的文件所有权不得重叠，返回冲突列表 */
class ClusterDisjointAuditTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterDisjointAudit",
    name = "ClusterDisjointAudit",
    description = "Check that the contract block has disjoint file ownership. Returns the conflicts.",
    declaredSchema = toolSchema {
        objectParam("contractBlock", required = true, description = "Contract with file ownership")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.VERIFY, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 本地闸门（执行 / 验证）：限时限目录跑命令，返回退出码与尾部输出 */
class ClusterRunLocalGateTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterRunLocalGate",
    name = "ClusterRunLocalGate",
    description = "Run local gate commands in a working directory with a timeout. Returns exit codes and output tails.",
    declaredSchema = toolSchema {
        stringArray("commands", required = true, description = "Commands to run in order")
        string("cwd", required = true, description = "Working directory")
        integer("timeoutMs", description = "Timeout per command", minimum = 1.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.VERIFY, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 提交证据（只读风险）：结构化证据包 */
class ClusterSubmitEvidenceTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSubmitEvidence",
    name = "ClusterSubmitEvidence",
    description = "Submit a structured evidence bundle for an artifact.",
    declaredSchema = toolSchema {
        string("artifactId", required = true, description = "Artifact the evidence supports")
        objectParam("bundle", required = true, description = "Evidence bundle: kind, command, exit code, tail")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.VERIFY, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 请求评审（只读风险） */
class ClusterRequestReviewTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterRequestReview",
    name = "ClusterRequestReview",
    description = "Request a review of an artifact, optionally naming the reviewer policy.",
    declaredSchema = toolSchema {
        string("artifactId", required = true, description = "Artifact to review")
        string("reviewerPolicy", description = "Reviewer policy id; defaults to reviewer.adversarial@v1")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.VERIFY, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 合并队列（Lead） */
class ClusterMergeQueueTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterMergeQueue",
    name = "ClusterMergeQueue",
    description = "Merge a queue of artifacts into the task under a merge strategy.",
    declaredSchema = toolSchema {
        stringArray("artifactIds", required = true, description = "Artifacts to merge, in order")
        string("strategy", description = "Merge strategy", enumValues = listOf("sequential", "three-way", "squash"))
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.VERIFY, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 否决并行（Lead）：否决若干槽位的并行产物并给出理由 */
class ClusterRejectParallelTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterRejectParallel",
    name = "ClusterRejectParallel",
    description = "Reject the parallel outputs of the given slots with a reason. They are re-planned.",
    declaredSchema = toolSchema {
        stringArray("slotIds", required = true, description = "Slots whose outputs are rejected")
        string("reason", required = true, description = "Why the outputs are rejected")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.VERIFY, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 验证产物（评审 / 验证角色）：生产者不得自验，宿主按 reviewerProfile 复核 */
class ClusterVerifyArtifactTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterVerifyArtifact",
    name = "ClusterVerifyArtifact",
    description = "Verify an artifact against a gate with a reviewer profile. The producer never verifies its own artifact.",
    declaredSchema = toolSchema {
        string("artifactId", required = true, description = "Artifact to verify")
        string("gate", description = "Gate to run against; defaults to build and test")
        string("reviewerProfile", description = "Reviewer profile; defaults to adversarial")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.VERIFY, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}
