package com.arox.agent.cluster.runtime

import com.arox.agent.cluster.engine.ClusterReplayLevel
import com.arox.agent.cluster.model.ClusterToolIds
import com.arox.agent.cluster.model.PinnedTab
import com.arox.agent.cluster.tools.ClusterToolCall
import com.arox.agent.core.tools.ToolErrorCode
import com.arox.agent.core.tools.ToolResult

/** OBSERVE 族落点：审计查询、trace 导出、成本与容量、UI 内部命令、记忆与隔离 */
internal object ClusterObserveOps {

    suspend fun handle(
        s: ClusterTaskSession,
        call: ClusterToolCall,
        slotId: String,
        runtime: ClusterRuntime,
    ): ToolResult {
        val args = call.args()
        return when (call.toolId) {
            ClusterToolIds.QUERY_AUDIT -> queryAudit(runtime, args)
            ClusterToolIds.EXPORT_TRACE -> exportTrace(s, args)
            ClusterToolIds.GET_COST -> getCost(s, args)
            ClusterToolIds.GET_CAPACITY -> getCapacity(s, runtime)
            ClusterToolIds.PIN_TAB -> pinTab(s, args)
            ClusterToolIds.UNPIN_TAB -> unpinTab(s, args)
            ClusterToolIds.SET_TICKER -> setTicker(s, args)
            ClusterToolIds.RECALL -> recall(s, args)
            ClusterToolIds.SAVE_FACT -> saveFact(s, args, slotId)
            ClusterToolIds.QUARANTINE -> quarantine(s, args)
            else -> ToolResult.fail(ToolErrorCode.NOT_FOUND, "unhandled:${call.toolId}")
        }
    }

    private fun queryAudit(runtime: ClusterRuntime, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val correlationId = args.optionalString("correlationId")
        val from = args.optionalInt("from") ?: 0
        val limit = (args.optionalInt("limit") ?: 50).coerceIn(1, 500)
        val lines = runtime.auditLines().asSequence()
            .filter { correlationId == null || it.contains("\"correlationId\":\"$correlationId\"") }
            .drop(from.coerceAtLeast(0))
            .take(limit)
            .toList()
        if (lines.isEmpty()) return ToolResult.ok("(no audit entries)")
        return ToolResult.ok(lines.joinToString("\n"))
    }

    private suspend fun exportTrace(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val taskId = args.requireString("taskId")
        if (taskId != s.taskId) return ToolResult.invalid("taskId", "未知任务 $taskId")
        val redact = args.booleanWithDefault("redact", true)
        val jsonl = s.journal.exportJsonl(if (redact) ClusterReplayLevel.STRUCTURE else ClusterReplayLevel.PARAMETERS)
            ?: return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "该回放级别不允许导出。")
        return ToolResult.ok(jsonl.ifBlank { "(no events)" })
    }

    private fun getCost(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val slotId = args.optionalString("slotId")
        val snapshot = s.wallet.snapshot()
        val spent = if (slotId != null) {
            "spent[${slotId}] = ${snapshot.spent[slotId] ?: 0L}"
        } else {
            "spent = ${snapshot.spent.map { "${it.key}:${it.value}" }.joinToString(" ")}"
        }
        val budget = s.task.budget
        return ToolResult.ok(
            "task=${budget.taskTokens - budget.usedTokens}/${budget.taskTokens} $spent wall=${budget.wallClockMs}ms",
        )
    }

    private fun getCapacity(s: ClusterTaskSession, runtime: ClusterRuntime): ToolResult {
        val slots = s.task.slots.size
        return ToolResult.ok(
            "slots=$slots free=${(runtime.options.maxSlots - slots).coerceAtLeast(0)} " +
                "thermal=${s.thermal.name} predicted=${s.predictedOutputTokens}",
        )
    }

    private fun pinTab(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val slotId = args.requireString("slotId")
        if (s.pinnedTabs.size >= MAX_PINNED && slotId !in s.pinnedTabs) {
            return ToolResult.fail(ToolErrorCode.INVALID_ARGUMENT, "置顶标签已满（$MAX_PINNED 个），先取消一个再置顶。")
        }
        s.pinnedTabs[slotId] = PinnedTab(slotId = slotId, taskId = s.taskId, order = s.pinnedTabs.size)
        return ToolResult.ok("pinned=${s.pinnedTabs.keys.joinToString(",")}")
    }

    private fun unpinTab(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val slotId = args.requireString("slotId")
        if (s.pinnedTabs.remove(slotId) == null) {
            return ToolResult.invalid("slotId", "$slotId 没有置顶标签。")
        }
        return ToolResult.ok("unpinned:$slotId")
    }

    private fun setTicker(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val mode = args.requireString("tickerMode")
        if (mode !in setOf("full", "action", "off")) {
            return ToolResult.invalid("tickerMode", "ticker 只支持 full / action / off。")
        }
        val speed = args.optionalInt("speed")?.coerceIn(1, 10) ?: s.tickerSpeed
        s.tickerMode = mode
        s.tickerSpeed = speed
        return ToolResult.ok("ticker=$mode speed=$speed")
    }

    private suspend fun recall(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val scope = args.requireString("scope")
        val query = args.requireString("query")
        val hits = s.blackboardLines(scope = scope).filter {
            query.isBlank() || it.contains(query, ignoreCase = true)
        }
        return ToolResult.ok(hits.ifEmpty { listOf("(no recall)") }.joinToString("\n"))
    }

    private suspend fun saveFact(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val scope = args.requireString("scope")
        val fact = args.requireString("fact")
        val key = "mem:$scope:${fact.hashCode().toUInt().toString(16)}"
        val receipt = s.blackboard.publish(
            receiptId = "fact:${s.taskId}:$key:${s.factSeq.incrementAndGet()}",
            key, fact, slotId, scope,
        )
        if (!receipt.accepted) return ToolResult.fail(ToolErrorCode.INVALID_ARGUMENT, receipt.reason)
        return ToolResult.ok("$key@${receipt.version}")
    }

    private fun quarantine(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val entryId = args.requireString("entryId")
        val reason = args.requireString("reason")
        s.quarantined[entryId] = ClusterQuarantineEntry(entryId, reason, by = "verifier", at = s.clock())
        return ToolResult.ok("quarantined:$entryId")
    }

    private const val MAX_PINNED: Int = 6
}
