package com.arox.agent.cluster.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 集群黑板：receiptId 幂等、CAS 语义、串行合并队列、容量与恢复（每条判据配反向用例）。 */
class ClusterBlackboardTest {

    private var now = 1_000L
    private val clock: () -> Long = { now += 10L; now }

    @Test
    fun `发布后可读且回执带版本号`() = runTest {
        val board = ClusterBlackboard(clock = clock)
        val receipt = board.publish("r1", "fact.alpha", "done", "slot-a")
        assertTrue(receipt.accepted)
        assertEquals(1L, receipt.version)
        val entry = board.read("fact.alpha")
        assertEquals("done", entry?.value)
        assertEquals(1L, entry?.version)
        assertEquals("slot-a", entry?.writer)
        assertEquals(1L, board.version())
    }

    @Test
    fun `同一 receiptId 重复提交返回首次回执且版本不动`() = runTest {
        val board = ClusterBlackboard(clock = clock)
        val first = board.publish("r1", "fact.alpha", "v1", "slot-a")
        val second = board.publish("r1", "fact.alpha", "v2-ignored", "slot-b")
        assertEquals(first, second)
        assertEquals(1L, board.version())
        assertEquals("v1", board.read("fact.alpha")?.value)
        assertEquals("slot-a", board.read("fact.alpha")?.writer)
    }

    @Test
    fun `反向：不同 receiptId 会升版本并替换旧值`() = runTest {
        val board = ClusterBlackboard(clock = clock)
        board.publish("r1", "fact.alpha", "v1", "slot-a")
        val second = board.publish("r2", "fact.alpha", "v2", "slot-b")
        assertEquals(2L, second.version)
        assertEquals("v2", board.read("fact.alpha")?.value)
        assertEquals(2L, board.version())
    }

    @Test
    fun `CAS 期望版本未命中即拒写且条目原样`() = runTest {
        val board = ClusterBlackboard(clock = clock)
        board.publish("r1", "fact.alpha", "v1", "slot-a")
        val outcome = board.compareAndSwap("r2", "fact.alpha", expectedVersion = 9L, value = "v2", writer = "slot-b")
        assertFalse(outcome.applied)
        assertTrue(outcome.reason.startsWith("version_mismatch"))
        assertEquals(1L, outcome.entry?.version)
        assertEquals("v1", board.read("fact.alpha")?.value)
        assertEquals(1L, board.version())
    }

    @Test
    fun `CAS 期望版本命中才写入并升版本`() = runTest {
        val board = ClusterBlackboard(clock = clock)
        board.publish("r1", "fact.alpha", "v1", "slot-a")
        val outcome = board.compareAndSwap("r2", "fact.alpha", expectedVersion = 1L, value = "v2", writer = "slot-b")
        assertTrue(outcome.applied)
        assertEquals(2L, outcome.entry?.version)
        assertEquals("v2", board.read("fact.alpha")?.value)
    }

    @Test
    fun `CAS 对不存在的 key 拒写`() = runTest {
        val board = ClusterBlackboard(clock = clock)
        val outcome = board.compareAndSwap("r1", "fact.missing", expectedVersion = 0L, value = "v", writer = "slot-a")
        assertFalse(outcome.applied)
        assertNull(outcome.entry)
        assertNull(board.read("fact.missing"))
    }

    @Test
    fun `CAS 同一 receiptId 重复提交返回首次结果`() = runTest {
        val board = ClusterBlackboard(clock = clock)
        board.publish("r1", "fact.alpha", "v1", "slot-a")
        val first = board.compareAndSwap("r2", "fact.alpha", 1L, "v2", "slot-b")
        val replay = board.compareAndSwap("r2", "fact.alpha", 2L, "v3", "slot-c")
        assertEquals(first, replay)
        assertEquals("v2", board.read("fact.alpha")?.value)
        assertEquals(2L, board.version())
    }

    @Test
    fun `反向：超长值与非法键被拒且不落任何内容`() = runTest {
        val board = ClusterBlackboard(maxValueLength = 8, clock = clock)
        val tooLong = board.publish("r1", "fact.alpha", "123456789", "slot-a")
        assertFalse(tooLong.accepted)
        assertEquals("value_too_long", tooLong.reason)
        val badKey = board.publish("r2", "bad key!", "v", "slot-a")
        assertFalse(badKey.accepted)
        assertEquals("key_invalid", badKey.reason)
        val blankKey = board.publish("r3", " ", "v", "slot-a")
        assertFalse(blankKey.accepted)
        assertEquals("key_required", blankKey.reason)
        assertTrue(board.snapshot().isEmpty())
        assertEquals(0L, board.version())
    }

    @Test
    fun `被拒写的回执同样幂等`() = runTest {
        val board = ClusterBlackboard(maxValueLength = 4, clock = clock)
        val first = board.publish("r1", "fact.alpha", "toolongvalue", "slot-a")
        val second = board.publish("r1", "fact.alpha", "ok", "slot-a")
        assertEquals(first, second)
        assertEquals("value_too_long", second.reason)
        assertNull(board.read("fact.alpha"))
    }

    @Test
    fun `空 writer 记为 unknown，空 receiptId 不缓存`() = runTest {
        val board = ClusterBlackboard(clock = clock)
        val blankReceipt = board.publish("", "fact.alpha", "v1", "")
        assertTrue(blankReceipt.accepted)
        assertEquals("unknown", board.read("fact.alpha")?.writer)
        val again = board.publish("", "fact.alpha", "v2", "")
        assertTrue(again.accepted)
        assertEquals(2L, again.version)
    }

    @Test
    fun `容量满时拒绝新键，已有键仍可更新且不淘汰旧条目`() = runTest {
        val board = ClusterBlackboard(maxEntries = 2, clock = clock)
        board.publish("r1", "fact.a", "1", "w")
        board.publish("r2", "fact.b", "2", "w")
        val third = board.publish("r3", "fact.c", "3", "w")
        assertFalse(third.accepted)
        assertEquals("blackboard_full", third.reason)
        // 拒收回执的 version 是该键条目的版本：新键不存在即 0，不是全局版本
        assertEquals(0L, third.version)
        assertEquals(2, board.snapshot().size)
        assertEquals("1", board.read("fact.a")?.value)
        // 容量只拦新键：已有键照常更新，新值移到写入序末尾
        val update = board.publish("r4", "fact.a", "1b", "w")
        assertTrue(update.accepted)
        assertEquals(3L, update.version)
        assertEquals(2, board.snapshot().size)
        assertEquals("fact.a", board.snapshot().last().key)
        assertEquals("1b", board.snapshot().last().value)
    }

    @Test
    fun `同一 receiptId 并发提交只落一条版本`() = runTest {
        val board = ClusterBlackboard(clock = clock)
        val results = (1..64).map { index ->
            async(Dispatchers.Default) { board.publish("shared", "fact.alpha", "v$index", "slot") }
        }.awaitAll()
        assertTrue(results.all { it.accepted })
        assertEquals(1, results.map { it.version }.toSet().size)
        assertEquals(1L, results.first().version)
        assertEquals(1L, board.version())
        assertEquals(1, board.snapshot().size)
    }

    @Test
    fun `JSON 往返保留条目与版本，损坏输入不被静默清空`() = runTest {
        val board = ClusterBlackboard(clock = clock)
        board.publish("r1", "fact.a", "1", "w")
        board.publish("r2", "fact.b", "2", "w")
        val json = board.toJson()
        val restored = ClusterBlackboard(clock = clock)
        assertTrue(restored.restore(json))
        assertEquals(board.snapshot(), restored.snapshot())
        assertEquals(2L, restored.version())
        val next = restored.publish("r3", "fact.c", "3", "w")
        assertEquals(3L, next.version)
        assertFalse(restored.restore("{not json"))
        assertEquals("1", restored.read("fact.a")?.value)
        assertEquals(3L, restored.version())
    }
}
