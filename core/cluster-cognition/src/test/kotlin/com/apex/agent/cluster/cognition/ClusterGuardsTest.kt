package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ClusterSubTask
import com.apex.agent.cluster.model.ContractBlock
import com.apex.agent.cluster.model.DeviceTier
import com.apex.agent.cluster.model.ThermalStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClusterGuardsTest {

    private fun sub(id: String, deps: List<String> = emptyList(), files: List<String> = emptyList()) = ClusterSubTask(
        id = id,
        taskId = "t-1",
        assignee = "slot-$id",
        objective = "实现 $id",
        contract = ContractBlock(subTaskId = id, fileOwnership = files),
        idempotencyKey = "key-$id",
        dependsOn = deps,
    )

    @Test
    fun topoOrderFollowsDeclarationAndDetectsCycle() {
        val graph = SubTaskGraph(listOf(sub("c", deps = listOf("a")), sub("a")))
        assertEquals(listOf("a", "c"), graph.topoOrder())
        assertFalse(graph.hasCycle())
        val cyclic = SubTaskGraph(listOf(sub("a", deps = listOf("b")), sub("b", deps = listOf("a"))))
        assertTrue(cyclic.hasCycle())
        assertEquals(0, cyclic.topoOrder().size)
    }

    @Test
    fun readyReleasesOnlyWhoseDependenciesCompleted() {
        val graph = SubTaskGraph(listOf(sub("a"), sub("c", deps = listOf("a"))))
        assertEquals(listOf("a"), graph.ready(emptySet()).map { it.id })
        assertEquals(listOf("c"), graph.ready(setOf("a")).map { it.id })
        assertTrue(graph.ready(setOf("a", "c")).isEmpty())
    }

    @Test
    fun densityAndMissingDependencies() {
        val graph = SubTaskGraph(listOf(sub("a"), sub("c", deps = listOf("a", "ghost"))))
        assertEquals(1.0, graph.dependencyDensity.toDouble(), 0.0001)
        assertEquals(listOf("c" to "ghost"), graph.missingDependencies())
    }

    @Test
    fun overlappingOwnershipRejectsParallel() {
        val graph = SubTaskGraph(
            listOf(
                sub("a", files = listOf("core/auth/")),
                sub("c", deps = listOf("a"), files = listOf("core/auth/Login.kt")),
                sub("d", deps = listOf("a"), files = listOf("core/ui/")),
            ),
        )
        assertEquals(listOf("a" to "c"), graph.overlappingPairs())
        val audit = DisjointAudit.audit(graph)
        assertFalse(audit.allowParallel)
        assertEquals(1, audit.overlappingPairs.size)
        val clean = SubTaskGraph(listOf(sub("a", files = listOf("core/auth/")), sub("d", files = listOf("core/ui/"))))
        assertTrue(DisjointAudit.audit(clean).allowParallel)
        assertEquals(0.0, clean.fileOwnershipOverlap().toDouble(), 0.0001)
    }

    @Test
    fun forkBuilderScrubsSecretsAndHashesIncludedContext() {
        val secret = "pass" + "word=" + "hunter" + "2"
        val bundle = ContextForkBuilder.build(
            fromCheckpointId = "cp-1",
            readFiles = listOf("core/a/A.kt", secret),
            confirmedFacts = listOf("A 的单测通过"),
            artifactRefs = listOf("art-1"),
        )
        assertEquals(listOf("core/a/A.kt"), bundle.fork.readFiles)
        assertEquals(1, bundle.scrubbedSecrets)
        assertTrue(bundle.proof.allTrue)
        assertEquals(bundle.fork.hashOfIncludedContext, bundle.proof.hashOfIncludedContext)
        assertEquals(64, bundle.fork.hashOfIncludedContext.length)
        assertTrue(SecretScrubber.containsSecret("gh" + "p_" + "a".repeat(20)))
        assertFalse(SecretScrubber.containsSecret("core/a/A.kt"))
    }

    @Test
    fun thermalAndDeviceClassPolicy() {
        assertEquals(2, ThermalPolicy.concurrencyCap(3, ThermalStatus.LIGHT))
        assertEquals(1, ThermalPolicy.concurrencyCap(1, ThermalStatus.LIGHT))
        assertEquals(3, ThermalPolicy.concurrencyCap(3, ThermalStatus.SEVERE))
        assertTrue(ThermalPolicy.allowsDispatch(ThermalStatus.NORMAL))
        assertFalse(ThermalPolicy.allowsDispatch(ThermalStatus.MODERATE))
        assertTrue(ThermalPolicy.shouldDrain(ThermalStatus.SEVERE))
        assertEquals(DeviceTier.T0, DeviceClassPolicy.effectiveDeviceClass(DeviceTier.T2, 15, false))
        assertEquals(DeviceTier.T2, DeviceClassPolicy.effectiveDeviceClass(DeviceTier.T2, 15, true))
        assertEquals(DeviceTier.T2, DeviceClassPolicy.effectiveDeviceClass(DeviceTier.T2, 20, false))
        assertEquals(2, DeviceClassPolicy.hotSlotLimit(DeviceTier.T1, 2))
    }

    @Test
    fun idempotencyKeyIsStableAndArgumentSensitive() {
        val first = ClusterIdempotency.key("t-1", "s-a", "execute", "{\"n\":1}")
        assertEquals(first, ClusterIdempotency.key("t-1", "s-a", "execute", "{\"n\":1}"))
        assertFalse(first == ClusterIdempotency.key("t-1", "s-a", "execute", "{\"n\":2}"))
        assertTrue(first.startsWith("t-1:s-a:execute:"))
    }
}
