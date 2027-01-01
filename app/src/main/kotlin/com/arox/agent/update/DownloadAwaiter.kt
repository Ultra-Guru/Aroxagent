package com.arox.agent.update

import android.app.DownloadManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * ═══ 下载轮询的终点判定（纯逻辑，JVM 可测）═══
 *
 * 增量 / 热更两个引擎此前各自写了一个 `while (isActive) { statusOf(); delay() }`：
 * DownloadManager 的记录丢失（[statusOf] 返回 0）或下载长期暂停时轮询永不结束——
 * 两个引擎都跑在应用级 scope（永不取消）里，`isRunning` 会被永久占用。本类把
 * 终点收口：
 * - [DownloadManager.STATUS_SUCCESSFUL] → [Outcome.Completed]；
 * - [DownloadManager.STATUS_FAILED] → [Outcome.Failed]；
 * - 记录连续 [LOST_POLLS] 次查不到 → Failed（记录丢失 / 被系统清理）；
 * - [stallTimeoutMs] 内已下载字节数没有变化 → Failed（停滞：暂停 / 断网）。
 *
 * PAUSED 本身不算失败——网络抖动时 DownloadManager 自动暂停/恢复，只要字节还在
 * 变化就继续等。协程取消原样上抛（调用方 scope 取消 = 流程终止，不折叠成失败态）。
 */
internal class DownloadAwaiter(
    private val statusOf: (Long) -> Int,
    private val progressOf: (Long) -> Pair<Int, Long>,
    private val pollIntervalMs: Long = POLL_INTERVAL_MS,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    sealed class Outcome {
        object Completed : Outcome()
        /** [detail] 说明是 DownloadManager 报失败、记录丢失还是停滞（带下载 id）。 */
        data class Failed(val detail: String) : Outcome()
    }

    suspend fun await(
        id: Long,
        stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
        onTick: (percent: Int, bytes: Long) -> Unit
    ): Outcome {
        var lastBytes = -1L
        var lastProgressAt = nowMs()
        var lostPolls = 0
        while (currentCoroutineContext().isActive) {
            val status = statusOf(id)
            if (status == DownloadManager.STATUS_SUCCESSFUL) return Outcome.Completed
            if (status == DownloadManager.STATUS_FAILED) return Outcome.Failed("download id=$id failed")
            if (status == 0) {
                lostPolls++
                if (lostPolls >= LOST_POLLS) {
                    return Outcome.Failed("download id=$id lost (no DownloadManager record after $lostPolls polls)")
                }
            } else {
                lostPolls = 0
            }
            val (percent, bytes) = progressOf(id)
            onTick(percent, bytes)
            val now = nowMs()
            if (bytes != lastBytes) {
                // 字节有任何变化（含断点续传回落）都算推进
                lastBytes = bytes
                lastProgressAt = now
            } else if (now - lastProgressAt >= stallTimeoutMs) {
                return Outcome.Failed(
                    "download id=$id stalled (status=$status, no progress for ${now - lastProgressAt} ms, bytes=$bytes)"
                )
            }
            delay(pollIntervalMs)
        }
        return Outcome.Failed("download id=$id await cancelled")
    }

    internal companion object {
        const val POLL_INTERVAL_MS = 600L

        /** 无进度上限：15 分钟（大包慢网只要字节在变化就不算停滞）。 */
        const val DEFAULT_STALL_TIMEOUT_MS = 15L * 60 * 1000

        /** 连续查不到记录的轮数才判丢失（入队后行可见有延迟）。 */
        const val LOST_POLLS = 5
    }
}
