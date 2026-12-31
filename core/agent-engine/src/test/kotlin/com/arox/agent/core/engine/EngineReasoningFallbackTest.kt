package com.arox.agent.core.engine

import com.arox.agent.core.engine.orchestrator.FakeLlmClient
import com.arox.agent.core.engine.orchestrator.FakeToolExecutor
import com.arox.agent.core.engine.orchestrator.FakeToolRegistry
import com.arox.agent.core.llm.LlmErrorText
import com.arox.agent.core.llm.LlmStreamChunk
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ApexAgentEngine.finishEmptyTurn]（BUILD 循环终局空轮处理）行为测试。
 *
 * 此前只有 PLAN 通道的 reasoning-only 兜底有测试
 * （PlanModeHumanControlTest `reasoning only plan stream ...`），BUILD 主循环
 * 的兜底——2026-10「流水式输出只有思考过程，没有文字回答」修复的主战场——
 * 零覆盖。覆盖三件事：
 * 1. reasoning-only 流：思考通道文本兜底为最终回答（Chunk + Complete）；
 * 2. **空白**思考通道（网关只吐换行 / 空格）不是答案：不收尾、不落空白
 *    历史，走空响应退避重试（与 PLAN 通道的 isBlank 口径对齐——旧实现
 *    `isNotEmpty` 会把「\n\n」当最终回答，UI 出空气泡且不再重试）；
 * 3. 重试预算耗尽 → Error(RESPONSE_INVALID)，而不是空气泡收尾；
 * 4. 思考链路配对契约：reasoning-only 兜底不得二次发 ThinkingComplete
 *    （一次 Start 恰一次 Complete；旧实现兜底时重复发，消费者多建思考卡）。
 */
class EngineReasoningFallbackTest {

    private val registry = FakeToolRegistry(
        Triple("Read", "Read a file", """{"type":"object","properties":{}}""")
    )

    /** 空响应退避允许 1 次且零延迟（runTest 虚拟钟下无需真实等待）。 */
    private val oneZeroDelayRetry = EngineResiliencePolicy(
        maxEmptyResponseRetries = 1,
        initialBackoffMs = 0L,
        maxBackoffMs = 0L,
        jitterRatio = 0.0
    )

    private fun engine(
        responses: List<FakeLlmClient.ScriptedResponse>,
        policy: EngineResiliencePolicy
    ): ApexAgentEngine = ApexAgentEngine(
        llmClient = FakeLlmClient(responses),
        toolRegistry = registry,
        toolExecutor = FakeToolExecutor(),
        config = AgentConfig(mode = AgentMode.BUILD, thinkingLevel = ThinkingLevel.STANDARD, maxIterations = 3),
        resilience = EngineResilienceGuard(policy)
    )

    private fun stream(vararg chunks: LlmStreamChunk) =
        FakeLlmClient.ScriptedResponse.Stream(chunks = chunks.toList() + LlmStreamChunk(isFinish = true))

    @Test
    fun `reasoning only stream falls back to reasoning text as the answer`() = runTest {
        val reasoning = "先想了一下，答案是 42。"
        val engine = engine(listOf(stream(LlmStreamChunk(reasoningContent = reasoning))), EngineResiliencePolicy.DISABLED)
        val events = engine.execute(UserInput.text("问个问题")).toList()

        val complete = events.filterIsInstance<AgentEvent.ResponseComplete>().single()
        assertEquals("思考通道文本兜底为最终回答", reasoning, complete.fullText)
        assertEquals("chunk 流与 Complete 同文", reasoning, events.filterIsInstance<AgentEvent.ResponseChunk>().joinToString("") { it.text })
        assertTrue("不重试即收尾", events.none { it is AgentEvent.Error })
        // 思考链路配对契约：一次 Start 恰一次 Complete（旧实现兜底时再补发一次
        // ThinkingComplete → 同一思考段两次 Complete，消费者会多建一张思考卡）。
        assertEquals(1, events.count { it is AgentEvent.ThinkingStart })
        assertEquals("思考段恰好收口一次", 1, events.count { it is AgentEvent.ThinkingComplete })
        assertEquals(reasoning, events.filterIsInstance<AgentEvent.ThinkingComplete>().single().fullThought)
        val completeIdx = events.indexOfFirst { it is AgentEvent.ThinkingComplete }
        val chunkIdx = events.indexOfFirst { it is AgentEvent.ResponseChunk }
        assertTrue("思考卡先收口再出正文气泡", completeIdx in 0 until chunkIdx)
    }

    @Test
    fun `blank reasoning is not an answer and retries instead`() = runTest {
        val blank = " \n\n"
        val engine = engine(
            listOf(
                stream(LlmStreamChunk(reasoningContent = blank)),
                stream(LlmStreamChunk(content = "重试后的真实回答"))
            ),
            policy = oneZeroDelayRetry
        )
        val events = engine.execute(UserInput.text("问个问题")).toList()

        val complete = events.filterIsInstance<AgentEvent.ResponseComplete>().single()
        assertEquals("重试后的真实回答收尾", "重试后的真实回答", complete.fullText)
        assertTrue(
            "空白思考通道不得流出正文 chunk",
            events.filterIsInstance<AgentEvent.ResponseChunk>().none { it.text.isBlank() }
        )
        assertTrue(
            "重试留痕（空响应退避提示）",
            events.any { it is AgentEvent.ThinkingChunk && it.text.contains("空响应") }
        )
    }

    @Test
    fun `blank reasoning with no retry budget ends in error not an empty bubble`() = runTest {
        val engine = engine(listOf(stream(LlmStreamChunk(reasoningContent = "\n  \n"))), EngineResiliencePolicy.DISABLED)
        val events = engine.execute(UserInput.text("问个问题")).toList()

        assertTrue("不得以空白空气泡收尾", events.none { it is AgentEvent.ResponseComplete })
        assertEquals(
            "预算耗尽按旧语义报无效响应",
            LlmErrorText.RESPONSE_INVALID,
            events.filterIsInstance<AgentEvent.Error>().single().message
        )
    }

    @Test
    fun `plan sibling uses the same blank judgement`() {
        // 同族口径对齐：BUILD 的 finishEmptyTurn 与 PLAN 的 reasoningOnlyPlanText
        // 对「空白思考通道」判定一致——都不把它当答案；非空正文不兜底。
        assertNull("空白思考通道不是答案", reasoningOnlyPlanText("测试流", content = "", reasoning = "  \n"))
        assertNull("正文非空不兜底", reasoningOnlyPlanText("测试流", content = "计划", reasoning = "想到的"))
        assertEquals("非空思考通道兜底", "想到的计划", reasoningOnlyPlanText("测试流", content = " ", reasoning = "想到的计划"))
    }
}
