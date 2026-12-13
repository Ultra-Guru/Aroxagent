package com.apex.agent.cluster.engine

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/** 工作区后端：受管私有目录（默认）> 用户 SAF 目录 > git worktree > PRoot Ubuntu（可选、实验、默认关） */
@Serializable
enum class WorkspaceBackend { MANAGED_PRIVATE_DIR, USER_SAF_DIR, GIT_WORKTREE, PROOT_UBUNTU }

/**
 * 工作区租约（建议命名 WorkspaceLease）：带 slot 与 expiry，过期 fail-closed。
 * 一个租约只对一个槽位有效；别的槽位拿着同一个 leaseId 也验不过。
 */
@Serializable
data class WorkspaceLease(
    val leaseId: String,
    val slotId: String,
    val taskId: String,
    val path: String,
    val backend: WorkspaceBackend,
    val issuedAt: Long,
    val expiresAt: Long,
) {
    fun isAliveAt(now: Long): Boolean = expiresAt > issuedAt && now >= issuedAt && now < expiresAt

    /** 持有者校验：槽位不符或已过期一律 false */
    fun covers(holderSlotId: String, now: Long): Boolean = slotId == holderSlotId && isAliveAt(now)
}

sealed interface LeaseOutcome {
    data class Granted(val lease: WorkspaceLease) : LeaseOutcome

    /** `holderSlotId` 非空表示该路径已被别的槽位持有（`path_locked`） */
    data class Rejected(val reason: String, val holderSlotId: String? = null) : LeaseOutcome
}

/**
 * 工作区租约登记处。同一路径（规范化后）同时只允许一个活租约 —— disjoint audit 之外的第二道闸；
 * 租约时长短于槽位预算窗口（续租失败即释放，不得握着过期的租约继续写）。
 */
class WorkspaceLeaseRegistry(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val leases = LinkedHashMap<String, WorkspaceLease>()
    private var seq = 0L

    /**
     * 申请租约。[ttlMs] 被钳制到 [MAX_LEASE_MS] 以内；给出 [slotBudgetWindowMs]（> 1）时
     * 还必须短于该预算窗口。参数非法（空槽位 / 空路径 / ttl ≤ 0）直接拒绝。
     */
    suspend fun acquire(
        slotId: String,
        taskId: String,
        path: String,
        backend: WorkspaceBackend = WorkspaceBackend.MANAGED_PRIVATE_DIR,
        ttlMs: Long = DEFAULT_LEASE_MS,
        slotBudgetWindowMs: Long = 0L,
    ): LeaseOutcome {
        if (slotId.isBlank() || taskId.isBlank() || path.isBlank() || ttlMs <= 0L) {
            return LeaseOutcome.Rejected("invalid_request")
        }
        return mutex.withLock {
            val now = clock()
            expireLocked(now)
            val normalized = normalize(path)
            val holder = leases.values.firstOrNull { normalize(it.path) == normalized && it.slotId != slotId }
            if (holder != null) return LeaseOutcome.Rejected("path_locked", holder.slotId)
            leases.values.filter { it.slotId == slotId && normalize(it.path) == normalized }.forEach { leases.remove(it.leaseId) }
            seq += 1L
            val ttl = clampTtl(ttlMs, slotBudgetWindowMs)
            val lease = WorkspaceLease(
                leaseId = "lease:$taskId:$slotId:$seq",
                slotId = slotId,
                taskId = taskId,
                path = path,
                backend = backend,
                issuedAt = now,
                expiresAt = now + ttl,
            )
            leases[lease.leaseId] = lease
            LeaseOutcome.Granted(lease)
        }
    }

    /** 校验（fail-closed）：未登记 / 已撤销 / 已过期 / 槽位不符，任一命中即 false */
    suspend fun validate(leaseId: String, holderSlotId: String): Boolean = mutex.withLock {
        val lease = leases[leaseId] ?: return false
        val now = clock()
        if (!lease.covers(holderSlotId, now)) {
            if (!lease.isAliveAt(now)) leases.remove(leaseId)
            return false
        }
        true
    }

    /** 续租：租约已过期即释放并返回 null；槽位不符只拒绝，不动持有者的租约 */
    suspend fun renew(leaseId: String, holderSlotId: String, ttlMs: Long = DEFAULT_LEASE_MS): WorkspaceLease? =
        mutex.withLock {
            val lease = leases[leaseId] ?: return null
            val now = clock()
            if (!lease.isAliveAt(now)) {
                leases.remove(leaseId)
                return null
            }
            if (lease.slotId != holderSlotId) return null
            val renewed = lease.copy(expiresAt = now + clampTtl(ttlMs, 0L))
            leases[leaseId] = renewed
            renewed
        }

    suspend fun release(leaseId: String) {
        mutex.withLock { leases.remove(leaseId) }
    }

    suspend fun active(taskId: String): List<WorkspaceLease> = mutex.withLock {
        expireLocked(clock())
        leases.values.filter { it.taskId == taskId }.toList()
    }

    private fun expireLocked(now: Long) {
        val dead = leases.values.filterNot { it.isAliveAt(now) }
        for (lease in dead) leases.remove(lease.leaseId)
    }

    private fun clampTtl(ttlMs: Long, slotBudgetWindowMs: Long): Long {
        var ttl = ttlMs.coerceAtMost(MAX_LEASE_MS)
        if (slotBudgetWindowMs > 1L) ttl = ttl.coerceAtMost(slotBudgetWindowMs - 1L)
        return ttl.coerceAtLeast(1L)
    }

    companion object {
        const val DEFAULT_LEASE_MS: Long = 60_000L
        const val MAX_LEASE_MS: Long = 120_000L

        fun normalize(path: String): String = path.trim().trimEnd('/').ifEmpty { "/" }
    }
}
