package com.apex.agent.cluster.stream

import com.apex.agent.cluster.model.AgentSlot
import com.apex.agent.cluster.model.AgentSlotStatus
import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.EventKind
import com.apex.agent.cluster.model.StreamVisibility
import com.apex.agent.cluster.model.ClusterUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 三流分离契约（方案表 27）：中间 delta 一律不进主流，只有结论进主流。 */
class MainStreamRejectsDeltaTest {

    private var seq = 0L

    private fun event(
        kind: EventKind,
        phase: CognitionPhase? = CognitionPhase.EXECUTE,
        text: String = "",
        slotId: String? = null,
        meta: Map<String, String> = emptyMap(),
    ) = ClusterStreamEvent(
        seq = ++seq, taskId = "t1", runId = "r1", kind = kind, visibility = StreamVisibility.TICKER,
        ts = seq, correlationId = "c1", slotId = slotId, text = text, phase = phase, meta = meta,
        usage = ClusterUsage(promptTokens = 10, completionTokens = 5),
    )

    private val slots = listOf(
        AgentSlot(
            id = "lead", taskId = "t1", roleId = "architect", displayName = "架构师",
            profileId = "p", cognitionPolicyId = "lead.balanced@v1", grantId = "g", walletId = "w",
            status = AgentSlotStatus.RUNNING,
        ),
        AgentSlot(
            id = "worker", taskId = "t1", roleId = "android-expert", displayName = "Android 专家",
            profileId = "p", cognitionPolicyId = "worker.impl@v1", grantId = "g", walletId = "w",
        ),
    )

    @Test
    fun `中间 delta 与工具进度的可见性强制为 TICKER 或 DETAIL 且绝不进主流`() {
        for (kind in listOf(EventKind.TOKEN_DELTA, EventKind.REASONING_DELTA, EventKind.TOOL_PROGRESS)) {
            val routing = ClusterStreamRouter.route(kind)
            assertTrue("$kind 可见性非法: ${routing.visibility}", routing.visibility == StreamVisibility.TICKER || routing.visibility == StreamVisibility.DETAIL)
            assertFalse("$kind 不得进主流", routing.toMain)
        }
        for (kind in listOf(EventKind.TOOL_STARTED, EventKind.TOOL_FINISHED, EventKind.STEP_STARTED, EventKind.STEP_FINISHED, EventKind.AUDIT_ONLY)) {
            assertFalse("$kind 不得进主流", ClusterStreamRouter.route(kind).toMain)
        }
    }

    @Test
    fun `只有结论类事件进主流`() {
        val mainKinds = EventKind.entries.filter { ClusterStreamRouter.route(it, CognitionPhase.SYNTHESIZE).toMain }
        assertEquals(
            setOf(
                EventKind.RUN_STARTED, EventKind.PHASE_CHANGED, EventKind.MESSAGE_FINAL, EventKind.FINAL_ANSWER,
                EventKind.ARTIFACT_VERSIONED, EventKind.CONFIRM_REQUIRED, EventKind.RUN_INTERRUPTED,
                EventKind.RUN_ERROR, EventKind.RUN_FINISHED, EventKind.BUDGET_WARNING,
            ),
            mainKinds.toSet(),
        )
    }

    @Test
    fun `FINAL_ANSWER 只有 Synthesizer 相位才进主流`() {
        assertTrue(ClusterStreamRouter.route(EventKind.FINAL_ANSWER, CognitionPhase.SYNTHESIZE).toMain)
        for (phase in CognitionPhase.entries.filter { it != CognitionPhase.SYNTHESIZE }) {
            val routing = ClusterStreamRouter.route(EventKind.FINAL_ANSWER, phase)
            assertFalse("$phase 不得产出最终答案进主流", routing.toMain)
            assertEquals(StreamVisibility.DETAIL, routing.visibility)
        }
        assertFalse(ClusterStreamRouter.route(EventKind.FINAL_ANSWER, null).toMain)
    }

    @Test
    fun `归约器把 delta 事件原样丢弃`() {
        var state: List<MainStreamItem> = emptyList()
        for (kind in listOf(EventKind.TOKEN_DELTA, EventKind.REASONING_DELTA, EventKind.TOOL_STARTED, EventKind.TOOL_PROGRESS, EventKind.TOOL_FINISHED, EventKind.AUDIT_ONLY)) {
            state = MainStreamReducer.reduce(state, event(kind, text = "token"), slots)
        }
        assertTrue(state.isEmpty())
        val nonSynth = MainStreamReducer.reduce(state, event(EventKind.FINAL_ANSWER, CognitionPhase.EXECUTE, text = "fake"), slots)
        assertTrue(nonSynth.isEmpty())
    }

    @Test
    fun `RUN_STARTED 建一个可折叠块且块内摘要行数等于槽数`() {
        val items = MainStreamReducer.reduce(
            emptyList(),
            event(EventKind.RUN_STARTED, CognitionPhase.INTAKE, meta = mapOf("budgetTokens" to "1000")),
            slots,
        )
        assertEquals(1, items.size)
        val block = items.first() as ClusterRunBlock
        assertEquals("run:t1", block.key)
        assertEquals(2, block.agentCount)
        assertEquals(listOf("lead", "worker"), block.slotSummaries.map { it.slotId })
        assertEquals(1000L, block.budgetTokens)
        assertEquals(15L, block.usedTokens)
        assertEquals(0, block.doneCount)
    }

    @Test
    fun `MESSAGE_FINAL 只更新所属块内该 slot 的结论首句`() {
        val start = MainStreamReducer.reduce(emptyList(), event(EventKind.RUN_STARTED, CognitionPhase.INTAKE), slots)
        val phaseChanged = MainStreamReducer.reduce(start, event(EventKind.PHASE_CHANGED, CognitionPhase.VERIFY), slots)
        assertEquals(CognitionPhase.VERIFY, (phaseChanged.first() as ClusterRunBlock).phase)
        val updated = MainStreamReducer.reduce(
            phaseChanged,
            event(EventKind.MESSAGE_FINAL, CognitionPhase.EXECUTE, text = "鉴权模块已重构。另起一句不再摘要。", slotId = "worker"),
            slots,
        )
        assertEquals(1, updated.size)
        val block = updated.first() as ClusterRunBlock
        assertEquals("鉴权模块已重构。", block.slotSummaries.first { it.slotId == "worker" }.conclusion)
        assertEquals("", block.slotSummaries.first { it.slotId == "lead" }.conclusion)
        val leadMissing = MainStreamReducer.reduce(updated, event(EventKind.MESSAGE_FINAL, text = "x", slotId = "ghost"), slots)
        assertEquals(updated, leadMissing)
    }

    @Test
    fun `Synthesizer 的 FINAL_ANSWER 进主流且带稳定 key 与证据链摘要`() {
        val start = MainStreamReducer.reduce(emptyList(), event(EventKind.RUN_STARTED, CognitionPhase.INTAKE), slots)
        val answer = MainStreamReducer.reduce(
            start,
            event(
                EventKind.FINAL_ANSWER, CognitionPhase.SYNTHESIZE, text = "## 最终结果\n已全部完成",
                meta = mapOf("evidenceCount" to "3", "reviewer" to "验证师", "durationMs" to "42000"),
            ),
            slots,
        )
        assertEquals(2, answer.size)
        val item = answer[1] as FinalAnswerItem
        assertEquals("final:t1:${seq}", item.key)
        assertEquals("已全部完成", item.markdown.substringAfterLast('\n'))
        assertEquals(3, item.evidenceCount)
        assertEquals("验证师", item.reviewer)
        assertEquals(42000L, item.durationMs)
        // 最终答案本身不改任务状态，终态由随后的 RUN_FINISHED 事件携带
        assertEquals(ClusterRunState.RUNNING, (answer[0] as ClusterRunBlock).state)
    }

    @Test
    fun `产物卡与确认闸按键去重更新`() {
        val start = MainStreamReducer.reduce(emptyList(), event(EventKind.RUN_STARTED, CognitionPhase.INTAKE), slots)
        val artifactMeta = mapOf("artifactId" to "a1", "version" to "3", "file" to "design.md", "producer" to "lead", "verified" to "true")
        val withArtifact = MainStreamReducer.reduce(start, event(EventKind.ARTIFACT_VERSIONED, meta = artifactMeta), slots)
        val artifact = withArtifact.last() as ArtifactItem
        assertEquals("artifact:a1:3", artifact.key)
        assertTrue(artifact.verified)
        val sameVersion = MainStreamReducer.reduce(withArtifact, event(EventKind.ARTIFACT_VERSIONED, meta = artifactMeta + ("verified" to "false")), slots)
        assertEquals(withArtifact.size, sameVersion.size)
        assertFalse((sameVersion.last() as ArtifactItem).verified)
        val confirmMeta = mapOf("nonce" to "n1", "title" to "允许执行 gradlew", "detail" to "./gradlew jvmTest")
        val withConfirm = MainStreamReducer.reduce(sameVersion, event(EventKind.CONFIRM_REQUIRED, slotId = "worker", meta = confirmMeta), slots)
        val confirm = withConfirm.last() as ConfirmItem
        assertEquals("confirm:n1", confirm.key)
        assertEquals("worker", confirm.slotId)
        val again = MainStreamReducer.reduce(withConfirm, event(EventKind.CONFIRM_REQUIRED, slotId = "worker", meta = confirmMeta), slots)
        assertEquals(withConfirm.size, again.size)
    }

    @Test
    fun `错误与结束进主流为系统条目`() {
        val start = MainStreamReducer.reduce(emptyList(), event(EventKind.RUN_STARTED, CognitionPhase.INTAKE), slots)
        val errored = MainStreamReducer.reduce(
            start,
            event(EventKind.RUN_ERROR, text = "slot worker 超时", slotId = "worker", meta = mapOf("recoverable" to "true")),
            slots,
        )
        val error = errored.last() as SystemItem
        assertEquals(EventKind.RUN_ERROR, error.kind)
        assertTrue(error.recoverable)
        val finished = MainStreamReducer.reduce(
            errored,
            event(EventKind.RUN_FINISHED, CognitionPhase.SYNTHESIZE, text = "完成", meta = mapOf("state" to "COMPLETED")),
            slots,
        )
        assertEquals(ClusterRunState.COMPLETED, (finished.first() as ClusterRunBlock).state)
        assertEquals(EventKind.RUN_FINISHED, (finished.last() as SystemItem).kind)
    }

    @Test
    fun `结论首句截断到上限`() {
        val long = "a".repeat(100) + "。尾句"
        assertEquals(80 + "…".length, MainStreamReducer.firstSentence(long).length)
        assertEquals("先红后绿。", MainStreamReducer.firstSentence("先红后绿。后面不取"))
        assertEquals("", MainStreamReducer.firstSentence("   "))
    }
}
