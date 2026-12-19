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
 * 引擎级行为：重复失败调用闸门（行为约束从提示词改为代码强制，编号 E2）。
 *
 * - 非幂等工具的同一条调用连续失败两次后，第三次**不再执行**，直接回一条
 *   结构化失败；每个调用都仍有配对的 ToolResult（400 根因防线）；
 * - 只读工具不经此门（轮询类重复调用合法）；
 * - 中间有任何一次成功，连败窗口清空，允许重试。
 */
class EngineFailingCallGateTest {

    /** 逐轮脚本化 client：每轮返回一批 tool_calls，脚本耗尽后回文本收尾。 */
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
                emit(LlmStreamChunk(content = "done", isFinish = true))
            } else {
                emit(LlmStreamChunk(toolCalls = batch, isFinish = true))
            }
        }
    }

    /** 可脚本的假工具：计数真实执行次数并返回固定结果；注解决定是否经过闸门。 */
    private class ScriptedTool(
        override val id: String,
        private val result: String,
        private val readOnly: Boolean
    ) : AgentTool {
        var executions = 0

        override val name = "Scripted $id"
        override val description = "Scripted tool $id"
        override val parametersSchema = """{"type":"object","properties":{}}"""

        override val metadata: ToolMetadata = ToolMetadata.meta(id) {
            annotations(
                if (readOnly) {
                    ToolAnnotations.readOnly()
                } else {
                    ToolAnnotations(
                        readOnlyHint = false,
                        destructiveHint = true,
                        idempotentHint = false,
                        openWorldHint = false
                    )
                }
            )
        }

        override suspend fun execute(arguments: String): String {
            executions++
            return result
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

    /** 失败的非幂等工具（id 取 CORE 集合里的名字，保证进工具计划）。 */
    private fun failingWrite() = ScriptedTool("Write", "Error: boom from Write", readOnly = false)

    /** 失败的只读工具。 */
    private fun failingRead() = ScriptedTool("Read", "Error: nothing yet", readOnly = true)

    private val config = AgentConfig(
        mode = AgentMode.BUILD,
        thinkingLevel = ThinkingLevel.NONE,
        maxIterations = 8
    )

    private fun call(id: String, name: String, arguments: String = """{"cmd":"make"}""") =
        ToolCall(id, name, arguments)

    private fun engineOf(
        client: LlmClient,
        vararg tools: AgentTool,
        config: AgentConfig = this.config,
        resilience: EngineResilienceGuard = EngineResilienceGuard()
    ): ApexAgentEngine {
        val registry = FakeRegistry(tools.toList())
        return ApexAgentEngine(
            llmClient = client,
            toolRegistry = registry,
            toolExecutor = DefaultToolExecutor(registry),
            config = config,
            resilience = resilience
        )
    }

    @Test
    fun `third identical failing non-idempotent call is not executed`() = runTest {
        val failing = failingWrite()
        val client = ScriptedClient(
            listOf(listOf(call("c1", "Write")), listOf(call("c2", "Write")), listOf(call("c3", "Write")))
        )
        val engine = engineOf(client, failing)

        val events = engine.execute("go").toList()

        assertEquals("first two attempts really execute", 2, failing.executions)
        val completes = events.filterIsInstance<AgentEvent.ToolCallComplete>()
        assertEquals(listOf("c1", "c2", "c3"), completes.map { it.callId })
        assertTrue(completes.none { it.success })
        assertTrue(
            completes.last().output,
            completes.last().output.startsWith("Error: repeated failure")
        )
        assertTrue(completes.last().output, completes.last().output.contains("NOT executed again"))
        // 配对不变量：Assistant 的每个调用 id 恰有一个 ToolResult
        val results = engine.conversationHistory.filterIsInstance<LlmMessage.ToolResult>()
        assertEquals(listOf("c1", "c2", "c3"), results.map { it.toolCallId })
        assertEquals(0, events.count { it is AgentEvent.Error })
    }

    @Test
    fun `read-only tools are exempt from the gate`() = runTest {
        val failing = failingRead()
        val client = ScriptedClient(
            listOf(listOf(call("c1", "Read")), listOf(call("c2", "Read")), listOf(call("c3", "Read")))
        )
        val engine = engineOf(client, failing)

        val events = engine.execute("go").toList()

        assertEquals("polling-style repeats stay allowed", 3, failing.executions)
        assertEquals(3, events.filterIsInstance<AgentEvent.ToolCallComplete>().size)
    }

    @Test
    fun `a success in between reopens the retry`() = runTest {
        val failing = failingWrite()
        val ok = ScriptedTool("Edit", "ok", readOnly = true)
        val client = ScriptedClient(
            listOf(
                listOf(call("c1", "Write")),
                listOf(call("c2", "Edit")),
                listOf(call("c3", "Write")),
                listOf(call("c4", "Write")),
                listOf(call("c5", "Write"))
            )
        )
        val engine = engineOf(client, failing, ok, config = config.copy(maxIterations = 10))

        val events = engine.execute("go").toList()

        // c1 失败 → c2 成功（清空窗口）→ c3、c4 失败 → c5 被拦下
        assertEquals(3, failing.executions)
        assertEquals(1, ok.executions)
        val completes = events.filterIsInstance<AgentEvent.ToolCallComplete>()
        assertEquals(5, completes.size)
        assertTrue(completes.last().output, completes.last().output.startsWith("Error: repeated failure"))
    }

    @Test
    fun `disabled policy keeps executing every call`() = runTest {
        val failing = failingWrite()
        val client = ScriptedClient(
            listOf(listOf(call("c1", "Write")), listOf(call("c2", "Write")), listOf(call("c3", "Write")))
        )
        val engine = engineOf(
            client, failing,
            resilience = EngineResilienceGuard(EngineResiliencePolicy.DISABLED)
        )

        engine.execute("go").toList()

        assertEquals(3, failing.executions)
    }
}
