package com.apex.agent.cluster.engine

import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** 一次预留的结果：`granted=false` 时 `grantedTokens=0`，`reason` 给出拒因 */
@Serializable
data class WalletReservation(
    val slotId: String,
    val requestId: String,
    val requested: Long,
    val granted: Boolean,
    val grantedTokens: Long,
    val remaining: Long,
    val reason: String = "",
)

/** 预留结算：把没用完的部分退回钱包，用量记入 spent */
@Serializable
data class SettleOutcome(
    val requestId: String,
    val slotId: String,
    val usedTokens: Long,
    val releasedTokens: Long,
    val accepted: Boolean,
    val reason: String = "",
)

@Serializable
data class SlotWalletSnapshot(
    val limits: Map<String, Long> = emptyMap(),
    val reserved: Map<String, Long> = emptyMap(),
    val spent: Map<String, Long> = emptyMap(),
)

/** 在途预留：requestId → 槽位与金额（结算据此退款） */
private data class ReservationHold(val slotId: String, val amount: Long)

/**
 * 槽位钱包（方案 §9 表 20「每 slot 独立 SlotWallet，原子扣减，禁止读改写」）。
 *
 * - 扣减只经 `AtomicLong.compareAndSet` 自旋完成，不存在「先读余额再写回」的窗口；
 * - fail-closed：余额不足、无钱包、非正数请求一律拒绝，不透支；
 * - 预留 → 结算两段式：预留先扣，结算按实际用量退回未用部分。
 */
class SlotWallet {

    private val limits = ConcurrentHashMap<String, Long>()
    private val pools = ConcurrentHashMap<String, AtomicLong>()
    private val spent = ConcurrentHashMap<String, AtomicLong>()
    private val holds = ConcurrentHashMap<String, ReservationHold>()

    /** 设定（或重设）某槽位的预算上限；tokens ≤ 0 即撤销该钱包并丢弃其在途预留 */
    fun setLimit(slotId: String, tokens: Long) {
        val stale = holds.entries.toList().filter { it.value.slotId == slotId }
        for (entry in stale) holds.remove(entry.key)
        if (slotId.isBlank() || tokens <= 0L) {
            limits.remove(slotId)
            pools.remove(slotId)
            return
        }
        limits[slotId] = tokens
        pools[slotId] = AtomicLong(tokens)
    }

    /**
     * 原子预留。同一 [requestId] 重复预留返回同一结果（幂等键），
     * 但该 requestId 已被别的槽位占用时拒绝（`request_reused_by_other_slot`）。
     */
    fun reserve(slotId: String, requestId: String, tokens: Long): WalletReservation {
        if (requestId.isNotBlank()) {
            holds[requestId]?.let { hold ->
                return if (hold.slotId == slotId) {
                    WalletReservation(slotId, requestId, tokens, true, hold.amount, remaining(slotId), "duplicate_request")
                } else {
                    WalletReservation(slotId, requestId, tokens, false, 0L, remaining(slotId), "request_reused_by_other_slot")
                }
            }
        }
        val pool = pools[slotId]
        if (pool == null) return WalletReservation(slotId, requestId, tokens, false, 0L, 0L, "no_wallet")
        if (tokens <= 0L) return WalletReservation(slotId, requestId, tokens, false, 0L, pool.get(), "non_positive")
        while (true) {
            val current = pool.get()
            if (current < tokens) return WalletReservation(slotId, requestId, tokens, false, 0L, current, "insufficient")
            if (pool.compareAndSet(current, current - tokens)) {
                if (requestId.isNotBlank()) holds[requestId] = ReservationHold(slotId, tokens)
                return WalletReservation(slotId, requestId, tokens, true, tokens, remaining(slotId))
            }
        }
    }

    /** 结算预留：usedTokens 超出预留额时按预留额计，多出的部分不退也不记 */
    fun settle(requestId: String, usedTokens: Long): SettleOutcome {
        val hold = holds.remove(requestId)
            ?: return SettleOutcome(requestId, "", usedTokens, 0L, false, "unknown_request")
        val used = usedTokens.coerceIn(0L, hold.amount)
        val released = hold.amount - used
        pools[hold.slotId]?.addAndGet(released)
        spent.computeIfAbsent(hold.slotId) { AtomicLong(0L) }.addAndGet(used)
        return SettleOutcome(requestId, hold.slotId, used, released, true)
    }

    fun remaining(slotId: String): Long = pools[slotId]?.get() ?: 0L

    fun snapshot(): SlotWalletSnapshot {
        val reserved = HashMap<String, Long>()
        for (hold in holds.values) {
            reserved[hold.slotId] = (reserved[hold.slotId] ?: 0L) + hold.amount
        }
        return SlotWalletSnapshot(
            limits = limits.toSortedMap(),
            reserved = reserved.toSortedMap(),
            spent = spent.mapValues { it.value.get() }.toSortedMap(),
        )
    }

    companion object {
        const val REASON_NO_WALLET: String = "no_wallet"
        const val REASON_INSUFFICIENT: String = "insufficient"
        const val REASON_NON_POSITIVE: String = "non_positive"
    }
}
