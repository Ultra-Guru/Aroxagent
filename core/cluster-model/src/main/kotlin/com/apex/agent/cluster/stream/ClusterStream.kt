package com.apex.agent.cluster.stream

import com.apex.agent.cluster.model.AgentSlot
import com.apex.agent.cluster.model.AgentSlotStatus
import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.model.ClusterUsage
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.EventKind
import com.apex.agent.cluster.model.StreamVisibility
import kotlinx.serialization.Serializable

/**
 * 流事件（方案 §6.4，对齐 AG-UI）：seq 全局单调（断线重放锚点）；
 * slotId 缺省归 lead；usage 放该消息最后一个事件（last-write-wins 合并）。
 */
@Serializable
data class ClusterStreamEvent(
    val seq: Long,
    val taskId: String,
    val runId: String,
    val kind: EventKind,
    val visibility: StreamVisibility,
    val ts: Long,
    val correlationId: String,
    val slotId: String? = null,
    val text: String = "",
    val toolId: String? = null,
    val argsDigest: String? = null,
    val phase: CognitionPhase? = null,
    val usage: ClusterUsage? = null,
    val meta: Map<String, String> = emptyMap(),
) {
    companion object {
        /** meta 键：产物卡 / 确认闸 / 系统通知的结构化载荷 */
        const val META_ARTIFACT_ID = "artifactId"
        const val META_VERSION = "version"
        const val META_FILE = "file"
        const val META_PRODUCER = "producer"
        const val META_VERIFIED = "verified"
        const val META_NONCE = "nonce"
        const val META_TITLE = "title"
        const val META_DETAIL = "detail"
        const val META_RECOVERABLE = "recoverable"
        const val META_EVIDENCE_COUNT = "evidenceCount"
        const val META_REVIEWER = "reviewer"
        const val META_DURATION_MS = "durationMs"
        const val META_STATE = "state"
        const val META_TRUE = "true"
    }
}

/** 事件到四条流的去向（方案表 27 的唯一真源，单测锁定） */
data class StreamRouting(
    val visibility: StreamVisibility,
    val toMain: Boolean,
    val toTicker: Boolean,
    val toDetail: Boolean,
    val toAudit: Boolean,
)

/**
 * 三流分离路由器。硬契约：TOKEN_DELTA / REASONING_DELTA / TOOL_PROGRESS 的可见性
 * 强制为 TICKER 或 DETAIL，投影层不允许写进主流；FINAL_ANSWER 只有 Synthesizer
 * （phase == SYNTHESIZE）产出时才进主流，其它来源降为 DETAIL。
 */
object ClusterStreamRouter {
    fun route(kind: EventKind, phase: CognitionPhase? = null): StreamRouting = when (kind) {
        EventKind.RUN_STARTED, EventKind.PHASE_CHANGED ->
            StreamRouting(StreamVisibility.STREAM, true, true, true, true)

        EventKind.TOKEN_DELTA, EventKind.REASONING_DELTA ->
            StreamRouting(StreamVisibility.TICKER, false, true, true, false)

        EventKind.TOOL_STARTED, EventKind.TOOL_PROGRESS, EventKind.TOOL_FINISHED ->
            StreamRouting(StreamVisibility.TICKER, false, true, true, true)

        EventKind.STEP_STARTED, EventKind.STEP_FINISHED ->
            StreamRouting(StreamVisibility.DETAIL, false, false, true, true)

        EventKind.MESSAGE_FINAL ->
            StreamRouting(StreamVisibility.STREAM, true, true, true, true)

        EventKind.FINAL_ANSWER -> {
            val fromSynthesizer = phase == CognitionPhase.SYNTHESIZE
            StreamRouting(
                visibility = if (fromSynthesizer) StreamVisibility.STREAM else StreamVisibility.DETAIL,
                toMain = fromSynthesizer,
                toTicker = true,
                toDetail = true,
                toAudit = true,
            )
        }

        EventKind.ARTIFACT_VERSIONED,
        EventKind.CONFIRM_REQUIRED,
        EventKind.RUN_INTERRUPTED,
        EventKind.RUN_ERROR,
        EventKind.RUN_FINISHED,
        EventKind.BUDGET_WARNING,
            -> StreamRouting(StreamVisibility.STREAM, true, true, true, true)

        EventKind.AUDIT_ONLY ->
            StreamRouting(StreamVisibility.AUDIT_ONLY, false, false, false, true)
    }
}

/** 主流条目：稳定 key（禁用 index） */
sealed interface MainStreamItem {
    val key: String
}

data class UserMessageItem(
    override val key: String,
    val text: String,
    val ts: Long,
) : MainStreamItem

/** 一个任务 = 主流中一个可折叠块；块内按 slot 顺序各一行摘要 */
data class ClusterRunBlock(
    override val key: String,
    val taskId: String,
    val phase: CognitionPhase?,
    val state: ClusterRunState,
    val slotSummaries: List<SlotSummary>,
    val usedTokens: Long = 0,
    val budgetTokens: Long = 0,
    val collapsed: Boolean = false,
) : MainStreamItem {
    val agentCount: Int
        get() = slotSummaries.size

    val doneCount: Int
        get() = slotSummaries.count { it.status == AgentSlotStatus.DONE }
}

data class SlotSummary(
    val slotId: String,
    val name: String,
    val status: AgentSlotStatus,
    val conclusion: String,
)

data class ArtifactItem(
    override val key: String,
    val artifactId: String,
    val version: Int,
    val fileName: String,
    val producer: String,
    val verified: Boolean,
) : MainStreamItem

/** Synthesizer 产出的最终结果：富文本 + 证据链摘要，失败也进主流 */
data class FinalAnswerItem(
    override val key: String,
    val taskId: String,
    val markdown: String,
    val evidenceCount: Int,
    val reviewer: String,
    val durationMs: Long,
) : MainStreamItem

data class ConfirmItem(
    override val key: String,
    val nonce: String,
    val title: String,
    val detail: String,
    val slotId: String?,
) : MainStreamItem

data class SystemItem(
    override val key: String,
    val kind: EventKind,
    val text: String,
    val slotId: String?,
    val recoverable: Boolean,
) : MainStreamItem

/**
 * 主流归约器：只接收 route().toMain 的事件，其余原样丢弃（MainStreamRejectsDelta 契约）。
 * MESSAGE_FINAL 只更新所属块内该 slot 的一行摘要，不单独成条。
 */
object MainStreamReducer {
    fun runBlockKey(taskId: String): String = "run:$taskId"

    fun finalKey(taskId: String, seq: Long): String = "final:$taskId:$seq"

    fun artifactKey(artifactId: String, version: Int): String = "artifact:$artifactId:$version"

    fun confirmKey(nonce: String): String = "confirm:$nonce"

    fun systemKey(kind: EventKind, taskId: String, seq: Long): String =
        "system:${kind.name.lowercase()}:$taskId:$seq"

    fun firstSentence(text: String, maxLen: Int = 80): String {
        val flat = text.trim().replace('\n', ' ')
        if (flat.isEmpty()) return ""
        val end = flat.indexOfFirst { it == '。' || it == '！' || it == '？' || it == ';' }
        val sentence = if (end >= 0) flat.substring(0, end + 1) else flat
        return if (sentence.length <= maxLen) sentence else sentence.substring(0, maxLen) + "…"
    }

    fun reduce(
        items: List<MainStreamItem>,
        event: ClusterStreamEvent,
        slots: List<AgentSlot> = emptyList(),
    ): List<MainStreamItem> {
        val routing = ClusterStreamRouter.route(event.kind, event.phase)
        if (!routing.toMain) return items

        val blockKey = runBlockKey(event.taskId)
        val index = items.indexOfFirst { it.key == blockKey }
        val explicitState = event.meta[ClusterStreamEvent.META_STATE]?.let { runState(it) }

        // 新块用事件给出的状态（缺省 RUNNING）；已有块只在事件显式带状态时才改状态，
        // phase 传 null 表示保持已有块的相位不变。
        fun upsertBlock(
            phase: CognitionPhase?,
            usedTokens: Long,
            mutate: (ClusterRunBlock) -> ClusterRunBlock = { it },
        ): List<MainStreamItem> {
            val existing = items.getOrNull(index) as? ClusterRunBlock
            val base = existing ?: ClusterRunBlock(
                key = blockKey,
                taskId = event.taskId,
                phase = phase,
                state = explicitState ?: ClusterRunState.RUNNING,
                slotSummaries = slots.map { SlotSummary(it.id, it.displayName, it.status, "") },
                budgetTokens = event.meta[BUDGET_TOKENS]?.toLongOrNull() ?: 0L,
            )
            val updated = mutate(
                base.copy(
                    phase = phase ?: base.phase,
                    state = explicitState ?: base.state,
                    usedTokens = if (usedTokens > 0) usedTokens else base.usedTokens,
                ),
            )
            return if (existing == null) items + updated else items.toMutableList().also { it[index] = updated }
        }

        return when (event.kind) {
            EventKind.RUN_STARTED, EventKind.PHASE_CHANGED ->
                upsertBlock(event.phase, event.usage?.billedTokens() ?: 0L)

            EventKind.MESSAGE_FINAL -> {
                val slotId = event.slotId ?: return items
                // slot 级结论不改变任务相位（它可能诞生在 EXECUTE / VERIFY 任一相位）
                upsertBlock(null, 0L) { block ->
                    val summaryIndex = block.slotSummaries.indexOfFirst { it.slotId == slotId }
                    if (summaryIndex < 0) {
                        block
                    } else {
                        block.copy(
                            slotSummaries = block.slotSummaries.toMutableList().also {
                                it[summaryIndex] = it[summaryIndex].copy(conclusion = firstSentence(event.text))
                            },
                        )
                    }
                }
            }

            EventKind.FINAL_ANSWER -> {
                val answer = FinalAnswerItem(
                    key = finalKey(event.taskId, event.seq),
                    taskId = event.taskId,
                    markdown = event.text,
                    evidenceCount = event.meta[ClusterStreamEvent.META_EVIDENCE_COUNT]?.toIntOrNull() ?: 0,
                    reviewer = event.meta[ClusterStreamEvent.META_REVIEWER] ?: "",
                    durationMs = event.meta[ClusterStreamEvent.META_DURATION_MS]?.toLongOrNull() ?: 0L,
                )
                upsertBlock(event.phase, event.usage?.billedTokens() ?: 0L) + answer
            }

            EventKind.ARTIFACT_VERSIONED -> {
                val artifactId = event.meta[ClusterStreamEvent.META_ARTIFACT_ID] ?: return items
                val version = event.meta[ClusterStreamEvent.META_VERSION]?.toIntOrNull() ?: 0
                val item = ArtifactItem(
                    key = artifactKey(artifactId, version),
                    artifactId = artifactId,
                    version = version,
                    fileName = event.meta[ClusterStreamEvent.META_FILE] ?: event.text,
                    producer = event.meta[ClusterStreamEvent.META_PRODUCER] ?: "",
                    verified = event.meta[ClusterStreamEvent.META_VERIFIED] == ClusterStreamEvent.META_TRUE,
                )
                val at = items.indexOfFirst { it.key == item.key }
                if (at < 0) items + item else items.toMutableList().also { it[at] = item }
            }

            EventKind.CONFIRM_REQUIRED, EventKind.RUN_INTERRUPTED -> {
                val nonce = event.meta[ClusterStreamEvent.META_NONCE] ?: return items
                val item = ConfirmItem(
                    key = confirmKey(nonce),
                    nonce = nonce,
                    title = event.meta[ClusterStreamEvent.META_TITLE] ?: event.text,
                    detail = event.meta[ClusterStreamEvent.META_DETAIL] ?: "",
                    slotId = event.slotId,
                )
                val at = items.indexOfFirst { it.key == item.key }
                if (at < 0) items + item else items.toMutableList().also { it[at] = item }
            }

            EventKind.RUN_ERROR, EventKind.RUN_FINISHED, EventKind.BUDGET_WARNING -> {
                val item = SystemItem(
                    key = systemKey(event.kind, event.taskId, event.seq),
                    kind = event.kind,
                    text = event.text,
                    slotId = event.slotId,
                    recoverable = event.meta[ClusterStreamEvent.META_RECOVERABLE] != "false",
                )
                val finished = event.kind == EventKind.RUN_FINISHED
                val base = if (finished) {
                    upsertBlock(event.phase, event.usage?.billedTokens() ?: 0L) { block ->
                        block.copy(state = explicitState ?: ClusterRunState.COMPLETED)
                    }
                } else {
                    items
                }
                base + item
            }

            else -> items
        }
    }

    private const val BUDGET_TOKENS = "budgetTokens"

    private fun runState(name: String): ClusterRunState? = ClusterRunState.entries.firstOrNull { it.name == name }
}
