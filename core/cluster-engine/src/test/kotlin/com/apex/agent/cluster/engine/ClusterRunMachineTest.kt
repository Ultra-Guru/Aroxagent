package com.apex.agent.cluster.engine

import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.model.CognitionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 集群运行状态机：合法迁移表、终态封闭、取消路径（每条判据配反向用例）。 */
class ClusterRunMachineTest {

    @Test
    fun `主链路每一步都是合法迁移`() {
        val happy = listOf(
            ClusterRunState.CREATED,
            ClusterRunState.PLANNING,
            ClusterRunState.RUNNING,
            ClusterRunState.VERIFYING,
            ClusterRunState.SYNTHESIZING,
            ClusterRunState.COMPLETED,
        )
        for (index in 0 until happy.size - 1) {
            val transition = ClusterRunMachine.transition(happy[index], happy[index + 1])
            assertTrue("${happy[index]} -> ${happy[index + 1]}", transition.accepted)
            assertEquals(happy[index], transition.from)
            assertEquals(happy[index + 1], transition.to)
        }
    }

    @Test
    fun `带确认与取消的完整路径同样合法`() {
        val withConfirm = listOf(
            ClusterRunState.CREATED,
            ClusterRunState.AWAITING_CONFIRM,
            ClusterRunState.RUNNING,
            ClusterRunState.DRAINING,
            ClusterRunState.CANCELLED,
        )
        assertAllLegal(withConfirm)
        val verifying = listOf(
            ClusterRunState.PLANNING,
            ClusterRunState.RUNNING,
            ClusterRunState.ASKING_USER,
            ClusterRunState.VERIFYING,
            ClusterRunState.SYNTHESIZING,
            ClusterRunState.COMPLETED,
        )
        assertAllLegal(verifying)
    }

    @Test
    fun `反向：终态封闭，任何迁出都非法`() {
        for (terminal in listOf(ClusterRunState.COMPLETED, ClusterRunState.CANCELLED, ClusterRunState.FAILED)) {
            assertTrue(terminal.isTerminal)
            for (target in ClusterRunState.entries) {
                assertFalse("$terminal -> $target", ClusterRunMachine.canTransition(terminal, target))
            }
        }
    }

    @Test
    fun `反向：跳步、走回头路与直达终点的非法迁移被拒`() {
        assertFalse(ClusterRunMachine.canTransition(ClusterRunState.CREATED, ClusterRunState.COMPLETED))
        assertFalse(ClusterRunMachine.canTransition(ClusterRunState.CREATED, ClusterRunState.RUNNING))
        assertFalse(ClusterRunMachine.canTransition(ClusterRunState.RUNNING, ClusterRunState.COMPLETED))
        assertFalse(ClusterRunMachine.canTransition(ClusterRunState.RUNNING, ClusterRunState.PLANNING))
        assertFalse(ClusterRunMachine.canTransition(ClusterRunState.VERIFYING, ClusterRunState.COMPLETED))
        assertFalse(ClusterRunMachine.canTransition(ClusterRunState.DRAINING, ClusterRunState.RUNNING))
        assertFalse(ClusterRunMachine.canTransition(ClusterRunState.SYNTHESIZING, ClusterRunState.RUNNING))
        val transition = ClusterRunMachine.transition(ClusterRunState.RUNNING, ClusterRunState.COMPLETED)
        assertFalse(transition.accepted)
        assertEquals("illegal_transition", transition.reason)
        assertEquals(ClusterRunState.RUNNING, transition.from)
        assertEquals(ClusterRunState.COMPLETED, transition.to)
    }

    @Test
    fun `同态迁移与终态迁移各有拒因`() {
        assertEquals("same_state", ClusterRunMachine.transition(ClusterRunState.RUNNING, ClusterRunState.RUNNING).reason)
        assertEquals(
            "terminal_state",
            ClusterRunMachine.transition(ClusterRunState.COMPLETED, ClusterRunState.RUNNING).reason,
        )
        assertFalse(ClusterRunMachine.transition(ClusterRunState.PAUSED, ClusterRunState.PAUSED).accepted)
    }

    @Test
    fun `取消路径：在途态先 DRAINING 再 CANCELLED，每一步都合法`() {
        assertEquals(
            listOf(ClusterRunState.DRAINING, ClusterRunState.CANCELLED),
            ClusterRunMachine.cancelPath(ClusterRunState.RUNNING),
        )
        for (state in ClusterRunState.entries) {
            val path = ClusterRunMachine.cancelPath(state)
            if (state.isTerminal) {
                assertTrue("$state 已终态，不可取消", path.isEmpty())
                continue
            }
            assertEquals("$state 的取消终点", ClusterRunState.CANCELLED, path.last())
            var cursor = state
            for (step in path) {
                assertTrue("$cursor -> $step", ClusterRunMachine.canTransition(cursor, step))
                cursor = step
            }
        }
    }

    @Test
    fun `反向：在途执行态一步直达 CANCELLED（跳过 DRAINING）非法`() {
        for (state in listOf(ClusterRunState.RUNNING, ClusterRunState.VERIFYING, ClusterRunState.SYNTHESIZING)) {
            assertFalse("$state -> CANCELLED", ClusterRunMachine.canTransition(state, ClusterRunState.CANCELLED))
            assertEquals(2, ClusterRunMachine.cancelPath(state).size)
        }
        // 尚未启动、以及用户主动暂停 / 等待输入的态可以直接取消，不必排空
        for (state in listOf(
            ClusterRunState.CREATED,
            ClusterRunState.PLANNING,
            ClusterRunState.AWAITING_CONFIRM,
            ClusterRunState.PAUSED,
            ClusterRunState.ASKING_USER,
        )) {
            assertTrue("$state -> CANCELLED", ClusterRunMachine.canTransition(state, ClusterRunState.CANCELLED))
        }
    }

    @Test
    fun `排空态只能落三种结果且不可回到在途态`() {
        for (target in ClusterRunState.entries) {
            val expected = target in setOf(
                ClusterRunState.COMPLETED,
                ClusterRunState.CANCELLED,
                ClusterRunState.FAILED,
            )
            assertEquals("DRAINING -> $target", expected, ClusterRunMachine.canTransition(ClusterRunState.DRAINING, target))
        }
    }

    @Test
    fun `相位投影：执行 / 验证 / 综合各归其态，规划相位统一归 PLANNING`() {
        assertEquals(ClusterRunState.RUNNING, ClusterRunMachine.stateForPhase(CognitionPhase.EXECUTE))
        assertEquals(ClusterRunState.VERIFYING, ClusterRunMachine.stateForPhase(CognitionPhase.VERIFY))
        assertEquals(ClusterRunState.SYNTHESIZING, ClusterRunMachine.stateForPhase(CognitionPhase.ARBITRATE))
        assertEquals(ClusterRunState.SYNTHESIZING, ClusterRunMachine.stateForPhase(CognitionPhase.SYNTHESIZE))
        for (phase in listOf(
            CognitionPhase.INTAKE,
            CognitionPhase.DECOMPOSE,
            CognitionPhase.CONTRACT,
            CognitionPhase.DELEGATE,
        )) {
            assertEquals("$phase", ClusterRunState.PLANNING, ClusterRunMachine.stateForPhase(phase))
        }
    }

    private fun assertAllLegal(path: List<ClusterRunState>) {
        for (index in 0 until path.size - 1) {
            assertTrue("${path[index]} -> ${path[index + 1]}", ClusterRunMachine.canTransition(path[index], path[index + 1]))
        }
    }
}
