package com.arox.agent.tools

import com.arox.agent.core.engine.AgentAnswer
import com.arox.agent.core.engine.AgentQuestion
import com.arox.agent.core.engine.UserQuestionGateway
import com.arox.agent.core.tools.AgentTool
import com.arox.agent.core.tools.GateDecision
import com.arox.agent.core.tools.ToolAnnotations
import com.arox.agent.core.tools.ToolCategory
import com.arox.agent.core.tools.ToolMetadata
import com.arox.agent.core.tools.ToolRisk
import com.arox.agent.core.tools.catalog.McpAnnotationTrust
import com.arox.agent.core.tools.mcp.McpToolDef
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 未受信任 MCP 服务器工具的确认面回归锁（MCP 注解信任安全硬化）。
 *
 * 2026-12「只有危险操作才询问」把风险门收敛到 HIGH + 敏感动作，MEDIUM 的 MCP
 * 工具本就静默 —— 只把服务器自报的只读注解作废，默认档下不会产生任何确认。
 * 所以 McpAgentTool 给未受信任服务器的工具打 [McpAnnotationTrust.UNTRUSTED_TAG]，
 * 风险门据此把它们送回确认面，并沿用服务器级会话放行（一颗授权 → 同服务器
 * 本会话静默），不制造新的确认疲劳。
 *
 * 纯 JVM：JUnit4 + runTest + 手写问答网关，无 mock 框架。
 */
class RiskAwareToolGateUntrustedMcpTest {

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
}
