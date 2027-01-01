package com.arox.agent.update

import android.app.DownloadManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DownloadAwaiter 终点判定契约（纯 JVM；轮询走 runTest 虚拟时间，时钟按轮次推进）。
 * 旧实现（引擎内各自 `while (isActive) { statusOf(); delay() }`）没有停滞 / 记录
 * 丢失终点——这两个场景在旧实现里永远不返回。
 */
class DownloadAwaiterTest {

    /** 按「轮次」脚本化的 DownloadManager：status 按顺序耗尽后停在最后一个值。 */
    private class ScriptedDm(
        statuses: List<Int>,
        private val bytesStart: Long = 0L,
        private val bytesStep: Long = 0L
    ) {
        var polls = 0
        private val statusSeq = statuses.toMutableList()

        val statusOf: (Long) -> Int = {
            polls++
            if (statusSeq.size > 1) statusSeq.removeAt(0) else statusSeq.first()
        }
        val progressOf: (Long) -> Pair<Int, Long> = { 50 to bytesStart + polls * bytesStep }

        /** 与轮询同节拍的时钟：每轮 = 一个 POLL_INTERVAL_MS。 */
        val nowMs: () -> Long = { polls * DownloadAwaiter.POLL_INTERVAL_MS }
    }

    private suspend fun await(dm: ScriptedDm, stall: Long = DownloadAwaiter.DEFAULT_STALL_TIMEOUT_MS): DownloadAwaiter.Outcome =
        DownloadAwaiter(dm.statusOf, dm.progressOf, nowMs = dm.nowMs).await(id = 7L, stallTimeoutMs = stall) { _, _ -> }

    @Test
    fun `STATUS_SUCCESSFUL 终点为 Completed 且每轮回调进度`() = runTest {
        // 3 轮 RUNNING 各回调一次进度；第 4 轮读到 SUCCESSFUL 即终点（不再回调）
        val dm = ScriptedDm(
            listOf(
                DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_RUNNING,
                DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_SUCCESSFUL
            )
        )
        val ticks = mutableListOf<Int>()
        val outcome = DownloadAwaiter(dm.statusOf, dm.progressOf, nowMs = dm.nowMs).await(7L) { percent, _ -> ticks += percent }
        assertEquals(DownloadAwaiter.Outcome.Completed, outcome)
        assertEquals(List(3) { 50 }, ticks)
    }

    @Test
    fun `STATUS_FAILED 立即 Failed 且 detail 带下载 id`() = runTest {
        val outcome = await(ScriptedDm(listOf(DownloadManager.STATUS_FAILED)))
        assertTrue(outcome.toString(), outcome is DownloadAwaiter.Outcome.Failed)
        assertEquals("download id=7 failed", (outcome as DownloadAwaiter.Outcome.Failed).detail)
    }

    @Test
    fun `记录连续查不到才判丢失 短暂查不到后恢复不算`() = runTest {
        val lost = await(ScriptedDm(listOf(0, 0, 0, 0, 0, 0, 0)))
        assertTrue(lost.toString(), (lost as? DownloadAwaiter.Outcome.Failed)?.detail?.contains("lost") == true)
        // 入队后行可见有延迟：前几轮查不到，随后出现并成功 → Completed
        val recovered = await(
            ScriptedDm(listOf(0, 0, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_SUCCESSFUL))
        )
        assertEquals(DownloadAwaiter.Outcome.Completed, recovered)
    }

    @Test
    fun `无变化达到停滞上限判 Failed 字节在推进则一直等到完成`() = runTest {
        val stalled = await(ScriptedDm(listOf(DownloadManager.STATUS_PAUSED), bytesStart = 1000L), stall = 60_000L)
        assertTrue(stalled.toString(), (stalled as? DownloadAwaiter.Outcome.Failed)?.detail?.contains("stalled") == true)
        // 慢网：每轮只推进 1 字节，停滞上限比轮询间隔还短也不该判停滞
        val slow = ScriptedDm(
            List(200) { DownloadManager.STATUS_RUNNING } + DownloadManager.STATUS_SUCCESSFUL,
            bytesStep = 1L
        )
        assertEquals(DownloadAwaiter.Outcome.Completed, await(slow, stall = 1_000L))
    }
}
