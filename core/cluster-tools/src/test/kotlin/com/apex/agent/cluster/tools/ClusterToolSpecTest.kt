package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.cluster.model.ClusterToolIds
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.core.tools.catalog.ToolTierPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 契约：授权表与 ClusterToolIds 一一对应，相位 / 角色可见性符合方案表 18–24 */
class ClusterToolSpecTest {

    private fun ids(phase: CognitionPhase, role: String): Set<String> =
        ClusterToolSpecs.forModel(phase, role).map { it.id }.toSet()

    @Test
    fun `62 个工具 id 与 ClusterToolIds 逐族一致且全部 PascalCase`() {
        val ids = ClusterToolSpecs.ALL.map { it.id }
        assertEquals(ClusterToolIds.COUNT, ids.size)
        assertEquals(ClusterToolIds.ALL.toSet(), ids.toSet())
        val byFamily = ClusterToolSpecs.ALL.groupBy({ it.family }, { it.id }).mapValues { it.value.toSet() }
        assertEquals(ClusterToolIds.TASK_GRAPH.toSet(), byFamily[ClusterToolFamily.TASK_GRAPH])
        assertEquals(ClusterToolIds.CONTEXT.toSet(), byFamily[ClusterToolFamily.CONTEXT])
        assertEquals(ClusterToolIds.COMMS.toSet(), byFamily[ClusterToolFamily.COMMS])
        assertEquals(ClusterToolIds.COGNITION.toSet(), byFamily[ClusterToolFamily.COGNITION])
        assertEquals(ClusterToolIds.VERIFY.toSet(), byFamily[ClusterToolFamily.VERIFY])
        assertEquals(ClusterToolIds.WORKSPACE.toSet(), byFamily[ClusterToolFamily.WORKSPACE])
        assertEquals(ClusterToolIds.OBSERVE.toSet(), byFamily[ClusterToolFamily.OBSERVE])
        assertTrue(ids.all { Regex("^Cluster[A-Z][A-Za-z0-9]*$").matches(it) })
        assertTrue(ClusterToolSpecs.of("Read") == null)
    }

    @Test
    fun `0 个集群工具进 CORE 常驻集`() {
        assertEquals(0, ClusterToolIds.ALL.count { it in ToolTierPolicy.CORE_TOOL_IDS })
        assertTrue(ClusterToolIds.ALL.none { ToolTierPolicy.isCore(it) })
    }

    @Test
    fun `风险只有三档：BLOCKED 仅隔离，UI 内部与用户动作各三件`() {
        assertEquals(
            listOf(ClusterToolIds.QUARANTINE),
            ClusterToolSpecs.ALL.filter { it.risk == ClusterRiskLevel.BLOCKED }.map { it.id },
        )
        assertEquals(
            ClusterToolIds.UI_INTERNAL,
            ClusterToolSpecs.ALL.filter { it.audience == ClusterToolAudience.UI_INTERNAL }.map { it.id }.toSet(),
        )
        assertEquals(
            setOf(ClusterToolIds.TERMINATE, ClusterToolIds.EXPORT_EVIDENCE_PACK, ClusterToolIds.EXPORT_TRACE),
            ClusterToolSpecs.ALL.filter { it.audience == ClusterToolAudience.USER }.map { it.id }.toSet(),
        )
        for (spec in ClusterToolSpecs.ALL) {
            if (spec.audience == ClusterToolAudience.MODEL) assertTrue(spec.id, spec.phases.isNotEmpty())
            else assertTrue(spec.id, spec.phases.isEmpty())
        }
    }

    @Test
    fun `不限角色的导航入口全相位可见，lead 专属工具对 worker 隐藏`() {
        val workerNav = listOf(ClusterToolIds.READ_BLACKBOARD, ClusterToolIds.SUBMIT_ARTIFACT, ClusterToolIds.ASK_USER)
        for (phase in CognitionPhase.entries) {
            val worker = ids(phase, "android-expert")
            assertTrue(worker.containsAll(workerNav))
            assertTrue(worker.none { it in ClusterToolIds.UI_INTERNAL })
            assertTrue(
                ClusterToolSpecs.forModel(phase, "android-expert").none { ClusterToolRoles.LEAD in it.roles },
            )
        }
    }

    @Test
    fun `相位可见性：INTAKE 不给派单与闸门，VERIFY 才给验证产物，角色工具只给对应角色`() {
        val intakeLead = ids(CognitionPhase.INTAKE, ClusterToolRoles.LEAD)
        assertTrue(intakeLead.contains(ClusterToolIds.CREATE_TASK))
        assertTrue(intakeLead.contains(ClusterToolIds.READ_BLACKBOARD))
        assertTrue(
            intakeLead.none {
                it == ClusterToolIds.ASSIGN_SLOT || it == ClusterToolIds.RUN_LOCAL_GATE || it == ClusterToolIds.VERIFY_ARTIFACT
            },
        )
        val executeLead = ids(CognitionPhase.EXECUTE, ClusterToolRoles.LEAD)
        assertTrue(executeLead.contains(ClusterToolIds.REPLAN))
        assertTrue(executeLead.contains(ClusterToolIds.RUN_LOCAL_GATE))
        // 导航入口不受相位限制：建任务在 EXECUTE 仍可见，派单只属于 DELEGATE
        assertTrue(executeLead.contains(ClusterToolIds.CREATE_TASK))
        assertTrue(executeLead.none { it == ClusterToolIds.ASSIGN_SLOT })

        val verifyVerifier = ids(CognitionPhase.VERIFY, ClusterToolRoles.VERIFIER)
        assertTrue(verifyVerifier.contains(ClusterToolIds.VERIFY_ARTIFACT))
        assertTrue(verifyVerifier.contains(ClusterToolIds.QUARANTINE))
        assertTrue(ids(CognitionPhase.VERIFY, "android-expert").none { it == ClusterToolIds.VERIFY_ARTIFACT || it == ClusterToolIds.QUARANTINE })

        val arbitrate = ids(CognitionPhase.ARBITRATE, ClusterToolRoles.ARBITER)
        assertTrue(arbitrate.contains(ClusterToolIds.VOTE))
        assertTrue(arbitrate.contains(ClusterToolIds.ARBITRATE))
        assertTrue(ids(CognitionPhase.ARBITRATE, "android-expert").none { it == ClusterToolIds.VOTE })

        assertTrue(ids(CognitionPhase.EXECUTE, ClusterToolRoles.TERMINAL_ENGINEER).contains(ClusterToolIds.RUN_REMOTE_COMMAND))
        assertFalse(ids(CognitionPhase.EXECUTE, "android-expert").contains(ClusterToolIds.RUN_REMOTE_COMMAND))
    }

    @Test
    fun `用户动作与 UI 内部工具不进任何相位的模型工具面`() {
        val userOnly = setOf(ClusterToolIds.TERMINATE, ClusterToolIds.EXPORT_TRACE, ClusterToolIds.EXPORT_EVIDENCE_PACK)
        for (phase in CognitionPhase.entries) {
            for (role in listOf(ClusterToolRoles.LEAD, ClusterToolRoles.VERIFIER, ClusterToolRoles.USER)) {
                val visible = ids(phase, role)
                assertTrue(visible.none { it in userOnly || it in ClusterToolIds.UI_INTERNAL })
            }
        }
    }
}
