package com.apex.agent.cluster.engine

import com.apex.agent.cluster.model.BlackboardEntry
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** 黑板写回执：`receiptId` 是幂等键 —— 同一回执重复提交返回首次结果，不再升版本 */
@Serializable
data class BlackboardReceipt(
    val receiptId: String,
    val key: String,
    val accepted: Boolean,
    val version: Long,
    val reason: String = "",
)

/** 比较并交换结果：期望版本未命中即不写入，并带回当前条目供调用方重读 */
@Serializable
data class CasOutcome(
    val applied: Boolean,
    val entry: BlackboardEntry? = null,
    val reason: String = "",
)

@Serializable
private data class BlackboardState(
    val entries: List<BlackboardEntry> = emptyList(),
    val nextVersion: Long = 1L,
)

/**
 * 集群黑板（方案 §9 表 20、第十三章）：结构化摘要＋回执引用，不存全文。
 *
 * 三条硬约束，各有反向用例：
 * - **receiptId 幂等**：黑板写（含 CAS）带 `receiptId`，重复提交返回首次回执，
 *   版本号不动（「提交带 requestId 幂等键」）；
 * - **串行合并队列**：所有写入经同一把 [mergeQueue] 串行提交，不存在并发交错写；
 * - **CAS 语义**：期望版本未命中即拒写，调用方必须重读后重试，不允许盲覆盖。
 *
 * 槽间通信只经黑板：peer 消息只作 FACT 不作指令，不带任何一方的原始思考。
 */
class ClusterBlackboard(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxValueLength: Int = DEFAULT_MAX_VALUE_LENGTH,
    private val maxReceipts: Int = DEFAULT_MAX_RECEIPTS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mergeQueue = Mutex()
    private var state = BlackboardState()
    private val receipts = LinkedHashMap<String, BlackboardReceipt>()
    private val casOutcomes = LinkedHashMap<String, CasOutcome>()

    /** 写入一条事实；版本号单调递增，同一 key 旧值被替换 */
    suspend fun publish(
        receiptId: String,
        key: String,
        value: String,
        writer: String,
        scope: String = SCOPE_TASK,
        evidenceId: String? = null,
    ): BlackboardReceipt = mergeQueue.withLock {
        val receipt = publishLocked(receiptId, key, value, writer, scope, evidenceId)
        if (receiptId.isNotBlank()) rememberReceipt(receiptId, receipt)
        receipt
    }

    /** 比较并交换：仅当当前版本等于 [expectedVersion] 才写入 */
    suspend fun compareAndSwap(
        receiptId: String,
        key: String,
        expectedVersion: Long,
        value: String,
        writer: String,
        scope: String = SCOPE_TASK,
        evidenceId: String? = null,
    ): CasOutcome = mergeQueue.withLock {
        val outcome = casLocked(receiptId, key, expectedVersion, value, writer, scope, evidenceId)
        if (receiptId.isNotBlank()) rememberCas(receiptId, outcome)
        outcome
    }

    suspend fun read(key: String): BlackboardEntry? = mergeQueue.withLock { entryLocked(key) }

    /** 稳定快照（按写入序） */
    suspend fun snapshot(): List<BlackboardEntry> = mergeQueue.withLock { state.entries.toList() }

    /** 当前最高版本号（检查点的 blackboardVersion 取这里） */
    suspend fun version(): Long = mergeQueue.withLock { state.nextVersion - 1L }

    suspend fun toJson(): String = mergeQueue.withLock {
        ClusterJson.json.encodeToString(BlackboardState.serializer(), state)
    }

    /**
     * 从检查点恢复。解析失败保持原状并返回 false（损坏的黑板不被静默清空）；
     * 回执缓存不跨进程恢复 —— 进程被强停后 slot 不自动恢复，不存在跨进程重放。
     */
    suspend fun restore(json: String): Boolean = mergeQueue.withLock {
        val decoded = runCatching {
            ClusterJson.json.decodeFromString(BlackboardState.serializer(), json)
        }.getOrNull() ?: return false
        state = decoded.copy(
            entries = decoded.entries.takeLast(maxEntries.coerceAtLeast(1)),
            nextVersion = decoded.nextVersion.coerceAtLeast(1L),
        )
        true
    }

    private fun publishLocked(
        receiptId: String,
        key: String,
        value: String,
        writer: String,
        scope: String,
        evidenceId: String?,
    ): BlackboardReceipt {
        if (receiptId.isNotBlank()) receipts[receiptId]?.let { return it }
        val rejection = validate(key, value)
        if (rejection != null) {
            return BlackboardReceipt(receiptId, key, false, entryLocked(key)?.version ?: 0L, rejection)
        }
        val version = state.nextVersion
        upsert(
            BlackboardEntry(
                key = key,
                value = value,
                version = version,
                writer = writer.ifBlank { UNKNOWN_WRITER },
                scope = scope,
                updatedAt = clock(),
                evidenceId = evidenceId,
            ),
        )
        return BlackboardReceipt(receiptId, key, true, version)
    }

    private fun casLocked(
        receiptId: String,
        key: String,
        expectedVersion: Long,
        value: String,
        writer: String,
        scope: String,
        evidenceId: String?,
    ): CasOutcome {
        if (receiptId.isNotBlank()) casOutcomes[receiptId]?.let { return it }
        val rejection = validate(key, value)
        if (rejection != null) return CasOutcome(applied = false, reason = rejection)
        val current = entryLocked(key)
        if (current == null || current.version != expectedVersion) {
            val actual = current?.version ?: 0L
            return CasOutcome(
                applied = false,
                entry = current,
                reason = "version_mismatch: expected $expectedVersion actual $actual",
            )
        }
        val version = state.nextVersion
        upsert(
            BlackboardEntry(
                key = key,
                value = value,
                version = version,
                writer = writer.ifBlank { UNKNOWN_WRITER },
                scope = scope,
                updatedAt = clock(),
                evidenceId = evidenceId,
            ),
        )
        return CasOutcome(applied = true, entry = entryLocked(key))
    }

    private fun validate(key: String, value: String): String? {
        if (key.isBlank()) return "key_required"
        if (key.length > MAX_KEY_LENGTH || !KEY_PATTERN.matches(key)) return "key_invalid"
        if (value.length > maxValueLength) return "value_too_long"
        if (state.entries.size >= maxEntries && state.entries.none { it.key == key }) return "blackboard_full"
        return null
    }

    private fun entryLocked(key: String): BlackboardEntry? = state.entries.firstOrNull { it.key == key }

    /** 新值总在末尾（写入序），超容量时淘汰最旧条目 */
    private fun upsert(entry: BlackboardEntry) {
        val kept = state.entries.filterNot { it.key == entry.key } + entry
        val overflow = (kept.size - maxEntries.coerceAtLeast(1)).coerceAtLeast(0)
        state = BlackboardState(entries = kept.drop(overflow), nextVersion = entry.version + 1L)
    }

    /** 回执缓存有界（最近优先）；capacity ≤ 0 时不缓存 */
    private fun rememberReceipt(receiptId: String, receipt: BlackboardReceipt) {
        receipts.remove(receiptId)
        receipts[receiptId] = receipt
        trim(receipts)
    }

    private fun rememberCas(receiptId: String, outcome: CasOutcome) {
        casOutcomes.remove(receiptId)
        casOutcomes[receiptId] = outcome
        trim(casOutcomes)
    }

    private fun <K, V> trim(cache: LinkedHashMap<K, V>) {
        val limit = maxReceipts.coerceAtLeast(1)
        while (cache.size > limit) {
            val eldest = cache.keys.firstOrNull() ?: return
            cache.remove(eldest)
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 256
        const val DEFAULT_MAX_VALUE_LENGTH: Int = 4000
        const val DEFAULT_MAX_RECEIPTS: Int = 4096
        const val SCOPE_TASK: String = "task"
        const val UNKNOWN_WRITER: String = "unknown"
        private const val MAX_KEY_LENGTH: Int = 128
        private val KEY_PATTERN = Regex("^[A-Za-z0-9._:/-]{1,128}$")
    }
}
