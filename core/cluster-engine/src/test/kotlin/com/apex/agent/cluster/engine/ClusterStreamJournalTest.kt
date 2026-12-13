package com.apex.agent.cluster.engine

import com.apex.agent.cluster.stream.ClusterStreamEvent
import com.apex.agent.cluster.model.ClusterUsage
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.EventKind
import com.apex.agent.cluster.model.StreamVisibility
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 事件日志：seq 单调、游标 fail-closed、订阅不丢不重、回放级别脱敏、JSONL 导入导出。 */
class ClusterStreamJournalTest {

    private var now = 5_000L
    private val clock: () -> Long = { now += 25L; now }

    private fun event(
        text: String = "text",
        slotId: String? = "slot-a",
        kind: EventKind = EventKind.TOOL_STARTED,
        phase: CognitionPhase? = null,
        meta: Map<String, String> = emptyMap(),
        ts: Long = 0L,
    ): ClusterStreamEvent = ClusterStreamEvent(
        seq = 0L,
        taskId = "task-1",
        runId = "run-1",
        kind = kind,
        visibility = StreamVisibility.TICKER,
        ts = ts,
        correlationId = "corr-1",
        slotId = slotId,
        text = text,
        toolId = "Read",
        phase = phase,
        meta = meta,
    )

    private suspend fun rejectsCursor(journal: ClusterStreamJournal, cursor: Long): Boolean =
        try {
            journal.replay(cursor)
            false
        } catch (e: IllegalArgumentException) {
            true
        }

    @Test
    fun `seq 全局单调且缺时间戳时由日志补齐`() = runTest {
        val journal = ClusterStreamJournal(clock = clock)
        val first = journal.emit(event("a"))
        val second = journal.emit(event("b", ts = 42L))
        val third = journal.emit(event("c"))
        assertEquals(listOf(1L, 2L, 3L), listOf(first.seq, second.seq, third.seq))
        // 时钟每走一步 +25：缺时间戳的 a、c 由日志补，显式的 42 原样保留
        assertEquals(5_025L, first.ts)
        assertEquals(5_050L, third.ts)
        assertEquals(42L, second.ts)
        assertEquals(3L, journal.latestSeq)
        assertEquals(3, journal.size())
    }

    @Test
    fun `重放游标之后的事件，limit 截断带标记`() = runTest {
        val journal = ClusterStreamJournal(clock = clock)
        for (index in 1..5) journal.emit(event("e$index"))
        val all = journal.replay(0L)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), all.events.map { it.seq })
        assertFalse(all.truncated)
        assertEquals(5L, all.latestSeq)
        val tail = journal.replay(2L)
        assertEquals(listOf(3L, 4L, 5L), tail.events.map { it.seq })
        assertFalse(tail.truncated)
        val paged = journal.replay(0L, limit = 2)
        assertEquals(2, paged.events.size)
        assertTrue(paged.truncated)
        assertEquals(5L, paged.latestSeq)
        assertEquals(1, journal.replay(0L, limit = 0).events.size)
    }

    @Test
    fun `反向：坏游标与越界游标拒读，不静默从头补`() = runTest {
        val journal = ClusterStreamJournal(clock = clock)
        for (index in 1..3) journal.emit(event("e$index"))
        assertTrue(rejectsCursor(journal, -1L))
        assertTrue(rejectsCursor(journal, 4L))
        assertTrue(rejectsCursor(journal, Long.MAX_VALUE))
        assertNull(journal.replayFrom("abc"))
        assertNull(journal.replayFrom("99"))
        assertNull(journal.replayFrom(""))
        assertNull(journal.replayFrom("1.5"))
        assertEquals(3, journal.replayFrom(" 0 ")?.events?.size)
        assertEquals(2, journal.replayFrom("1")?.events?.size)
    }

    @Test
    fun `反向：指向已淘汰历史的游标拒读，紧邻淘汰边界可读`() = runTest {
        val journal = ClusterStreamJournal(capacity = 3, clock = clock)
        for (index in 1..5) journal.emit(event("e$index"))
        assertEquals(3, journal.size())
        assertTrue(rejectsCursor(journal, 1L))
        assertTrue(rejectsCursor(journal, 0L))
        val oldest = journal.replay(2L)
        assertEquals(listOf(3L, 4L, 5L), oldest.events.map { it.seq })
        assertTrue(journal.replay(5L).events.isEmpty())
    }

    @Test
    fun `导出按回放级别脱敏，CONTENT 永不导出`() = runTest {
        val journal = ClusterStreamJournal(clock = clock)
        journal.emit(event(text = "secret text", meta = mapOf("file" to "a.kt")))
        val structure = decode(journal.exportJsonl(ClusterReplayLevel.STRUCTURE))
        assertEquals("", structure.text)
        assertEquals(mapOf("file" to ""), structure.meta)
        assertEquals(1L, structure.seq)
        assertEquals(EventKind.TOOL_STARTED, structure.kind)
        assertEquals("slot-a", structure.slotId)
        val parameters = decode(journal.exportJsonl(ClusterReplayLevel.PARAMETERS))
        assertEquals("", parameters.text)
        assertEquals(mapOf("file" to "a.kt"), parameters.meta)
        assertNull(journal.exportJsonl(ClusterReplayLevel.CONTENT))
        assertFalse(ClusterReplay.exportable(ClusterReplayLevel.CONTENT))
        assertTrue(ClusterReplay.exportable(ClusterReplayLevel.STRUCTURE))
        assertTrue(ClusterReplay.exportable(ClusterReplayLevel.PARAMETERS))
    }

    @Test
    fun `STRUCTURE 投影清空用量，PARAMETERS 保留用量与参数摘要`() {
        val source = event(
            text = "hello",
            meta = mapOf("k" to "v"),
            kind = EventKind.TOKEN_DELTA,
        ).copy(usage = ClusterUsage(promptTokens = 10L, completionTokens = 5L, totalTokens = 15L), argsDigest = "abcd1234")
        val structure = ClusterReplay.project(source, ClusterReplayLevel.STRUCTURE)
        assertNull(structure.usage)
        assertEquals("abcd1234", structure.argsDigest)
        assertEquals(source.seq, structure.seq)
        assertEquals(source.kind, structure.kind)
        assertEquals("", structure.text)
        assertEquals(mapOf("k" to ""), structure.meta)
        val parameters = ClusterReplay.project(source, ClusterReplayLevel.PARAMETERS)
        assertEquals(15L, parameters.usage?.totalTokens)
        assertEquals("", parameters.text)
        assertEquals(mapOf("k" to "v"), parameters.meta)
        assertTrue(ClusterReplay.project(source, ClusterReplayLevel.CONTENT) === source)
    }

    @Test
    fun `JSONL 导入读回并接续 seq，损坏行以负数告知`() = runTest {
        val source = ClusterStreamJournal(clock = clock)
        for (index in 1..3) source.emit(event("e$index"))
        val text = source.exportJsonl(ClusterReplayLevel.PARAMETERS)
        assertNotNull(text)
        val target = ClusterStreamJournal(clock = clock)
        assertEquals(3, target.importJsonl(text!!))
        assertEquals(3L, target.latestSeq)
        assertEquals(4L, target.emit(event("e4")).seq)
        assertEquals(4, target.size())
        val dirty = target.exportJsonl(ClusterReplayLevel.STRUCTURE)!! + "\n{not json"
        val broken = ClusterStreamJournal(clock = clock)
        assertEquals(-1, broken.importJsonl(dirty))
        assertEquals(4, broken.size())
        assertEquals(4L, broken.latestSeq)
        assertEquals(0, broken.importJsonl(""))
        assertEquals(0L, broken.latestSeq)
    }

    @Test
    fun `订阅不丢不重：先回放已有事件再接收新事件`() = runTest {
        val journal = ClusterStreamJournal(clock = clock)
        journal.emit(event("e1"))
        val seen = ArrayList<Long>()
        val collector = backgroundScope.launch { journal.events().collect { seen += it.seq } }
        settle()
        assertEquals(listOf(1L), seen)
        journal.emit(event("e2"))
        journal.emit(event("e3"))
        settle()
        assertEquals(listOf(1L, 2L, 3L), seen)
        assertEquals(3, seen.toSet().size)
        collector.cancel()
        journal.emit(event("e4"))
        settle()
        assertEquals("取消订阅后不再推送", 3, seen.size)
    }

    @Test
    fun `路由：增量类事件不进主流，非综合器的 FINAL_ANSWER 降级为详情`() {
        assertFalse(ClusterReplay.routing(event(kind = EventKind.TOKEN_DELTA)).toMain)
        assertFalse(ClusterReplay.routing(event(kind = EventKind.REASONING_DELTA)).toMain)
        assertFalse(ClusterReplay.routing(event(kind = EventKind.TOOL_PROGRESS)).toMain)
        assertTrue(ClusterReplay.routing(event(kind = EventKind.PHASE_CHANGED)).toMain)
        val fromWorker = event(kind = EventKind.FINAL_ANSWER, phase = CognitionPhase.EXECUTE)
        assertEquals(StreamVisibility.DETAIL, ClusterReplay.visibilityOf(fromWorker))
        assertFalse(ClusterReplay.routing(fromWorker).toMain)
        val fromSynthesizer = event(kind = EventKind.FINAL_ANSWER, phase = CognitionPhase.SYNTHESIZE)
        assertEquals(StreamVisibility.STREAM, ClusterReplay.visibilityOf(fromSynthesizer))
        assertTrue(ClusterReplay.routing(fromSynthesizer).toMain)
    }

    private fun decode(jsonl: String?): ClusterStreamEvent {
        assertNotNull(jsonl)
        val lines = jsonl!!.lines().filter { it.isNotBlank() }
        assertEquals(1, lines.size)
        return ClusterJson.json.decodeFromString(ClusterStreamEvent.serializer(), lines.single())
    }

    /** 让已入队的协程跑完（flow 内部可能多一跳调度） */
    private fun TestScope.settle() {
        runCurrent()
        runCurrent()
    }
}
