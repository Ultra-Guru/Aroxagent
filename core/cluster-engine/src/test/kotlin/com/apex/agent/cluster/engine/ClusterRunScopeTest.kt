package com.apex.agent.cluster.engine

import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ClusterRunScope：slot 生命周期 = 一次集群 run，长于父 turn；取消后至多再跑 1 个原子动作。 */
class ClusterRunScopeTest {

    @Test
    fun `取消整次 run 后 slot 协程全部取消`() = runTest {
        val scope = ClusterRunScope(this)
        val jobs = ArrayList<Job>()
        for (index in 0 until 3) {
            val job = scope.launchSlot("slot-$index") { awaitCancellation() }
            assertNotNull(job)
            jobs += job!!
        }
        assertTrue(jobs.all { it.isActive })
        scope.cancel("user_cancel")
        jobs.forEach { it.join() }
        assertTrue(jobs.all { it.isCancelled })
        assertTrue(scope.isCancelled)
        assertEquals("user_cancel", scope.reason)
        assertEquals(0, scope.activeSlots)
        scope.close()
    }

    @Test
    fun `N-09：取消后至多再放行一个原子动作`() = runTest {
        val scope = ClusterRunScope(this)
        assertTrue(scope.tryAtomicAction())
        assertTrue(scope.tryAtomicAction())
        scope.cancel("user_cancel")
        assertTrue("第 1 个原子动作放行", scope.tryAtomicAction())
        assertFalse("第 2 个原子动作拒绝", scope.tryAtomicAction())
        assertFalse(scope.tryAtomicAction())
    }

    @Test
    fun `取消后不再启动 slot 并计入未派发`() = runTest {
        val scope = ClusterRunScope(this)
        scope.cancel("budget_stop")
        assertNull(scope.launchSlot("slot-a") { awaitCancellation() })
        assertNull(scope.launchSlot("slot-b") { awaitCancellation() })
        assertEquals(2, scope.undispatchedActions)
        assertEquals(0, scope.activeSlots)
    }

    @Test
    fun `slot 生命周期长于父 turn：父 turn 结束不取消 slot`() = runTest {
        val scope = ClusterRunScope(this)
        var finished = false
        val parentTurn = launch {
            assertNotNull(scope.launchSlot("slot-a") {
                delay(50)
                finished = true
            })
        }
        parentTurn.join()
        assertFalse("父 turn 已结束，slot 仍在运行", finished)
        assertEquals(1, scope.activeSlots)
        advanceTimeBy(60)
        assertTrue("slot 跑完了自己的工作", finished)
        assertEquals(0, scope.activeSlots)
        scope.close()
    }

    @Test
    fun `同一 slotId 重复启动时取消旧协程`() = runTest {
        val scope = ClusterRunScope(this)
        var oldCancelled = false
        val first = scope.launchSlot("slot-a") {
            try {
                awaitCancellation()
            } finally {
                oldCancelled = true
            }
        }
        runCurrent()
        assertTrue(first!!.isActive)
        val second = scope.launchSlot("slot-a") { awaitCancellation() }
        assertTrue(first!!.isCancelled)
        runCurrent()
        assertTrue("旧协程的 finally 已执行", oldCancelled)
        assertTrue(second!!.isActive)
        assertEquals(1, scope.activeSlots)
        scope.cancel("done")
        second!!.join()
        assertTrue(second!!.isCancelled)
    }
}
