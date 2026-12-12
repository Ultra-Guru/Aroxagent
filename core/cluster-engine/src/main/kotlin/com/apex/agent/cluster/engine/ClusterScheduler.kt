package com.apex.agent.cluster.engine

import com.apex.agent.cluster.cognition.DisjointAudit
import com.apex.agent.cluster.cognition.SubTaskGraph
import com.apex.agent.cluster.model.ClusterSubTask
import kotlinx.serialization.Serializable

/** disjoint audit 报告：写集交集与派发裁决 */
data class DisjointReport(
    val overlappingPairs: List<Pair<String, String>>,
    val overlapFraction: Float,
    val allowParallel: Boolean,
    val decision: String,
)

/**
 * 写集交集审计（方案 §13，V3 的 ClusterDisjointAudit 继续有效）：
 * `ContractBlock.fileOwnership` 是唯一真源，任何一对重叠即拒绝并行、降级为串行。
 */
object ClusterDisjointAudit {
    const val SERIAL_REASON: String = "已串行 · 文件冲突"
    const val PARALLEL_REASON: String = "无文件归属重叠 · 允许并行"

    fun audit(subTasks: List<ClusterSubTask>): DisjointReport {
        val result = DisjointAudit.audit(SubTaskGraph(subTasks))
        return DisjointReport(
            overlappingPairs = result.overlappingPairs,
            overlapFraction = result.overlapFraction,
            allowParallel = result.allowParallel,
            decision = if (result.allowParallel) PARALLEL_REASON else SERIAL_REASON,
        )
    }
}

/** 派发计划：并行批 + 串行余量 + 容量 + 裁决原因 */
@Serializable
data class DispatchPlan(
    val parallel: List<String>,
    val serialized: List<String>,
    val capacity: Int,
    val fileOverlap: Boolean,
    val reason: String,
)

/**
 * 派发调度器：默认并发上限 4（钳制 1..8）；候选子任务的文件归属两两重叠时
 * 只放行第一个，其余转串行（「已串行 · 文件冲突」）。
 */
object ClusterScheduler {
    const val DEFAULT_MAX_CONCURRENCY: Int = 4
    const val MIN_CONCURRENCY: Int = 1
    const val MAX_CONCURRENCY: Int = 8

    fun plan(candidates: List<ClusterSubTask>, maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY): DispatchPlan {
        val capacity = maxConcurrency.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
        if (candidates.isEmpty()) {
            return DispatchPlan(emptyList(), emptyList(), capacity, false, "no_ready_subtask")
        }
        val distinct = candidates.distinctBy { it.id }
        val audit = ClusterDisjointAudit.audit(distinct)
        if (!audit.allowParallel) {
            return DispatchPlan(
                parallel = listOf(distinct.first().id),
                serialized = distinct.drop(1).map { it.id },
                capacity = 1,
                fileOverlap = true,
                reason = ClusterDisjointAudit.SERIAL_REASON,
            )
        }
        return DispatchPlan(
            parallel = distinct.take(capacity).map { it.id },
            serialized = distinct.drop(capacity).map { it.id },
            capacity = capacity,
            fileOverlap = false,
            reason = "并行派发 · 容量 $capacity",
        )
    }
}
