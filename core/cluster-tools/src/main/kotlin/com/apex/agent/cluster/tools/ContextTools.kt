package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ClusterEvidenceKind
import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.core.tools.ToolMetadata
import com.apex.agent.core.tools.ToolResult
import com.apex.agent.core.tools.builtin.BaseTool
import com.apex.agent.core.tools.toolSchema

private val CR = ClusterRiskLevel.CONFIRM_REQUIRED
private val RO = ClusterRiskLevel.READ_ONLY

/** 证据种类取值（AttachEvidence 的 kind） */
private val EVIDENCE_KINDS = ClusterEvidenceKind.entries.map { it.name }

/** fork 上下文（只读）：从检查点切上下文，带可选引用 */
class ClusterForkContextTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterForkContext",
    name = "ClusterForkContext",
    description = "Fork a context snapshot from a checkpoint with optional extra refs. " +
        "Returns the fork id and its exclusion proof.",
    declaredSchema = toolSchema {
        string("checkpointId", required = true, description = "Checkpoint to fork from")
        stringArray("refs", description = "Blackboard keys or artifact ids to include")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.CONTEXT, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 发布契约（Lead）：文件所有权 / 接口 / 验收，产生新版本 */
class ClusterPublishContractTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterPublishContract",
    name = "ClusterPublishContract",
    description = "Publish the contract block (file ownership, interfaces, acceptance) under a new version. " +
        "Returns the version.",
    declaredSchema = toolSchema {
        objectParam("contractBlock", required = true, description = "Contract with file ownership and interfaces")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.CONTEXT, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 读黑板（导航入口，只读）：按键 / 作用域 / 版本读任务黑板 */
class ClusterReadBlackboardTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterReadBlackboard",
    name = "ClusterReadBlackboard",
    description = "Read a key, or the whole scope, from the task blackboard at an optional version. " +
        "Available in every phase.",
    declaredSchema = toolSchema {
        string("key", description = "Fact key; omit to read the scope")
        string("scope", description = "Blackboard scope; defaults to the task")
        integer("version", description = "Read at this version instead of the latest")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.CONTEXT, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 发布事实（只读风险）：带期望版本写黑板，冲突即失败 */
class ClusterPublishFactTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterPublishFact",
    name = "ClusterPublishFact",
    description = "Write a fact to the blackboard with an expected version (optimistic concurrency). " +
        "Returns the new version or a conflict.",
    declaredSchema = toolSchema {
        string("key", required = true, description = "Fact key")
        string("value", required = true, description = "Fact value as JSON text")
        integer("expectedVersion", description = "Fail with a conflict when the key moved past this version")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.CONTEXT, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 黑板 CAS（只读风险）：原子比较并交换，返回新版本或冲突 */
class ClusterCompareAndSwapFactTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterCompareAndSwapFact",
    name = "ClusterCompareAndSwapFact",
    description = "Atomic compare-and-swap on a blackboard fact. Returns the new version or a conflict.",
    declaredSchema = toolSchema {
        string("key", required = true, description = "Fact key")
        string("expected", required = true, description = "Value that must be present")
        string("value", required = true, description = "Value to swap in")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.CONTEXT, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 提交产物（导航入口）：uri + sha256 + 所有权 glob，返回 artifactId@版本 */
class ClusterSubmitArtifactTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSubmitArtifact",
    name = "ClusterSubmitArtifact",
    description = "Submit an artifact for a sub-task (uri, sha256, owned globs). " +
        "Returns the artifact id and version for ClusterSubmitEvidence.",
    declaredSchema = toolSchema {
        string("subTaskId", required = true, description = "Sub-task that owns the artifact")
        string("uri", required = true, description = "File path or URI of the artifact")
        string("sha256", required = true, description = "Hex sha256 of the artifact content")
        stringArray("globs", description = "Globs the artifact claims as its file ownership")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.CONTEXT, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 取产物（只读） */
class ClusterGetArtifactTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterGetArtifact",
    name = "ClusterGetArtifact",
    description = "Fetch an artifact by id at an optional version.",
    declaredSchema = toolSchema {
        string("artifactId", required = true, description = "Artifact id")
        integer("version", description = "Version; defaults to the latest")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.CONTEXT, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 列产物（只读） */
class ClusterListArtifactsTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterListArtifacts",
    name = "ClusterListArtifacts",
    description = "List the artifacts of a task, optionally filtered by kind.",
    declaredSchema = toolSchema {
        string("taskId", required = true, description = "Task whose artifacts to list")
        string("kind", description = "Artifact kind filter")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.CONTEXT, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 附证据（只读风险）：把构建 / 测试 / lint / diff / 截图 / trace 证据挂到产物 */
class ClusterAttachEvidenceTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterAttachEvidence",
    name = "ClusterAttachEvidence",
    description = "Attach build, test, lint, diff, screenshot, or trace evidence to an artifact.",
    declaredSchema = toolSchema {
        string("artifactId", required = true, description = "Artifact the evidence supports")
        string("kind", required = true, description = "Evidence kind", enumValues = EVIDENCE_KINDS)
        string("detail", description = "Command, exit code, and a short tail of the output")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.CONTEXT, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 导出证据包（用户动作）：默认脱敏；不进模型 */
class ClusterExportEvidencePackTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterExportEvidencePack",
    name = "ClusterExportEvidencePack",
    description = "User action. Export the evidence pack of a task, redacted by default.",
    declaredSchema = toolSchema {
        string("taskId", required = true, description = "Task to export")
        boolean("redact", description = "Redact secrets and personal data", defaultValue = true)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.CONTEXT, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}
