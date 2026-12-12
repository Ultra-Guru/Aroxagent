package com.apex.agent.cluster.engine

import com.apex.agent.cluster.model.ClusterSubTask
import com.apex.agent.cluster.model.ContractBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 派发调度与写集审计：默认并发 4、文件归属重叠即「已串行 · 文件冲突」。 */
class ClusterSchedulerTest {

    private fun subTask(id: String, vararg ownership: String): ClusterSubTask = ClusterSubTask(
        id = id,
        taskId = "task-1",
        assignee = "slot-$id",
        objective = "完成 $id",
        contract = ContractBlock(subTaskId = id, fileOwnership = ownership.toList()),
        idempotencyKey = "key-$id",
    )

    private val disjoint: List<ClusterSubTask> = (0 until 9).map { subTask("s$it", "src/pkg$it/") }

    @Test
    fun `默认并发上限 4：9 个无重叠候选拆成 4 并行 + 5 串行`() {
        val plan = ClusterScheduler.plan(disjoint)
        assertEquals(4, plan.capacity)
        assertEquals(listOf("s0", "s1", "s2", "s3"), plan.parallel)
        assertEquals(listOf("s4", "s5", "s6", "s7", "s8"), plan.serialized)
        assertFalse(plan.fileOverlap)
        assertEquals(ClusterDisjointAudit.PARALLEL_REASON, ClusterDisjointAudit.audit(disjoint).decision)
        assertEquals(4, ClusterScheduler.DEFAULT_MAX_CONCURRENCY)
    }

    @Test
    fun `反向：并发上限被钳到 1..8，不信任调用方`() {
        val lowest = ClusterScheduler.plan(disjoint, maxConcurrency = 0)
        assertEquals(1, lowest.capacity)
        assertEquals(listOf("s0"), lowest.parallel)
        assertEquals(8, lowest.serialized.size)
        val highest = ClusterScheduler.plan(disjoint, maxConcurrency = 99)
        assertEquals(8, highest.capacity)
        assertEquals(8, highest.parallel.size)
        assertEquals(listOf("s8"), highest.serialized)
    }

    @Test
    fun `文件归属重叠即串行并给出重叠对`() {
        val audit = ClusterDisjointAudit.audit(
            listOf(subTask("s1", "src/a/"), subTask("s2", "src/a/x.kt"), subTask("s3", "docs/")),
        )
        assertEquals(listOf("s1" to "s2"), audit.overlappingPairs)
        assertFalse(audit.allowParallel)
        assertEquals(ClusterDisjointAudit.SERIAL_REASON, audit.decision)
        val plan = ClusterScheduler.plan(listOf(subTask("s1", "src/a/"), subTask("s2", "src/a/x.kt"), subTask("s3", "docs/")))
        assertTrue(plan.fileOverlap)
        assertEquals(1, plan.capacity)
        assertEquals(listOf("s1"), plan.parallel)
        assertEquals(listOf("s2", "s3"), plan.serialized)
        assertEquals("已串行 · 文件冲突", plan.reason)
    }

    @Test
    fun `反向：重叠时即便上限调到 8 也只放行第一个`() {
        val overlapping = listOf(
            subTask("s1", "app/"),
            subTask("s2", "app/src/x.kt"),
            subTask("s3", "app/"),
        )
        val plan = ClusterScheduler.plan(overlapping, maxConcurrency = 8)
        assertEquals(1, plan.capacity)
        assertEquals(1, plan.parallel.size)
        assertEquals(2, plan.serialized.size)
        assertTrue(ClusterDisjointAudit.audit(overlapping).overlapFraction > 0f)
    }

    @Test
    fun `未声明文件归属的候选视为无重叠，允许并行`() {
        val bare = listOf(subTask("s1"), subTask("s2"), subTask("s3"))
        val audit = ClusterDisjointAudit.audit(bare)
        assertTrue(audit.allowParallel)
        assertTrue(audit.overlappingPairs.isEmpty())
        assertEquals(0f, audit.overlapFraction)
        assertEquals(listOf("s1", "s2", "s3"), ClusterScheduler.plan(bare).parallel)
    }

    @Test
    fun `空候选与重复候选`() {
        val empty = ClusterScheduler.plan(emptyList())
        assertTrue(empty.parallel.isEmpty())
        assertTrue(empty.serialized.isEmpty())
        assertEquals("no_ready_subtask", empty.reason)
        assertFalse(empty.fileOverlap)
        val duplicated = ClusterScheduler.plan(listOf(subTask("s1", "a/"), subTask("s1", "a/"), subTask("s2", "b/")))
        assertEquals(listOf("s1", "s2"), duplicated.parallel)
        assertFalse("同一子任务重复出现不算文件冲突", duplicated.fileOverlap)
    }

    @Test
    fun `候选数量不足时没有串行余量`() {
        val plan = ClusterScheduler.plan(disjoint.take(3))
        assertEquals(4, plan.capacity)
        assertEquals(3, plan.parallel.size)
        assertTrue(plan.serialized.isEmpty())
    }
}
