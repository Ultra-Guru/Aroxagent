package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ClusterTraceKind
import com.apex.agent.cluster.model.CognitionPhase

/** 认知决策轨迹事件：只记决策摘要（进详情 / 审计流，不进主流） */
data class CognitionTraceEvent(
    val seq: Long,
    val correlationId: String,
    val taskId: String,
    val slotId: String?,
    val phase: CognitionPhase,
    val kind: ClusterTraceKind,
    val summary: String,
    val at: Long,
)

/** 相位切换记录：从哪个相位、为什么切、切换时的 token 用量 */
data class CognitionPhaseTransition(
    val from: CognitionPhase,
    val to: CognitionPhase,
    val reason: String,
    val tokens: Long,
    val at: Long,
)

/** 轨迹落点：由 app 层决定写审计表还是推详情流，认知模块不依赖具体存储 */
interface CognitionTraceSink {
    suspend fun emit(event: CognitionTraceEvent)

    suspend fun transition(transition: CognitionPhaseTransition)
}
