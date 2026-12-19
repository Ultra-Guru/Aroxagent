package com.arox.agent.cluster.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 槽位钱包：原子扣减（禁止读改写）、fail-closed、预留 → 结算两段式。 */
class SlotWalletTest {

    @Test
    fun `预留先扣结算退回未用部分`() = runTest {
        val wallet = SlotWallet()
        wallet.setLimit("slot-a", 1_000L)
        val reservation = wallet.reserve("slot-a", "req-1", 300L)
        assertTrue(reservation.granted)
        assertEquals(300L, reservation.grantedTokens)
        assertEquals(700L, reservation.remaining)
        val outcome = wallet.settle("req-1", 120L)
        assertTrue(outcome.accepted)
        assertEquals(120L, outcome.usedTokens)
        assertEquals(180L, outcome.releasedTokens)
        // 1000 − 300 + 180：预留先扣，结算退回未用部分
        assertEquals(880L, wallet.remaining("slot-a"))
        assertEquals(120L, wallet.snapshot().spent["slot-a"])
        assertEquals(1_000L, wallet.snapshot().limits["slot-a"])
    }

    @Test
    fun `反向：余额不足即拒且不透支`() = runTest {
        val wallet = SlotWallet()
        wallet.setLimit("slot-a", 100L)
        val rejected = wallet.reserve("slot-a", "req-1", 101L)
        assertFalse(rejected.granted)
        assertEquals(SlotWallet.REASON_INSUFFICIENT, rejected.reason)
        assertEquals(100L, wallet.remaining("slot-a"))
        assertEquals(0L, wallet.snapshot().reserved["slot-a"] ?: 0L)
    }

    @Test
    fun `无钱包与非正数请求一律拒绝`() = runTest {
        val wallet = SlotWallet()
        val noWallet = wallet.reserve("ghost", "req-1", 10L)
        assertFalse(noWallet.granted)
        assertEquals(SlotWallet.REASON_NO_WALLET, noWallet.reason)
        wallet.setLimit("slot-a", 100L)
        val zero = wallet.reserve("slot-a", "req-2", 0L)
        assertFalse(zero.granted)
        assertEquals(SlotWallet.REASON_NON_POSITIVE, zero.reason)
        val negative = wallet.reserve("slot-a", "req-3", -5L)
        assertFalse(negative.granted)
        assertEquals(100L, wallet.remaining("slot-a"))
    }

    @Test
    fun `并发预留原子扣减：获批总额恒等于上限`() = runTest {
        val wallet = SlotWallet()
        wallet.setLimit("slot-a", 1_000L)
        val results = (1..200).map { index ->
            async(Dispatchers.Default) { wallet.reserve("slot-a", "req-$index", 10L) }
        }.awaitAll()
        val granted = results.filter { it.granted }
        assertEquals(100, granted.size)
        assertEquals(1_000L, granted.sumOf { it.grantedTokens })
        assertEquals(0L, wallet.remaining("slot-a"))
        assertEquals(1_000L, wallet.snapshot().reserved["slot-a"])
        // 结算全部预留：退回的钱一分不多一分不少
        var released = 0L
        for (index in 1..200) released += wallet.settle("req-$index", 4L).releasedTokens
        assertEquals(600L, released)
        assertEquals(600L, wallet.remaining("slot-a"))
        assertEquals(400L, wallet.snapshot().spent["slot-a"])
    }

    @Test
    fun `同一 requestId 重复预留幂等，被别的槽位占用则拒绝`() = runTest {
        val wallet = SlotWallet()
        wallet.setLimit("slot-a", 100L)
        wallet.setLimit("slot-b", 100L)
        wallet.reserve("slot-a", "req-1", 30L)
        val again = wallet.reserve("slot-a", "req-1", 30L)
        assertTrue(again.granted)
        assertEquals("duplicate_request", again.reason)
        assertEquals(70L, wallet.remaining("slot-a"))
        val stolen = wallet.reserve("slot-b", "req-1", 30L)
        assertFalse(stolen.granted)
        assertEquals("request_reused_by_other_slot", stolen.reason)
        assertEquals(100L, wallet.remaining("slot-b"))
    }

    @Test
    fun `结算未知请求被拒，用量超出预留额按预留额计`() = runTest {
        val wallet = SlotWallet()
        wallet.setLimit("slot-a", 100L)
        val unknown = wallet.settle("ghost", 10L)
        assertFalse(unknown.accepted)
        assertEquals("unknown_request", unknown.reason)
        wallet.reserve("slot-a", "req-1", 30L)
        val outcome = wallet.settle("req-1", 999L)
        assertTrue(outcome.accepted)
        assertEquals(30L, outcome.usedTokens)
        assertEquals(0L, outcome.releasedTokens)
        assertEquals(70L, wallet.remaining("slot-a"))
        assertEquals(30L, wallet.snapshot().spent["slot-a"])
    }

    @Test
    fun `撤销钱包丢弃其在途预留且快照不再出现`() = runTest {
        val wallet = SlotWallet()
        wallet.setLimit("slot-a", 100L)
        wallet.reserve("slot-a", "req-1", 30L)
        wallet.setLimit("slot-a", 0L)
        assertEquals(0L, wallet.remaining("slot-a"))
        assertTrue(wallet.snapshot().limits.isEmpty())
        assertTrue(wallet.snapshot().reserved.isEmpty())
        assertFalse(wallet.settle("req-1", 1L).accepted)
    }
}
