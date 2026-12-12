package com.apex.agent.cluster.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 设备档位、状态机枚举与并发上限的契约（方案 §3 / §5.4 / §10.2）。 */
class ClusterEnumsTest {

    @Test
    fun `热槽上限按档位递增且 T3 为 8`() {
        assertEquals(2, DeviceTier.T0.hotSlots)
        assertEquals(4, DeviceTier.T1.hotSlots)
        assertEquals(6, DeviceTier.T2.hotSlots)
        assertEquals(8, DeviceTier.T3.hotSlots)
    }

    @Test
    fun `只有 T2 及以上允许并行扇出`() {
        assertFalse(DeviceTier.T0.supportsFanOut)
        assertFalse(DeviceTier.T1.supportsFanOut)
        assertTrue(DeviceTier.T2.supportsFanOut)
        assertTrue(DeviceTier.T3.supportsFanOut)
    }

    @Test
    fun `全集群工具并发取 min 6 可用核数且至少为 1`() {
        assertEquals(1, clusterToolConcurrency(0))
        assertEquals(1, clusterToolConcurrency(-4))
        assertEquals(2, clusterToolConcurrency(2))
        assertEquals(6, clusterToolConcurrency(8))
        assertEquals(6, clusterToolConcurrency(16))
        assertEquals(2, PER_SLOT_TOOL_CONCURRENCY)
    }

    @Test
    fun `任务终态与在途态互斥且合起来覆盖全部状态`() {
        val terminal = ClusterRunState.entries.filter { it.isTerminal }
        val active = ClusterRunState.entries.filter { it.isActive }
        assertEquals(listOf(ClusterRunState.COMPLETED, ClusterRunState.CANCELLED, ClusterRunState.FAILED), terminal)
        assertTrue(active.containsAll(listOf(ClusterRunState.RUNNING, ClusterRunState.VERIFYING, ClusterRunState.SYNTHESIZING)))
        assertEquals(0, terminal.count { it in active })
    }

    @Test
    fun `八相顺序推进且综合为末相`() {
        var phase = CognitionPhase.INTAKE
        repeat(7) { phase = phase.next }
        assertEquals(CognitionPhase.SYNTHESIZE, phase)
        assertEquals(CognitionPhase.SYNTHESIZE, phase.next)
    }

    @Test
    fun `槽位在途态判定`() {
        assertTrue(AgentSlotStatus.RUNNING.isBusy)
        assertTrue(AgentSlotStatus.VERIFYING.isBusy)
        assertTrue(AgentSlotStatus.DRAINING.isBusy)
        assertFalse(AgentSlotStatus.IDLE.isBusy)
        assertFalse(AgentSlotStatus.QUEUED.isBusy)
        assertFalse(AgentSlotStatus.WAITING_USER.isBusy)
        assertFalse(AgentSlotStatus.DONE.isBusy)
    }

    @Test
    fun `设备档位枚举可序列化`() {
        assertEquals("\"T2\"", Json.encodeToString(DeviceTier.T2))
        assertEquals(DeviceTier.T2, Json.decodeFromString<DeviceTier>("\"T2\""))
    }
}
