package com.apex.agent.cluster.engine

import com.apex.agent.cluster.model.ClusterAuditEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/**
 * 审计信封 5 字段：run_id / trace_id / span_id / consent_id / journal_seq
 * （journalSeq 与 event.seq 同值，审计事件序号在集群内全局单调）。
 */
@Serializable
data class AuditEnvelope(
    val runId: String,
    val traceId: String,
    val spanId: String,
    val consentId: String? = null,
    val journalSeq: Long,
    val event: ClusterAuditEvent,
)

/** 审计落点：写成功返回 true；抛异常或返回 false 都算写失败 */
fun interface AuditSink {
    suspend fun append(line: String): Boolean
}

sealed interface AuditOutcome {
    data class Recorded(val envelope: AuditEnvelope) : AuditOutcome

    /** 写失败 → BLOCKED_AUDIT：结果不可信，且本日志此后拒绝再写（不静默恢复） */
    data class Blocked(val reason: String) : AuditOutcome
}

/**
 * 审计日志：覆盖全部决策与工具调用；写审计失败即 BLOCKED_AUDIT（方案 §9）。
 *
 * fail-closed 语义：一次写失败后 [isBlocked] 恒真、后续写入全部返回 [AuditOutcome.Blocked]，
 * 直到显式 [reset]（仅用于开启新 run）。取消异常原样上抛，不被当成「写失败」。
 * 写入经同一把 [mutex] 串行，journal_seq 才能严格单调且不重复。
 */
class ClusterAuditJournal(
    private val sink: AuditSink,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private var seq = 0L

    @Volatile
    private var tainted: String? = null

    val isBlocked: Boolean
        get() = tainted != null

    val blockedReason: String?
        get() = tainted

    suspend fun record(
        runId: String,
        traceId: String,
        spanId: String,
        consentId: String?,
        action: String,
        taskId: String,
        policyVersion: String,
        slotId: String? = null,
        toolId: String? = null,
        argsDigest: String = "",
        decision: String = "",
        nonce: String? = null,
    ): AuditOutcome = mutex.withLock {
        tainted?.let { return AuditOutcome.Blocked(it) }
        val journalSeq = seq + 1L
        val envelope = AuditEnvelope(
            runId = runId,
            traceId = traceId,
            spanId = spanId,
            consentId = consentId,
            journalSeq = journalSeq,
            event = ClusterAuditEvent(
                seq = journalSeq,
                correlationId = traceId,
                taskId = taskId,
                action = action,
                policyVersion = policyVersion,
                at = clock(),
                slotId = slotId,
                toolId = toolId,
                argsDigest = argsDigest,
                decision = decision,
                nonce = nonce,
            ),
        )
        val line = ClusterJson.json.encodeToString(AuditEnvelope.serializer(), envelope)
        val written = try {
            sink.append(line)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (written) {
            seq = journalSeq
            AuditOutcome.Recorded(envelope)
        } else {
            tainted = REASON_WRITE_FAILED
            AuditOutcome.Blocked(REASON_WRITE_FAILED)
        }
    }

    /** 解除阻断（只在开启新 run 时调用；同一 run 内不得解除） */
    fun reset() {
        seq = 0L
        tainted = null
    }

    companion object {
        const val REASON_WRITE_FAILED: String = "audit_write_failed"
    }
}
