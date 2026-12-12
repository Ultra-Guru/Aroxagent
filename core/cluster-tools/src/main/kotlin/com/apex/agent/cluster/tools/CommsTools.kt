package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ArbitrationRule
import com.apex.agent.cluster.model.ClusterEnvelopeKind
import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.core.tools.ToolMetadata
import com.apex.agent.core.tools.ToolResult
import com.apex.agent.core.tools.builtin.BaseTool
import com.apex.agent.core.tools.toolSchema

private val CR = ClusterRiskLevel.CONFIRM_REQUIRED
private val RO = ClusterRiskLevel.READ_ONLY

/** 信封种类取值（SendMessage / Broadcast 的 kind） */
private val ENVELOPE_KINDS = ClusterEnvelopeKind.entries.map { it.name }

/** 点对点消息（只读风险） */
class ClusterSendMessageTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSendMessage",
    name = "ClusterSendMessage",
    description = "Send a typed envelope to one slot. Refs point at blackboard keys or artifact ids.",
    declaredSchema = toolSchema {
        string("to", required = true, description = "Recipient slot id")
        string("kind", required = true, description = "Envelope kind", enumValues = ENVELOPE_KINDS)
        string("body", required = true, description = "Message body")
        stringArray("refs", description = "Blackboard keys or artifact ids")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COMMS, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 广播（Lead，只读风险） */
class ClusterBroadcastTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterBroadcast",
    name = "ClusterBroadcast",
    description = "Lead only. Broadcast a typed envelope to a scope of slots.",
    declaredSchema = toolSchema {
        string("kind", required = true, description = "Envelope kind", enumValues = ENVELOPE_KINDS)
        string("body", required = true, description = "Message body")
        string("scope", description = "Slots to reach; defaults to the whole task")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COMMS, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 问对等槽（只读风险）：限时等待回答 */
class ClusterAskPeerTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterAskPeer",
    name = "ClusterAskPeer",
    description = "Ask one peer a question and wait up to timeoutMs for its answer.",
    declaredSchema = toolSchema {
        string("to", required = true, description = "Peer slot id")
        string("question", required = true, description = "Question")
        integer("timeoutMs", description = "How long to wait for the answer", minimum = 1.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COMMS, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 问用户（导航入口，需确认）：scope 取 slot / task / safety */
class ClusterAskUserTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterAskUser",
    name = "ClusterAskUser",
    description = "Ask the user a blocking question with options. Scope selects slot, task, or safety. " +
        "Available in every phase.",
    declaredSchema = toolSchema {
        string("question", required = true, description = "One question, no preamble")
        stringArray("options", description = "Choices offered to the user")
        string("scope", required = true, description = "How far the answer applies", enumValues = listOf("slot", "task", "safety"))
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COMMS, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 协商（Lead，只读风险）：有限轮协商，返回共识或僵局 */
class ClusterNegotiateTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterNegotiate",
    name = "ClusterNegotiate",
    description = "Run a bounded negotiation between slots over a proposal. " +
        "Returns the agreed text or the deadlock.",
    declaredSchema = toolSchema {
        stringArray("parties", required = true, description = "Slot ids at the table")
        string("proposal", required = true, description = "Proposal to negotiate")
        integer("rounds", description = "Maximum rounds, 1 to 5", minimum = 1.0, maximum = 5.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COMMS, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 表决（Arbiter，只读风险） */
class ClusterVoteTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterVote",
    name = "ClusterVote",
    description = "Arbiter only. Put a motion to a vote among the given slots.",
    declaredSchema = toolSchema {
        string("motion", required = true, description = "Motion to vote on")
        stringArray("voters", required = true, description = "Slot ids that vote")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COMMS, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 仲裁（Arbiter，需确认） */
class ClusterArbitrateTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterArbitrate",
    name = "ClusterArbitrate",
    description = "Arbiter only. Settle a conflict between parallel outputs under a rule. Returns the verdict.",
    declaredSchema = toolSchema {
        string("conflictId", required = true, description = "Conflict from ClusterDisjointAudit or a review")
        string("rule", required = true, description = "Arbitration rule", enumValues = ArbitrationRule.entries.map { it.name })
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COMMS, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 交接（Lead，需确认）：经检查点把一个槽的工作交给另一个槽 */
class ClusterHandoffTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterHandoff",
    name = "ClusterHandoff",
    description = "Hand the work of one slot to another via a checkpoint id.",
    declaredSchema = toolSchema {
        string("fromSlot", required = true, description = "Slot that gives up the work")
        string("toSlot", required = true, description = "Slot that receives it")
        string("checkpointId", required = true, description = "Checkpoint carrying the context")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.COMMS, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}
