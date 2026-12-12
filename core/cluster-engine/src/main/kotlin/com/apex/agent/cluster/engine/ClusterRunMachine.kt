package com.apex.agent.cluster.engine

import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.model.CognitionPhase

/**
 * 集群运行状态机（方案 §5.4）：合法迁移表 + 取消路径 + 相位到状态的投影。
 * 终态不可再迁移；在途态取消必须先进 DRAINING，再落 CANCELLED。
 * 问询与暂停是旁路：答完 / 恢复后回到原在途态（RUNNING 或 VERIFYING），不降级成从头跑。
 */
object ClusterRunMachine {

    /** 一次迁移的判定：`accepted=false` 时 [reason] 给出拒因 */
    data class Transition(
        val from: ClusterRunState,
        val to: ClusterRunState,
        val accepted: Boolean,
        val reason: String = "",
    )

    private val transitions: Map<ClusterRunState, Set<ClusterRunState>> = mapOf(
        ClusterRunState.CREATED to setOf(
            ClusterRunState.PLANNING, ClusterRunState.AWAITING_CONFIRM, ClusterRunState.CANCELLED,
        ),
        ClusterRunState.PLANNING to setOf(
            ClusterRunState.AWAITING_CONFIRM, ClusterRunState.RUNNING, ClusterRunState.PAUSED,
            ClusterRunState.ASKING_USER, ClusterRunState.CANCELLED, ClusterRunState.FAILED,
        ),
        ClusterRunState.AWAITING_CONFIRM to setOf(
            ClusterRunState.RUNNING, ClusterRunState.PLANNING, ClusterRunState.PAUSED,
            ClusterRunState.CANCELLED, ClusterRunState.FAILED,
        ),
        ClusterRunState.RUNNING to setOf(
            ClusterRunState.PAUSED, ClusterRunState.ASKING_USER, ClusterRunState.VERIFYING,
            ClusterRunState.SYNTHESIZING, ClusterRunState.DRAINING, ClusterRunState.FAILED,
        ),
        ClusterRunState.PAUSED to setOf(
            ClusterRunState.RUNNING, ClusterRunState.VERIFYING, ClusterRunState.DRAINING,
            ClusterRunState.CANCELLED, ClusterRunState.FAILED,
        ),
        ClusterRunState.ASKING_USER to setOf(
            ClusterRunState.RUNNING, ClusterRunState.VERIFYING, ClusterRunState.PAUSED, ClusterRunState.DRAINING,
            ClusterRunState.CANCELLED, ClusterRunState.FAILED,
        ),
        ClusterRunState.VERIFYING to setOf(
            ClusterRunState.RUNNING, ClusterRunState.PAUSED, ClusterRunState.ASKING_USER,
            ClusterRunState.SYNTHESIZING, ClusterRunState.DRAINING, ClusterRunState.FAILED,
        ),
        ClusterRunState.SYNTHESIZING to setOf(
            ClusterRunState.COMPLETED, ClusterRunState.FAILED, ClusterRunState.DRAINING,
        ),
        ClusterRunState.DRAINING to setOf(
            ClusterRunState.COMPLETED, ClusterRunState.CANCELLED, ClusterRunState.FAILED,
        ),
        ClusterRunState.COMPLETED to emptySet(),
        ClusterRunState.CANCELLED to emptySet(),
        ClusterRunState.FAILED to emptySet(),
    )

    fun canTransition(from: ClusterRunState, to: ClusterRunState): Boolean {
        if (from.isTerminal || from == to) return false
        return transitions[from]?.contains(to) == true
    }

    fun transition(from: ClusterRunState, to: ClusterRunState): Transition {
        if (from.isTerminal) return Transition(from, to, false, "terminal_state")
        if (from == to) return Transition(from, to, false, "same_state")
        if (!canTransition(from, to)) return Transition(from, to, false, "illegal_transition")
        return Transition(from, to, true)
    }

    /**
     * 取消路径：在途态先进 DRAINING 再 CANCELLED；尚未启动的态直接 CANCELLED；
     * 终态不可取消。一步直达 CANCELLED（跳过 DRAINING）是非法迁移。
     */
    fun cancelPath(from: ClusterRunState): List<ClusterRunState> = when {
        from.isTerminal -> emptyList()
        from.isActive -> listOf(ClusterRunState.DRAINING, ClusterRunState.CANCELLED)
        else -> listOf(ClusterRunState.CANCELLED)
    }

    /** 八相到运行态的投影：ARBITRATE 仍在收尾判定，与 SYNTHESIZE 同归 SYNTHESIZING */
    fun stateForPhase(phase: CognitionPhase): ClusterRunState = when (phase) {
        CognitionPhase.EXECUTE -> ClusterRunState.RUNNING
        CognitionPhase.VERIFY -> ClusterRunState.VERIFYING
        CognitionPhase.ARBITRATE, CognitionPhase.SYNTHESIZE -> ClusterRunState.SYNTHESIZING
        else -> ClusterRunState.PLANNING
    }
}
