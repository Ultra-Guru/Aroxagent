package com.apex.agent.cluster.engine

import com.apex.agent.cluster.stream.ClusterStreamEvent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.CopyOnWriteArrayList

/** 重放页：[events] 是游标之后的一段；[truncated] 表示日志里还有更多未返回 */
data class ReplayPage(
    val events: List<ClusterStreamEvent>,
    val latestSeq: Long,
    val truncated: Boolean,
)

/**
 * 集群事件日志（方案 §6.4 / §9「事件流即重放契约」）：
 * - `seq` 全局单调，由日志统一编号（断线重放锚点）；
 * - 游标不透明且 fail-closed：坏游标、越界游标、指向已被淘汰历史的游标一律拒读，不猜测、不从头补；
 * - 订阅：先登记监听再取快照，快照与实时流之间不丢不重。
 */
class ClusterStreamJournal(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val buffer = ArrayDeque<ClusterStreamEvent>()
    private val listeners = CopyOnWriteArrayList<Channel<ClusterStreamEvent>>()

    @Volatile
    private var lastSeq: Long = 0L

    val latestSeq: Long
        get() = lastSeq

    /** 追加一条事件：重编 seq、补时间戳、落日志并推给订阅者；返回实际落日志的事件 */
    suspend fun emit(event: ClusterStreamEvent): ClusterStreamEvent = mutex.withLock {
        val stored = event.copy(
            seq = lastSeq + 1L,
            ts = if (event.ts > 0L) event.ts else clock(),
        )
        lastSeq = stored.seq
        buffer.addLast(stored)
        while (buffer.size > capacity.coerceAtLeast(1)) buffer.removeFirst()
        for (listener in listeners) listener.trySend(stored)
        stored
    }

    /** 重放 [sinceSeq] 之后的事件（不含）；游标非法即抛 IllegalArgumentException */
    suspend fun replay(sinceSeq: Long, limit: Int = DEFAULT_REPLAY_LIMIT): ReplayPage {
        val window = limit.coerceIn(1, MAX_REPLAY_LIMIT)
        return mutex.withLock {
            checkCursorLocked(sinceSeq)
            val tail = buffer.filter { it.seq > sinceSeq }
            val events = tail.take(window)
            ReplayPage(events, lastSeq, truncated = tail.size > events.size)
        }
    }

    /** 不透明游标的字符串形态；解析不了或越界即 null（fail-closed，不降级为从头重放） */
    suspend fun replayFrom(rawCursor: String, limit: Int = DEFAULT_REPLAY_LIMIT): ReplayPage? {
        val cursor = rawCursor.trim().toLongOrNull() ?: return null
        return try {
            replay(cursor, limit)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** 导出为 JSONL（每行一条事件）；只允许 STRUCTURE / PARAMETERS 级别 */
    suspend fun exportJsonl(level: ClusterReplayLevel = ClusterReplayLevel.STRUCTURE): String? {
        if (!ClusterReplay.exportable(level)) return null
        return mutex.withLock {
            buffer.map { ClusterReplay.line(ClusterReplay.project(it, level)) }.joinToString("\n")
        }
    }

    /**
     * 从 JSONL 原样读回。损坏的行跳过；返回值 = 恢复条数，有损坏行时为
     * `-(损坏行数)`（负值即告知调用方「读回不完整」，不得当成完整恢复）。
     * 读取后 seq 接在最大 seq 之后继续单调。
     */
    suspend fun importJsonl(text: String): Int {
        val lines = ArrayList<ClusterStreamEvent>()
        var broken = 0
        for (raw in text.lineSequence()) {
            if (raw.isBlank()) continue
            val event = runCatching {
                ClusterJson.json.decodeFromString(ClusterStreamEvent.serializer(), raw)
            }.getOrNull()
            if (event == null) broken += 1 else lines += event
        }
        val restored = mutex.withLock {
            buffer.clear()
            for (event in lines.sortedBy { it.seq }) buffer.addLast(event)
            while (buffer.size > capacity.coerceAtLeast(1)) buffer.removeFirst()
            lastSeq = buffer.lastOrNull()?.seq ?: 0L
            buffer.size
        }
        return if (broken > 0) -broken else restored
    }

    /** 订阅：先回放日志里已有的事件，再持续接收新事件（不丢不重） */
    fun events(): Flow<ClusterStreamEvent> = flow {
        val channel = Channel<ClusterStreamEvent>(Channel.UNLIMITED)
        listeners.add(channel)
        val snapshot = mutex.withLock { buffer.toList() }
        val snapshotLast = snapshot.lastOrNull()?.seq ?: 0L
        try {
            for (event in snapshot) emit(event)
            for (event in channel) {
                if (event.seq <= snapshotLast) continue
                emit(event)
            }
        } finally {
            listeners.remove(channel)
            channel.close()
        }
    }

    /** 当前缓冲的事件数（诊断用） */
    suspend fun size(): Int = mutex.withLock { buffer.size }

    /** 游标 fail-closed：负数 / 越界 / 指向已被淘汰的历史，任一命中即拒读 */
    private fun checkCursorLocked(sinceSeq: Long) {
        if (sinceSeq < 0L || sinceSeq > lastSeq) {
            throw IllegalArgumentException("bad cursor: $sinceSeq (latest $lastSeq)")
        }
        val oldest = buffer.firstOrNull()?.seq
        if (oldest != null && sinceSeq < oldest - 1L) {
            throw IllegalArgumentException("cursor points to evicted history: $sinceSeq (oldest $oldest)")
        }
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 20_000
        const val DEFAULT_REPLAY_LIMIT: Int = 500
        const val MAX_REPLAY_LIMIT: Int = 5000
    }
}
