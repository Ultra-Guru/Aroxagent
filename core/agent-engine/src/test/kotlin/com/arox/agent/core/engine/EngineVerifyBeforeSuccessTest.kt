package com.arox.agent.core.engine

import com.arox.agent.core.llm.LlmClient
import com.arox.agent.core.llm.LlmMessage
import com.arox.agent.core.llm.LlmResponse
import com.arox.agent.core.llm.LlmStreamChunk
import com.arox.agent.core.llm.ToolCall
import com.arox.agent.core.llm.ToolChoiceSpec
import com.arox.agent.core.llm.ToolDefinition
import com.arox.agent.core.tools.AgentTool
import com.arox.agent.core.tools.DefaultToolExecutor
import com.arox.agent.core.tools.ToolAnnotations
import com.arox.agent.core.tools.ToolMetadata
import com.arox.agent.core.tools.ToolRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引擎级行为：改完文件没有任何后续动作就以纯文本收尾 → 催促一次（行为约束从
 * 提示词改为代码强制，编号 E3）。催促后模型补一次验证调用则正常收尾；每任务
 * 至多催促一次；最后一轮不催；Agent 模式的 Write 不在跟踪范围内。
 */
class EngineVerifyBeforeSuccessTest {

    /** 逐轮脚本化 client：每轮返回一批 tool_calls，空批次 = 以纯文本收尾。 */
    private class ScriptedClient(private val rounds: List<List<ToolCall>>) : LlmClient {
        var calls = 0

        override suspend fun chat(
            messages: List<LlmMessage>,
            tools: List<ToolDefinition>,
            temperature: Float,
            maxTokens: Int
        ): LlmResponse = LlmResponse(content = "")

        override fun chatStream(
            messages: List<LlmMessage>,
            tools: List<ToolDefinition>,
            temperature: Float,
            maxTokens: Int
        ): Flow<LlmStreamChunk> = chatStream(messages, tools, temperature, maxTokens, null)

        override fun chatStream(
            messages: List<LlmMessage>,
            tools: List<ToolDefinition>,
            temperature: Float,
            maxTokens: Int,
            toolChoice: ToolChoiceSpec?
        ): Flow<LlmStreamChunk> = flow {
            val batch = rounds.getOrElse(calls++) { emptyList() }
            if (batch.isEmpty()) {
                emit(LlmStreamChunk(content = FINAL_TEXT, isFinish = true))
            } else {
                emit(LlmStreamChunk(toolCalls = batch, isFinish = true))
            }
        }
    }

    /** 总是成功的假工具（注解决定只读与否）。 */
    private class OkTool(
        override val id: String,
        private val readOnly: Boolean
    ) : AgentTool {
        var executions = 0

        override val name = "Ok $id"
        override val description = "Ok tool $id"
        override val parametersSchema = """{"type":"object","properties":{}}"""

        override val metadata: ToolMetadata = ToolMetadata.meta(id) {
            annotations(
                if (readOnly) {
                    ToolAnnotations.readOnly()
                } else {
                    ToolAnnotations(
                        readOnlyHint = false,
                        destructiveHint = false,
                        idempotentHint = true,
                        openWorldHint = false
                    )
                }
            )
        }

        override suspend fun execute(arguments: String): String {
            executions++
            return "ok from $id"
        }
    }

    private class FakeRegistry(tools: List<AgentTool>) : ToolRegistry {
        private val map = linkedMapOf<String, AgentTool>()
        init { tools.forEach { map[it.id] = it } }
        override fun register(tool: AgentTool) { map[tool.id] = tool }
        override fun unregister(toolId: String) { map.remove(toolId) }
        override fun getTool(toolId: String): AgentTool? = map[toolId]
        override fun getAllTools(): List<AgentTool> = map.values.toList()
        override fun getToolDefinitions(): List<ToolDefinition> =
            map.values.map { ToolDefinition(it.id, it.description, it.parametersSchema) }
    }

    private companion object {
        const val FINAL_TEXT = "all done"
    }

    private fun call(id: String, name: String) = ToolCall(id, name, "{}")

    private fun nudgeCount(engine: ApexAgentEngine): Int =
        engine.conversationHistory.count {
            it is LlmMessage.System && it.content.startsWith("[VERIFY BEFORE FINISHING]")
        }

    private fun engineOf(
        client: LlmClient,
        vararg tools: AgentTool,
        maxIterations: Int = 8
    ): ApexAgentEngine {
        val registry = FakeRegistry(tools.toList())
        return ApexAgentEngine(
            llmClient = client,
            toolRegistry = registry,
            toolExecutor = DefaultToolExecutor(registry),
            config = AgentConfig(
                mode = AgentMode.BUILD,
                thinkingLevel = ThinkingLevel.NONE,
                maxIterations = maxIterations
            )
        )
    }

    @Test
    fun `edit then immediate final answer is nudged once and then finishes`() = runTest {
        val edit = OkTool("CodeEdit", readOnly = false)
        val read = OkTool("CodeRead", readOnly = true)
        val client = ScriptedClient(
            listOf(listOf(call("c1", "CodeEdit")), emptyList(), listOf(call("c2", "CodeRead")), emptyList())
        )
        val engine = engineOf(client, edit, read)

        val events = engine.execute("go").toList()

        assertEquals(1, edit.executions)
        assertEquals("the nudge makes the model verify once", 1, read.executions)
        assertEquals(1, nudgeCount(engine))
        // 催促轮与最终轮都以 ResponseComplete 收口（UI 不拼泡）
        assertEquals(2, events.count { it is AgentEvent.ResponseComplete })
        // 位置纪律：催促 System 落在「本轮回答」Assistant 之后，不插进任何 tool 块中间
        val history = engine.conversationHistory
        val nudgeIdx = history.indexOfFirst {
            it is LlmMessage.System && it.content.startsWith("[VERIFY BEFORE FINISHING]")
        }
        assertTrue(nudgeIdx > 0)
        assertTrue("nudge must follow the model's own final text", history[nudgeIdx - 1] is LlmMessage.Assistant)
        assertTrue(
            "nudge must come after the first edit's result",
            nudgeIdx > history.indexOfFirst { it is LlmMessage.ToolResult }
        )
    }

    @Test
    fun `a check call after the edit avoids the nudge`() = runTest {
        val edit = OkTool("CodeEdit", readOnly = false)
        val check = OkTool("CodeCheck", readOnly = true)
        val client = ScriptedClient(listOf(listOf(call("c1", "CodeEdit")), listOf(call("c2", "CodeCheck")), emptyList()))
        val engine = engineOf(client, edit, check)

        val events = engine.execute("go").toList()

        assertEquals(0, nudgeCount(engine))
        assertEquals(1, events.count { it is AgentEvent.ResponseComplete })
    }

    @Test
    fun `nudge happens at most once per task`() = runTest {
        val edit = OkTool("CodeEdit", readOnly = false)
        val client = ScriptedClient(listOf(listOf(call("c1", "CodeEdit")), emptyList(), emptyList(), emptyList()))
        val engine = engineOf(client, edit)

        val events = engine.execute("go").toList()

        assertEquals(1, nudgeCount(engine))
        // 催促后仍以文本收尾 = 合法收尾：共两轮文本（催促轮 + 最终轮）
        assertEquals(2, events.count { it is AgentEvent.ResponseComplete })
    }

    @Test
    fun `no nudge on the last iteration`() = runTest {
        val edit = OkTool("CodeEdit", readOnly = false)
        val client = ScriptedClient(listOf(listOf(call("c1", "CodeEdit")), emptyList()))
        val engine = engineOf(client, edit, maxIterations = 2)

        val events = engine.execute("go").toList()

        assertEquals(0, nudgeCount(engine))
        assertEquals(1, events.count { it is AgentEvent.ResponseComplete })
    }

    @Test
    fun `agent-mode Write does not trigger the nudge`() = runTest {
        val write = OkTool("Write", readOnly = false)
        val client = ScriptedClient(listOf(listOf(call("c1", "Write")), emptyList()))
        val engine = engineOf(client, write)

        engine.execute("go").toList()

        assertEquals(0, nudgeCount(engine))
    }
}
