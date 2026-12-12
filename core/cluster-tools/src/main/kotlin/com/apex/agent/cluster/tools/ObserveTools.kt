package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.core.tools.ToolMetadata
import com.apex.agent.core.tools.ToolResult
import com.apex.agent.core.tools.builtin.BaseTool
import com.apex.agent.core.tools.toolSchema

private val CR = ClusterRiskLevel.CONFIRM_REQUIRED
private val RO = ClusterRiskLevel.READ_ONLY

/** 查审计（只读，全相位） */
class ClusterQueryAuditTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterQueryAudit",
    name = "ClusterQueryAudit",
    description = "Query the audit trail by correlation id, from a sequence number, with a limit.",
    declaredSchema = toolSchema {
        string("correlationId", description = "Trace id to follow")
        integer("from", description = "Start sequence number")
        integer("limit", description = "Maximum entries", minimum = 1.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.OBSERVE, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 导出 trace（用户动作）：默认脱敏；不进模型 */
class ClusterExportTraceTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterExportTrace",
    name = "ClusterExportTrace",
    description = "User action. Export the trace of a task in a format, redacted by default.",
    declaredSchema = toolSchema {
        string("taskId", required = true, description = "Task to export")
        string("format", description = "Export format", enumValues = listOf("jsonl", "json", "html"))
        boolean("redact", description = "Redact secrets and personal data", defaultValue = true)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.OBSERVE, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 成本查询（只读，全相位） */
class ClusterGetCostTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterGetCost",
    name = "ClusterGetCost",
    description = "Get the token and cost summary of a task or a slot.",
    declaredSchema = toolSchema {
        string("taskId", description = "Task to sum")
        string("slotId", description = "Slot to sum")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.OBSERVE, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 容量查询（只读，全相位）：空闲槽位 / 热状态 / 预测输出 */
class ClusterGetCapacityTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterGetCapacity",
    name = "ClusterGetCapacity",
    description = "Get cluster capacity: free slots, thermal state, and predicted output tokens.",
    declaredSchema = toolSchema { },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.OBSERVE, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 置顶标签（UI 内部命令，不进模型） */
class ClusterPinTabTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterPinTab",
    name = "ClusterPinTab",
    description = "UI internal. Pin a slot tab, optionally at an index.",
    declaredSchema = toolSchema {
        string("slotId", required = true, description = "Slot whose tab is pinned")
        integer("index", description = "Pin position", minimum = 0.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.OBSERVE, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 取消置顶（UI 内部命令，不进模型） */
class ClusterUnpinTabTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterUnpinTab",
    name = "ClusterUnpinTab",
    description = "UI internal. Unpin a slot tab.",
    declaredSchema = toolSchema {
        string("slotId", required = true, description = "Slot whose tab is unpinned")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.OBSERVE, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 设 ticker（UI 内部命令，不进模型） */
class ClusterSetTickerTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSetTicker",
    name = "ClusterSetTicker",
    description = "UI internal. Set the ticker to full, action, or off, with a speed.",
    declaredSchema = toolSchema {
        string("tickerMode", required = true, description = "Ticker level", enumValues = listOf("full", "action", "off"))
        integer("speed", description = "Ticker speed", minimum = 1.0, maximum = 10.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.OBSERVE, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 记忆检索（只读） */
class ClusterRecallTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterRecall",
    name = "ClusterRecall",
    description = "Recall scoped memory facts by query.",
    declaredSchema = toolSchema {
        string("scope", required = true, description = "Memory scope")
        string("query", required = true, description = "What to recall")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.OBSERVE, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 记忆写入 */
class ClusterSaveFactTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSaveFact",
    name = "ClusterSaveFact",
    description = "Save a fact into scoped memory.",
    declaredSchema = toolSchema {
        string("scope", required = true, description = "Memory scope")
        string("fact", required = true, description = "Fact to save")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.OBSERVE, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 隔离（BLOCKED，仅验证 / 安全角色）：隔离审计或记忆条目 */
class ClusterQuarantineTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterQuarantine",
    name = "ClusterQuarantine",
    description = "Verifier only. Quarantine an audit or memory entry by id with a reason. Blocked risk.",
    declaredSchema = toolSchema {
        string("entryId", required = true, description = "Audit or memory entry to quarantine")
        string("reason", required = true, description = "Why the entry is quarantined")
    },
) {
    override fun buildMetadata(): ToolMetadata =
        ClusterToolMeta.of(id, ClusterToolFamily.OBSERVE, ClusterRiskLevel.BLOCKED)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}
