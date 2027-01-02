package com.arox.agent.cluster

import com.arox.agent.cluster.model.EventKind
import com.arox.agent.cluster.model.StreamVisibility
import com.arox.agent.cluster.runtime.ClusterSlotAgent
import com.arox.agent.cluster.runtime.ClusterSlotReport
import com.arox.agent.cluster.runtime.ClusterSlotRequest
import com.arox.agent.cluster.stream.ClusterStreamEvent
import com.arox.agent.core.engine.AgentEvent
import com.arox.agent.core.engine.AgentConfig
import com.arox.agent.core.engine.ApexAgentEngine
import com.arox.agent.core.llm.LlmClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 槽位代理的生产实现：每个回合一个独立 [ApexAgentEngine]。
 *
 * 与方案 §13 的「上下文 fork」一致：槽位不携带完整父历史，每回合从
 * objective + 确认事实（fork 行）冷启动；槽位的持久现场在黑板与产物里，
 * 不在引擎会话里。工具面就是槽位私有注册表（未授权工具整行不注册）。
 */
@Singleton
class ApexClusterSlotAgent @Inject constructor(
    private val llmClient: LlmClient,
) : ClusterSlotAgent {

    override suspend fun runTurn(request: ClusterSlotRequest): ClusterSlotReport {
        val engine = ApexAgentEngine(
            llmClient = llmClient,
            toolRegistry = request.tools.registry,
            toolExecutor = request.tools.executor,
            // 槽位工具面是私有注册表：用精简提示档（AgentConfig.leanSystemPrompt），
            // 不再把主代理的 Memory / 终端 / 攻略 / 设备快照段落塞给集群槽位。
            config = AgentConfig(leanSystemPrompt = true),
        )
        val text = StringBuilder()
        var tokens = 0L
        var asking: String? = null
        var error: String? = null
        engine.execute(promptOf(request)).collect { event ->
            when (event) {
                is AgentEvent.ResponseChunk -> {
                    text.append(event.text)
                    emitTicker(request, event.text)
                }

                is AgentEvent.ResponseComplete -> {
                    text.clear()
                    text.append(event.fullText)
                }

                is AgentEvent.UsageUpdated -> tokens = event.totalTokens.toLong()

                is AgentEvent.UserInputRequired -> if (asking == null) asking = event.prompt

                is AgentEvent.Error -> if (error == null) error = event.message

                else -> Unit
            }
        }
        if (asking != null) {
            return ClusterSlotReport(
                ok = true,
                finalText = asking ?: "",
                tokens = tokens,
                askingUser = asking,
            )
        }
        return ClusterSlotReport(
            ok = error == null,
            finalText = text.toString().trim(),
            tokens = tokens,
            failure = null,
        )
    }

    /** 槽位回合的提示词：目标 + 确认事实行（fork），不带完整父历史 */
    private fun promptOf(request: ClusterSlotRequest): String = buildString {
        appendLine("You are one agent slot in a cluster. Complete exactly this assignment:")
        appendLine(request.objective)
        if (request.contextLines.isNotEmpty()) {
            appendLine()
            appendLine("Confirmed context (facts and refs only, no full history):")
            request.contextLines.take(24).forEach { line -> appendLine("- $line") }
        }
        appendLine()
        appendLine(
            "Use the provided cluster tools to submit artifacts, evidence, and reviews. " +
                "Finish with a one-line conclusion when the assignment is done.",
        )
    }

    /** 模型增量文本只进 ticker（主流只出结论，方案 §6.2） */
    private suspend fun emitTicker(request: ClusterSlotRequest, chunk: String) {
        val journal = request.journal ?: return
        journal.emit(
            ClusterStreamEvent(
                seq = 0L,
                taskId = request.taskId,
                runId = request.runId,
                kind = EventKind.TOKEN_DELTA,
                visibility = StreamVisibility.TICKER,
                ts = 0L,
                correlationId = request.correlationId,
                slotId = request.slotId,
                text = chunk.take(160),
                phase = request.phase,
            ),
        )
    }
}
