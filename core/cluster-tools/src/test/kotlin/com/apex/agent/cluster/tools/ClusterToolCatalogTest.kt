package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.cluster.model.ClusterRoleCatalog
import com.apex.agent.cluster.model.ClusterToolGrant
import com.apex.agent.cluster.model.ClusterToolIds
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.core.tools.AgentTool
import com.apex.agent.core.tools.DefaultToolExecutor
import com.apex.agent.core.tools.DefaultToolRegistry
import com.apex.agent.core.tools.ToolArgumentException
import com.apex.agent.core.tools.ToolResult
import com.apex.agent.core.tools.ToolRisk
import com.apex.agent.core.tools.ToolSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 契约：工具类只转发给 host；槽位私有注册表按相位 / 角色 / 授权装配；授权闸 fail-closed */
class ClusterToolCatalogTest {

    private val host = RecordingHost()
    private val catalog = ClusterToolCatalog(host)
    private val now = 1_000_000L

    private val submitArgs = """{"subTaskId":"s1","uri":"a.txt","sha256":"ab"}"""

    private fun grant(
        allow: List<String> = emptyList(),
        expiresAt: Long = now + 60_000L,
        ceiling: ClusterRiskLevel = ClusterRiskLevel.CONFIRM_REQUIRED,
    ) = ClusterToolGrant(
        id = "grant-1",
        slotId = "slot-a",
        expiresAt = expiresAt,
        nonce = "nonce-1",
        allowTools = allow,
        riskCeiling = ceiling,
    )

    @Test
    fun `all 是 62 个唯一 id 的工具，元数据带 cluster 标签且 schema 可执行`() = runTest {
        val tools = catalog.all()
        assertEquals(ClusterToolIds.ALL.toSet(), tools.map { it.id }.toSet())
        assertEquals(ClusterToolIds.ALL.size, tools.size)
        for (tool in tools) {
            val spec = ClusterToolSpecs.of(tool.id) ?: error("no spec for " + tool.id)
            assertEquals(tool.id, ToolSource.CORE, tool.metadata.source)
            assertTrue(tool.id, tool.metadata.tags.contains("cluster"))
            assertEquals(tool.id, spec.family.category, tool.metadata.category)
            assertEquals(
                tool.id,
                if (spec.risk == ClusterRiskLevel.READ_ONLY) ToolRisk.LOW else ToolRisk.HIGH,
                tool.metadata.risk,
            )
            assertTrue(tool.id, tool.parametersSchema.contains("\"properties\""))
        }
        assertEquals(ClusterToolIds.UI_INTERNAL, catalog.uiInternal().map { it.id }.toSet())
        assertEquals(
            setOf(ClusterToolIds.TERMINATE, ClusterToolIds.EXPORT_EVIDENCE_PACK, ClusterToolIds.EXPORT_TRACE),
            catalog.userActions().map { it.id }.toSet(),
        )
    }

    @Test
    fun `工具类只转发：原始参数原样交给 host，坏 JSON 变字段级错误且不触达 host`() = runTest {
        val tool = catalog.all().first { it.id == ClusterToolIds.CREATE_TASK }
        val raw = """{"goal":"ship it","topology":"STAR"}"""
        assertEquals("ok:ClusterCreateTask", tool.execute(raw))
        assertEquals(listOf(ClusterToolCall(ClusterToolIds.CREATE_TASK, raw)), host.calls.toList())
        assertEquals("ok:ClusterCreateTask", tool.execute("not json"))
        assertEquals(2, host.calls.size)
        assertEquals("ship it", ClusterToolCall(ClusterToolIds.CREATE_TASK, raw).args().rawElement("goal")?.contentOrNull())
        val error = runCatching { ClusterToolCall(ClusterToolIds.GET_CAPACITY, "oops").args() }.exceptionOrNull()
        assertTrue(error is ToolArgumentException)
    }

    @Test
    fun `槽位工具面：上限 8 个，未授权整行不注册，UI 内部与用户动作永不进槽位`() = runTest {
        val userOnly = setOf(ClusterToolIds.TERMINATE, ClusterToolIds.EXPORT_TRACE, ClusterToolIds.EXPORT_EVIDENCE_PACK)
        for (phase in CognitionPhase.entries) {
            for (role in listOf(ClusterToolRoles.LEAD, ClusterToolRoles.VERIFIER, ClusterToolRoles.TERMINAL_ENGINEER, "android-expert")) {
                val slot = catalog.forSlot(role, { grant() }, phase, { null }, null, { now })
                assertTrue(slot.clusterToolIds.size <= ClusterToolCatalog.SLOT_TOOL_CAP)
                assertEquals(slot.clusterToolIds.size, slot.registry.toolCount)
                assertEquals(slot.droppedToolIds.isNotEmpty(), slot.narrowed)
                assertEquals(slot.clusterToolIds.size, slot.clusterToolIds.toSet().size)
                assertTrue(slot.clusterToolIds.none { it in userOnly || it in ClusterToolIds.UI_INTERNAL })
                assertTrue(slot.globalToolIds.isEmpty())
            }
        }
    }

    @Test
    fun `INTAKE 的 lead 拿到建任务；授权显式列出时只装配列出的工具且不收窄`() = runTest {
        val lead = catalog.forSlot(ClusterToolRoles.LEAD, { grant() }, CognitionPhase.INTAKE, { null }, null, { now })
        assertTrue(lead.clusterToolIds.contains(ClusterToolIds.CREATE_TASK))
        assertTrue(lead.clusterToolIds.contains(ClusterToolIds.READ_BLACKBOARD))
        assertTrue(
            lead.clusterToolIds.none {
                it == ClusterToolIds.ASSIGN_SLOT || it == ClusterToolIds.RUN_LOCAL_GATE || it == ClusterToolIds.VERIFY_ARTIFACT
            },
        )

        val listed = listOf(
            ClusterToolIds.READ_BLACKBOARD, ClusterToolIds.SUBMIT_ARTIFACT,
            ClusterToolIds.ASK_USER, ClusterToolIds.GET_CAPACITY,
        )
        val worker = catalog.forSlot("android-expert", { grant(allow = listed) }, CognitionPhase.EXECUTE, { null }, null, { now })
        assertEquals(listed.toSet(), worker.clusterToolIds.toSet())
        assertFalse(worker.narrowed)

        val delegate = catalog.forSlot("android-expert", { grant() }, CognitionPhase.DELEGATE, { null }, null, { now })
        assertFalse(delegate.clusterToolIds.contains(ClusterToolIds.DISPATCH))
        assertFalse(delegate.clusterToolIds.contains(ClusterToolIds.ASSIGN_SLOT))
    }

    @Test
    fun `授权闸：只读放行，需确认默认拒绝，过期与风险上限一律拒绝，host 不被调用`() = runTest {
        val listed = listOf(ClusterToolIds.GET_CAPACITY, ClusterToolIds.SUBMIT_ARTIFACT)
        val allowed = catalog.forSlot(
            "android-expert", { grant(allow = listed) }, CognitionPhase.EXECUTE, { null }, null, { now }, confirm = { true },
        )
        assertTrue(allowed.executor.execute(ClusterToolIds.SUBMIT_ARTIFACT, "{}").startsWith("Error: invalid argument"))
        assertEquals("ok:ClusterGetCapacity", allowed.executor.execute(ClusterToolIds.GET_CAPACITY, "{}"))
        assertEquals("ok:ClusterSubmitArtifact", allowed.executor.execute(ClusterToolIds.SUBMIT_ARTIFACT, submitArgs))
        assertEquals(2, host.calls.size)

        val denied = catalog.forSlot("android-expert", { grant(allow = listed) }, CognitionPhase.EXECUTE, { null }, null, { now })
        assertEquals("ok:ClusterGetCapacity", denied.executor.execute(ClusterToolIds.GET_CAPACITY, "{}"))
        assertTrue(denied.executor.execute(ClusterToolIds.SUBMIT_ARTIFACT, submitArgs).startsWith("Error: permission denied"))
        assertEquals(3, host.calls.size)

        val expired = catalog.forSlot(
            "android-expert", { grant(allow = listed, expiresAt = now) }, CognitionPhase.EXECUTE, { null }, null, { now }, confirm = { true },
        )
        assertTrue(expired.executor.execute(ClusterToolIds.GET_CAPACITY, "{}").startsWith("Error: permission denied"))
        assertTrue(expired.executor.execute(ClusterToolIds.SUBMIT_ARTIFACT, submitArgs).startsWith("Error: permission denied"))

        val ceiling = catalog.forSlot(
            "android-expert",
            { grant(allow = listed, ceiling = ClusterRiskLevel.READ_ONLY) },
            CognitionPhase.EXECUTE, { null }, null, { now }, confirm = { true },
        )
        assertEquals("ok:ClusterGetCapacity", ceiling.executor.execute(ClusterToolIds.GET_CAPACITY, "{}"))
        assertTrue(ceiling.executor.execute(ClusterToolIds.SUBMIT_ARTIFACT, submitArgs).startsWith("Error: permission denied"))
        assertEquals(4, host.calls.size)
    }

    @Test
    fun `审计钩子记下每次判定；审计写失败即阻断`() = runTest {
        val listed = listOf(ClusterToolIds.GET_CAPACITY, ClusterToolIds.SUBMIT_ARTIFACT)
        val decisions = mutableListOf<String>()
        val audit = ClusterToolAudit { _, decision, _ -> decisions.add(decision) }
        val slot = catalog.forSlot(
            "android-expert", { grant(allow = listed) }, CognitionPhase.EXECUTE, { null }, null, { now }, audit = audit,
        )
        slot.executor.execute(ClusterToolIds.GET_CAPACITY, "{}")
        slot.executor.execute(ClusterToolIds.SUBMIT_ARTIFACT, submitArgs)
        assertEquals(listOf(ClusterGrantDecisions.ALLOW, ClusterGrantDecisions.DENY_UNCONFIRMED), decisions.toList())

        val broken = ClusterToolAudit { _, _, _ -> throw IllegalStateException("disk full") }
        val blocked = catalog.forSlot(
            "android-expert", { grant(allow = listed) }, CognitionPhase.EXECUTE, { null }, null, { now }, audit = broken,
        )
        assertTrue(blocked.executor.execute(ClusterToolIds.GET_CAPACITY, "{}").startsWith("Error: permission denied"))
        assertEquals(1, host.calls.size)
    }

    @Test
    fun `角色卡里的通用工具经委托执行，不经过集群 host`() = runTest {
        val source = DefaultToolRegistry()
        source.register(fakeReadTool)
        val globalExecutor = DefaultToolExecutor(source)
        val role = "android-expert"
        val expected = (ClusterRoleCatalog.find(role)?.allowedTools ?: emptyList())
            .filter { !ClusterToolIds.isClusterTool(it) && it == "Read" }
        val slot = catalog.forSlot(role, { grant() }, CognitionPhase.EXECUTE, { id -> source.getTool(id) }, globalExecutor, { now })
        assertEquals(expected.toSet(), slot.globalToolIds.toSet())
        assertEquals(slot.clusterToolIds.size + slot.globalToolIds.size, slot.registry.toolCount)
        for (id in expected) assertEquals("read:{}", slot.executor.execute(id, "{}"))
        assertTrue(host.calls.isEmpty())
    }
}

private class RecordingHost : ClusterToolHost {
    val calls = mutableListOf<ClusterToolCall>()

    override suspend fun invoke(call: ClusterToolCall): ToolResult {
        calls.add(call)
        return ToolResult.ok("ok:" + call.toolId)
    }
}

private val fakeReadTool = object : AgentTool {
    override val id = "Read"
    override val name = "Read"
    override val description = "Fake Read used only by ClusterToolCatalogTest"
    override val parametersSchema = "{}"
    override suspend fun execute(arguments: String): String = "read:" + arguments
}
