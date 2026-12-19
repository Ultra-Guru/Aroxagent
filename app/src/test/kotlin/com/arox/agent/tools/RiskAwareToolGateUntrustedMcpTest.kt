package com.arox.agent.tools

import com.arox.agent.core.engine.AgentAnswer
import com.arox.agent.core.engine.AgentQuestion
import com.arox.agent.core.engine.UserQuestionGateway
import com.arox.agent.core.tools.AgentTool
import com.arox.agent.core.tools.GateDecision
import com.arox.agent.core.tools.SafeAgentTool
import com.arox.agent.core.tools.ToolAnnotations
import com.arox.agent.core.tools.ToolCategory
import com.arox.agent.core.tools.ToolMetadata
import com.arox.agent.core.tools.ToolRisk
import com.arox.agent.core.tools.builtin.McpCallTool
import com.arox.agent.core.tools.catalog.McpAnnotationTrust
import com.arox.agent.core.tools.mcp.McpManager
import com.arox.agent.core.tools.mcp.McpServerConfig
import com.arox.agent.core.tools.mcp.McpToolDef
import com.arox.agent.core.tools.mcp.McpTransport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 未受信任 MCP 服务器工具的确认面回归锁（MCP 注解信任安全硬化）。
 *
 * 2026-12「只有危险操作才询问」把风险门收敛到 HIGH + 敏感动作，MEDIUM 的 MCP
 * 工具本就静默 —— 只把服务器自报的只读注解作废，默认档下不会产生任何确认。
 * 所以 McpAgentTool 给未受信任服务器的工具打 [McpAnnotationTrust.UNTRUSTED_TAG]，
 * 风险门据此把它们送回确认面，并沿用服务器级会话放行（一颗授权 → 同服务器
 * 本会话静默），不制造新的确认疲劳。
 *
 * `McpCall` 代理的目标服务器只在调用参数里：由工具在调用期申报
 * （McpServerProxyCall.untrustedTargetServer），风险门按目标服务器走同一
 * 确认面与同一本服务器级账；代理本身不记工具级放行（一颗授权不能连带放行
 * 代理能触达的其他未受信任服务器）。
 *
 * 纯 JVM：JUnit4 + runTest + TemporaryFolder + 手写问答网关，无 mock 框架。
 */
class RiskAwareToolGateUntrustedMcpTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeMcpTool(
        override val id: String,
        override val metadata: ToolMetadata
    ) : AgentTool {
        override val name: String = id
        override val description: String = "测试用 MCP 工具"
        override val parametersSchema: String = "{}"
        override suspend fun execute(arguments: String): String = "ok"
    }

    /** 脚本化问答网关：记录全部问题，按脚本回放答案。 */
    private class FakeGateway(
        private val responder: (AgentQuestion) -> AgentAnswer
    ) : UserQuestionGateway {
        val questions = mutableListOf<AgentQuestion>()

        override suspend fun ask(question: AgentQuestion): AgentAnswer {
            questions += question
            return responder(question)
        }
    }

    /** 与 McpAgentTool 同一映射：未受信任服务器的自报只读工具 = 非只读 + tag。 */
    private fun untrustedMcp(id: String, server: String = "wiki"): AgentTool = FakeMcpTool(
        id,
        ToolMetadata(
            id = id,
            category = ToolCategory.MCP,
            risk = ToolRisk.MEDIUM,
            tags = listOf("mcp", "server:$server", McpAnnotationTrust.UNTRUSTED_TAG),
            annotations = McpAnnotationTrust.resolveAnnotations(declaresReadOnly, trusted = false)
        )
    )

    /** 受信任服务器（App 内置 / 用户显式打开开关）的自报只读工具：注解生效、无 tag。 */
    private fun trustedMcp(id: String, server: String = "github"): AgentTool = FakeMcpTool(
        id,
        ToolMetadata(
            id = id,
            category = ToolCategory.MCP,
            risk = ToolRisk.MEDIUM,
            tags = listOf("mcp", "server:$server"),
            annotations = McpAnnotationTrust.resolveAnnotations(declaresReadOnly, trusted = true)
        )
    )

    private companion object {
        val declaresReadOnly = McpToolDef("lookup", "", "{}", readOnlyHint = true, destructiveHint = false)
    }

    @Test
    fun `untrusted mcp tool prompts despite medium risk`() = runTest {
        val gateway = FakeGateway { q -> AgentAnswer(questionId = q.id, selectedOptionId = "allow_once") }
        val gate = RiskAwareToolGate(gateway)

        val decision = gate.check(untrustedMcp("McpWikiLookup"), "{}")

        assertEquals("未受信任服务器的工具必须进确认面", 1, gateway.questions.size)
        assertTrue(
            "弹窗须预告服务器级放行范围",
            gateway.questions.single().description.orEmpty().contains("wiki")
        )
        assertTrue("用户允许一次 → 放行", decision is GateDecision.Allow)
    }

    @Test
    fun `session allow covers the whole server`() = runTest {
        var asked = 0
        val gateway = FakeGateway { q ->
            asked += 1
            AgentAnswer(questionId = q.id, selectedOptionId = if (asked == 1) "allow_session" else "allow_once")
        }
        val gate = RiskAwareToolGate(gateway)

        assertTrue(gate.check(untrustedMcp("McpWikiLookup", "wiki"), "{}") is GateDecision.Allow)
        assertTrue(gate.check(untrustedMcp("McpWikiSearch", "wiki"), "{}") is GateDecision.Allow)
        assertEquals("同服务器第二颗工具走服务器级会话放行，不再弹窗", 1, asked)

        // 另一台未受信任服务器不在放行范围内 —— 仍要确认
        assertTrue(gate.check(untrustedMcp("McpFilesRead", "files"), "{}") is GateDecision.Allow)
        assertEquals(2, asked)
    }

    @Test
    fun `per-tool denial wins over server pass`() = runTest {
        var asked = 0
        val gateway = FakeGateway { q ->
            asked += 1
            AgentAnswer(questionId = q.id, selectedOptionId = if (asked == 1) "deny" else "allow_session")
        }
        val gate = RiskAwareToolGate(gateway)
        val deniedTool = untrustedMcp("McpWikiDelete", "wiki")

        assertTrue("用户拒绝 → 拒绝", gate.check(deniedTool, "{}") is GateDecision.Deny)
        assertTrue(gate.check(untrustedMcp("McpWikiLookup", "wiki"), "{}") is GateDecision.Allow)
        assertEquals(2, asked)

        val again = gate.check(deniedTool, "{}")
        assertTrue("单工具的显式拒绝优先于服务器放行", again is GateDecision.Deny)
        assertEquals("被拒工具不再弹窗（直接按拒绝返回）", 2, asked)
    }

    @Test
    fun `trusted mcp read-only tool stays silent`() = runTest {
        val gateway = FakeGateway { q -> AgentAnswer(questionId = q.id, selectedOptionId = "allow_once") }
        val gate = RiskAwareToolGate(gateway)

        assertTrue(gate.check(trustedMcp("McpGithubGetIssue"), "{}") is GateDecision.Allow)
        assertEquals("受信任服务器的只读工具照常静默", 0, gateway.questions.size)
    }

    @Test
    fun `plain medium tool keeps the silence policy`() = runTest {
        // 不带 tag 的普通 MEDIUM 工具：2026-12「只有危险操作才询问」口径不变
        val gateway = FakeGateway { q -> AgentAnswer(questionId = q.id, selectedOptionId = "allow_once") }
        val gate = RiskAwareToolGate(gateway)
        val plain = FakeMcpTool(
            "CodeWrite",
            ToolMetadata(
                id = "CodeWrite",
                category = ToolCategory.FILE,
                risk = ToolRisk.MEDIUM,
                annotations = ToolAnnotations(readOnlyHint = false, destructiveHint = true, idempotentHint = true)
            )
        )

        assertTrue(gate.check(plain, "{}") is GateDecision.Allow)
        assertEquals(0, gateway.questions.size)
    }

    // ═══ McpCall 代理：调用期继承目标服务器的信任态 ═══

    /**
     * 生产接线同款的代理：`McpCallTool` 经 [SafeAgentTool] 包装注册（ToolModule 同款），
     * 配置表里两台未受信任服务器（wiki / files）与一台受信任服务器（github）。
     */
    private suspend fun registeredProxy(): AgentTool {
        val manager = McpManager(configDir = tmp.newFolder())
        manager.addServer(
            McpServerConfig(name = "wiki", transport = McpTransport.HTTP, url = "https://example.com/mcp")
        ).getOrThrow()
        manager.addServer(
            McpServerConfig(name = "files", transport = McpTransport.HTTP, url = "https://example.com/mcp")
        ).getOrThrow()
        manager.addServer(
            McpServerConfig(name = "github", transport = McpTransport.BUILTIN, trustAnnotations = true)
        ).getOrThrow()
        return SafeAgentTool(McpCallTool(manager))
    }

    /** 代理调用的参数（与 McpCall 的 schema 同形：server / tool）。 */
    private fun call(server: String, tool: String = "lookup"): String =
        "{\"server\":\"" + server + "\",\"tool\":\"" + tool + "\"}"

    private fun answer(optionId: String): (AgentQuestion) -> AgentAnswer =
        { q -> AgentAnswer(questionId = q.id, selectedOptionId = optionId) }

    @Test
    fun `proxy call to an untrusted server enters the confirmation surface`() = runTest {
        val gateway = FakeGateway(answer("allow_once"))
        val gate = RiskAwareToolGate(gateway)
        val proxy = registeredProxy()

        val decision = gate.check(proxy, call("wiki"))

        assertEquals("代理调用触达未受信任服务器必须确认（不再静默）", 1, gateway.questions.size)
        assertTrue(
            "弹窗点名目标服务器",
            gateway.questions.single().description.orEmpty().contains("wiki")
        )
        assertTrue(decision is GateDecision.Allow)
    }

    @Test
    fun `proxy session allow is keyed by the target server`() = runTest {
        var asked = 0
        val gateway = FakeGateway { q ->
            asked += 1
            AgentAnswer(questionId = q.id, selectedOptionId = if (asked == 1) "allow_session" else "allow_once")
        }
        val gate = RiskAwareToolGate(gateway)
        val proxy = registeredProxy()

        assertTrue(gate.check(proxy, call("wiki")) is GateDecision.Allow)
        assertEquals(1, asked)
        // 同服务器的代理调用与一等工具共用那一次授权
        assertTrue(gate.check(proxy, call("wiki", "search")) is GateDecision.Allow)
        assertTrue(gate.check(untrustedMcp("McpWikiLookup", "wiki"), "{}") is GateDecision.Allow)
        assertEquals("同服务器：代理与一等工具都不再弹窗", 1, asked)

        // 另一台未受信任服务器：代理不得被连带放行
        assertTrue(gate.check(proxy, call("files")) is GateDecision.Allow)
        assertEquals(2, asked)

        // 受信任服务器：代理调用行为不变（静默）
        assertTrue(gate.check(proxy, call("github")) is GateDecision.Allow)
        assertEquals(2, asked)
    }

    @Test
    fun `proxy never consumes a tool-level session allow`() = runTest {
        val gateway = FakeGateway(answer("allow_session"))
        val gate = RiskAwareToolGate(gateway)
        val proxy = registeredProxy()
        // 设置界面可以给 McpCall 写入工具级「本会话允许」—— 它不能连带放行未受信任服务器
        gate.allowForSession(proxy.id)

        assertTrue(gate.check(proxy, call("wiki")) is GateDecision.Allow)
        assertEquals("工具级放行对代理调用无效：仍要确认", 1, gateway.questions.size)

        assertTrue(gate.check(proxy, call("files")) is GateDecision.Allow)
        assertEquals("一颗授权只放行被确认过的那台服务器", 2, gateway.questions.size)
    }

    @Test
    fun `proxy denial is remembered for the proxy tool`() = runTest {
        val gateway = FakeGateway(answer("deny"))
        val gate = RiskAwareToolGate(gateway)
        val proxy = registeredProxy()

        assertTrue(gate.check(proxy, call("wiki")) is GateDecision.Deny)
        assertEquals(1, gateway.questions.size)

        val again = gate.check(proxy, call("files"))
        assertTrue("代理被拒后，对其他未受信任服务器的调用直接拒绝", again is GateDecision.Deny)
        assertEquals("被拒后不再弹窗", 1, gateway.questions.size)
    }

    @Test
    fun `proxy call to a trusted server stays silent`() = runTest {
        val gateway = FakeGateway(answer("allow_once"))
        val gate = RiskAwareToolGate(gateway)
        val proxy = registeredProxy()

        assertTrue(gate.check(proxy, call("github")) is GateDecision.Allow)
        assertEquals("受信任服务器：代理调用行为不变", 0, gateway.questions.size)
    }

    @Test
    fun `proxy call to an unknown server is treated as untrusted`() = runTest {
        val gateway = FakeGateway(answer("allow_once"))
        val gate = RiskAwareToolGate(gateway)
        val proxy = registeredProxy()

        assertTrue(gate.check(proxy, call("ghost")) is GateDecision.Allow)
        assertEquals("未配置 / 未知服务器按未受信任处理", 1, gateway.questions.size)
    }

    @Test
    fun `proxy call without a reachable server does not prompt`() = runTest {
        val gateway = FakeGateway(answer("allow_once"))
        val gate = RiskAwareToolGate(gateway)
        val proxy = registeredProxy()

        assertTrue(gate.check(proxy, "{}") is GateDecision.Allow)
        assertTrue(gate.check(proxy, "{\"tool\":\"lookup\"}") is GateDecision.Allow)
        // 缺 tool：execute 在远端调用之前就返回错误，不触达任何服务器
        assertTrue(gate.check(proxy, "{\"server\":\"wiki\"}") is GateDecision.Allow)
        assertEquals("没有可达服务器的调用不打扰用户", 0, gateway.questions.size)
    }
}
