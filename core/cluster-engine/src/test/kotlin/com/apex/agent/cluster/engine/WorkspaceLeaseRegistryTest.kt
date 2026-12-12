package com.apex.agent.cluster.engine

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 工作区租约：带 slot 与 expiry，过期 fail-closed；同一路径同时只允许一个活租约。 */
class WorkspaceLeaseRegistryTest {

    private var now = 10_000L
    private val clock: () -> Long = { now }

    private fun granted(outcome: LeaseOutcome): WorkspaceLease {
        assertTrue("expected Granted but got $outcome", outcome is LeaseOutcome.Granted)
        return (outcome as LeaseOutcome.Granted).lease
    }

    @Test
    fun `租约只对持有槽位有效`() = runTest {
        val registry = WorkspaceLeaseRegistry(clock)
        val lease = granted(registry.acquire("slot-a", "task-1", "/ws/project"))
        assertTrue(registry.validate(lease.leaseId, "slot-a"))
        // 反向：别的槽位拿同一个 leaseId 验不过
        assertFalse(registry.validate(lease.leaseId, "slot-b"))
        assertTrue(lease.covers("slot-a", now))
        assertFalse(lease.covers("slot-b", now))
    }

    @Test
    fun `反向：过期即失效，边界时刻已过期`() = runTest {
        val registry = WorkspaceLeaseRegistry(clock)
        val lease = granted(registry.acquire("slot-a", "task-1", "/ws/project", ttlMs = 1_000L))
        now = lease.expiresAt - 1L
        assertTrue(registry.validate(lease.leaseId, "slot-a"))
        now = lease.expiresAt
        assertFalse(registry.validate(lease.leaseId, "slot-a"))
        assertFalse(lease.covers("slot-a", now))
        // 过期租约被清掉：别的槽位此时可以拿同一路径
        granted(registry.acquire("slot-b", "task-1", "/ws/project"))
    }

    @Test
    fun `未登记与已释放的租约验不过`() = runTest {
        val registry = WorkspaceLeaseRegistry(clock)
        assertFalse(registry.validate("lease:unknown", "slot-a"))
        val lease = granted(registry.acquire("slot-a", "task-1", "/ws/project"))
        registry.release(lease.leaseId)
        assertFalse(registry.validate(lease.leaseId, "slot-a"))
        assertTrue(registry.active("task-1").isEmpty())
    }

    @Test
    fun `同一路径被别的槽位持有时拒绝并给出持有者`() = runTest {
        val registry = WorkspaceLeaseRegistry(clock)
        granted(registry.acquire("slot-a", "task-1", "/ws/project"))
        val outcome = registry.acquire("slot-b", "task-1", "/ws/project/")
        assertTrue("expected Rejected but got $outcome", outcome is LeaseOutcome.Rejected)
        val rejected = outcome as LeaseOutcome.Rejected
        assertEquals("path_locked", rejected.reason)
        assertEquals("slot-a", rejected.holderSlotId)
        // 不同路径互不影响
        granted(registry.acquire("slot-b", "task-1", "/ws/other"))
        // 持有者释放后可获取
        registry.active("task-1").forEach { registry.release(it.leaseId) }
        granted(registry.acquire("slot-b", "task-1", "/ws/project"))
    }

    @Test
    fun `续租成功延后 expiry，续租失败即释放`() = runTest {
        val registry = WorkspaceLeaseRegistry(clock)
        val lease = granted(registry.acquire("slot-a", "task-1", "/ws/project", ttlMs = 1_000L))
        now += 500L
        val renewed = registry.renew(lease.leaseId, "slot-a", 2_000L)
        assertEquals(now + 2_000L, renewed?.expiresAt)
        now += 3_000L
        assertNull(registry.renew(lease.leaseId, "slot-a", 2_000L))
        assertFalse(registry.validate(lease.leaseId, "slot-a"))
        // 槽位不符续不上，也不误删持有者的租约
        val other = granted(registry.acquire("slot-b", "task-1", "/ws/other"))
        assertNull(registry.renew(other.leaseId, "slot-a", 2_000L))
        assertTrue(registry.validate(other.leaseId, "slot-b"))
    }

    @Test
    fun `租约时长短于槽位预算窗口且不超过上限`() = runTest {
        val registry = WorkspaceLeaseRegistry(clock)
        val short = granted(registry.acquire("slot-a", "task-1", "/ws/a", ttlMs = 1_000_000L, slotBudgetWindowMs = 30_000L))
        assertEquals(29_999L, short.expiresAt - short.issuedAt)
        val capped = granted(registry.acquire("slot-b", "task-1", "/ws/b", ttlMs = 1_000_000L))
        assertEquals(WorkspaceLeaseRegistry.MAX_LEASE_MS, capped.expiresAt - capped.issuedAt)
        val minimum = granted(registry.acquire("slot-c", "task-1", "/ws/c", ttlMs = 1L, slotBudgetWindowMs = 2L))
        assertEquals(1L, minimum.expiresAt - minimum.issuedAt)
    }

    @Test
    fun `反向：非法请求直接拒绝`() = runTest {
        val registry = WorkspaceLeaseRegistry(clock)
        val blankSlot = registry.acquire("", "task-1", "/ws/a")
        assertEquals("invalid_request", (blankSlot as LeaseOutcome.Rejected).reason)
        val blankPath = registry.acquire("slot-a", "task-1", " ")
        assertEquals("invalid_request", (blankPath as LeaseOutcome.Rejected).reason)
        val zeroTtl = registry.acquire("slot-a", "task-1", "/ws/a", ttlMs = 0L)
        assertEquals("invalid_request", (zeroTtl as LeaseOutcome.Rejected).reason)
        assertTrue(registry.active("task-1").isEmpty())
    }
}
