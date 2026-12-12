package com.apex.agent.cluster.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * 审计日志：五字段信封、journal_seq 单调、写失败即 BLOCKED_AUDIT 且粘滞；
 * 反向：取消异常原样上抛，不算写失败，也不阻断日志。
 */
class ClusterAuditJournalTest {

    private var now = 1_000L
    private val clock: () -> Long = { now += 5L; now }

    private class RecordingSink : AuditSink {
        val lines = ArrayList<String>()
        var attempts = 0
        var fail = false
        var throwIo = false
        var throwCancel = false

        override suspend fun append(line: String): Boolean {
            attempts += 1
            if (throwCancel) throw CancellationException("user cancelled")
            if (throwIo) throw IOException("disk full")
            lines += line
            return !fail
        }
    }

    private suspend fun recordsCancellation(journal: ClusterAuditJournal): Boolean =
        try {
            journal.record("run-1", "trace-1", "span-1", null, "dispatch", "task-1", "policy-v1")
            false
        } catch (e: CancellationException) {
            true
        }

    @Test
    fun `信封五字段齐全且 journal_seq 单调`() = runTest {
        val sink = RecordingSink()
        val journal = ClusterAuditJournal(sink, clock)
        val first = journal.record(
            runId = "run-1",
            traceId = "trace-1",
            spanId = "span-1",
            consentId = "consent-1",
            action = "dispatch",
            taskId = "task-1",
            policyVersion = "policy-v1",
            slotId = "slot-a",
            toolId = "Read",
            argsDigest = "d1",
            decision = "allow",
            nonce = "n1",
        )
        val second = journal.record("run-1", "trace-2", "span-2", null, "gate", "task-1", "policy-v1")
        assertTrue(first is AuditOutcome.Recorded)
        assertTrue(second is AuditOutcome.Recorded)
        val envelope = (first as AuditOutcome.Recorded).envelope
        assertEquals("run-1", envelope.runId)
        assertEquals("trace-1", envelope.traceId)
        assertEquals("span-1", envelope.spanId)
        assertEquals("consent-1", envelope.consentId)
        assertEquals(1L, envelope.journalSeq)
        assertEquals(1L, envelope.event.seq)
        assertEquals("dispatch", envelope.event.action)
        assertEquals("trace-1", envelope.event.correlationId)
        assertEquals("slot-a", envelope.event.slotId)
        assertEquals("Read", envelope.event.toolId)
        assertEquals("d1", envelope.event.argsDigest)
        assertEquals("allow", envelope.event.decision)
        assertEquals("n1", envelope.event.nonce)
        assertEquals(1_005L, envelope.event.at)
        val next = (second as AuditOutcome.Recorded).envelope
        assertEquals(2L, next.journalSeq)
        assertEquals(2L, next.event.seq)
        assertNull(next.consentId)
        assertEquals(1_010L, next.event.at)
        assertEquals(2, sink.lines.size)
        assertFalse(journal.isBlocked)
    }

    @Test
    fun `并发记录的 journal_seq 不重不漏`() = runTest {
        val sink = RecordingSink()
        val journal = ClusterAuditJournal(sink, clock)
        val outcomes = (1..100).map { index ->
            async(Dispatchers.Default) {
                journal.record("run-1", "trace-$index", "span-$index", null, "dispatch", "task-1", "policy-v1")
            }
        }.awaitAll()
        val seqs = outcomes.map { (it as AuditOutcome.Recorded).envelope.journalSeq }
        assertEquals((1L..100L).toList(), seqs.sorted())
        assertEquals(100, sink.lines.size)
        assertEquals(100L, seqs.max())
    }

    @Test
    fun `写失败即 BLOCKED_AUDIT 且粘滞，不静默恢复`() = runTest {
        val sink = RecordingSink()
        val journal = ClusterAuditJournal(sink, clock)
        sink.fail = true
        val first = journal.record("run-1", "trace-1", "span-1", null, "dispatch", "task-1", "policy-v1")
        assertTrue(first is AuditOutcome.Blocked)
        assertEquals(ClusterAuditJournal.REASON_WRITE_FAILED, (first as AuditOutcome.Blocked).reason)
        assertTrue(journal.isBlocked)
        assertEquals(ClusterAuditJournal.REASON_WRITE_FAILED, journal.blockedReason)
        // 反向：底层恢复可写之后，本 run 的审计日志仍然阻断
        sink.fail = false
        val second = journal.record("run-1", "trace-2", "span-2", null, "gate", "task-1", "policy-v1")
        assertTrue(second is AuditOutcome.Blocked)
        assertEquals("阻断后不再触达落点", 1, sink.attempts)
    }

    @Test
    fun `写抛 IO 异常同样阻断，失败的序号不前进`() = runTest {
        val sink = RecordingSink()
        val journal = ClusterAuditJournal(sink, clock)
        sink.throwIo = true
        assertTrue(journal.record("run-1", "trace-1", "span-1", null, "dispatch", "task-1", "policy-v1") is AuditOutcome.Blocked)
        assertTrue(journal.isBlocked)
        assertTrue(sink.lines.isEmpty())
        journal.reset()
        sink.throwIo = false
        val afterReset = journal.record("run-2", "trace-2", "span-2", null, "dispatch", "task-2", "policy-v1")
        assertEquals(1L, (afterReset as AuditOutcome.Recorded).envelope.journalSeq)
    }

    @Test
    fun `反向：取消异常原样上抛，不算写失败也不阻断`() = runTest {
        val sink = RecordingSink()
        val journal = ClusterAuditJournal(sink, clock)
        sink.throwCancel = true
        assertTrue(recordsCancellation(journal))
        assertFalse(journal.isBlocked)
        assertNull(journal.blockedReason)
        sink.throwCancel = false
        val after = journal.record("run-1", "trace-1", "span-1", null, "dispatch", "task-1", "policy-v1")
        assertEquals(1L, (after as AuditOutcome.Recorded).envelope.journalSeq)
    }

    @Test
    fun `reset 只为开启新 run：阻断解除且序号归零`() = runTest {
        val sink = RecordingSink()
        val journal = ClusterAuditJournal(sink, clock)
        journal.record("run-1", "trace-1", "span-1", null, "dispatch", "task-1", "policy-v1")
        journal.record("run-1", "trace-2", "span-2", null, "gate", "task-1", "policy-v1")
        journal.reset()
        assertFalse(journal.isBlocked)
        assertNull(journal.blockedReason)
        val fresh = journal.record("run-2", "trace-3", "span-3", null, "dispatch", "task-2", "policy-v1")
        assertEquals(1L, (fresh as AuditOutcome.Recorded).envelope.journalSeq)
    }

    @Test
    fun `落盘行可解析回同一信封`() = runTest {
        val sink = RecordingSink()
        val journal = ClusterAuditJournal(sink, clock)
        val outcome = journal.record(
            runId = "run-1",
            traceId = "trace-1",
            spanId = "span-1",
            consentId = "consent-1",
            action = "dispatch",
            taskId = "task-1",
            policyVersion = "policy-v1",
            nonce = "n1",
        )
        val decoded = ClusterJson.json.decodeFromString(AuditEnvelope.serializer(), sink.lines.single())
        assertEquals((outcome as AuditOutcome.Recorded).envelope, decoded)
    }
}
