package com.apex.agent.cluster.runtime

import com.apex.agent.cluster.cognition.CognitionEscalationOutcome
import com.apex.agent.cluster.cognition.CognitionEscalationRequest
import com.apex.agent.cluster.cognition.CognitionEscalationStatus
import com.apex.agent.cluster.cognition.CognitionPhaseTransition
import com.apex.agent.cluster.cognition.CognitionTraceEvent
import com.apex.agent.cluster.cognition.CognitionTraceSink
import com.apex.agent.cluster.model.AcceptanceCriterion
import com.apex.agent.cluster.model.ClusterBudget
import com.apex.agent.cluster.model.ClusterEvidenceKind
import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.model.ClusterTask
import com.apex.agent.cluster.model.ClusterToolIds
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.EventKind
import com.apex.agent.cluster.model.GoalContract
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 运行时缝合：脚本化槽位代理走完 拆解 → 契约 → 执行 → 验证 → 综合 的完整闭环，以及 fail-closed 反向 */
class ClusterRuntimeTest {

    private var now = 100_000L
    private val clock: () -> Long = { now += 10L; now }

    private fun task(acceptance: List<AcceptanceCriterion>): ClusterTask = ClusterTask(
        id = "task-1",
        goal = GoalContract(objective = "发布 v2 说明", acceptance = acceptance),
        policyVersion = "builtin@1",
        createdAt = now,
        budget = ClusterBudget(id = "budget:task-1", taskTokens = 40_000L),
    )

    private class RecordingSink : CognitionTraceSink {
        val events = ArrayList<CognitionTraceEvent>()
        val transitions = ArrayList<CognitionPhaseTransition>()

        override suspend fun emit(event: CognitionTraceEvent) {
            events.add(event)
        }

        override suspend fun transition(transition: CognitionPhaseTransition) {
            transitions.add(transition)
        }
    }

    /** 脚本化代理：lead 按相位调用集群工具；worker 交付产物 → 证据 → 评审 */
    private class ScriptedAgent(private val toolsAllowed: Boolean = true) : ClusterSlotAgent {
        val leadPhases = ArrayList<CognitionPhase>()
        val workerSlots = ArrayList<String>()
        val denials = ArrayList<String>()

        override suspend fun runTurn(request: ClusterSlotRequest): ClusterSlotReport {
            return if (request.roleId == ClusterRuntime.ROLE_LEAD || request.roleId == "synthesizer") {
                leadTurn(request)
            } else {
                workerTurn(request)
            }
        }

        private suspend fun leadTurn(request: ClusterSlotRequest): ClusterSlotReport {
            leadPhases.add(request.phase)
            val exec = request.tools.executor
            val taskId = request.taskId
            when (request.phase) {
                CognitionPhase.DECOMPOSE -> exec.execute(
                    ClusterToolIds.DECOMPOSE,
                    """{"taskId":"$taskId","subTaskSpecs":[""" +
                        """"写实现 :: android-expert :: src/impl/**","补测试 :: android-expert :: src/test/**"]}""",
                )

                CognitionPhase.CONTRACT -> {
                    exec.execute(
                        ClusterToolIds.PUBLISH_CONTRACT,
                        """{"contractBlock":{"subTaskId":"st:$taskId:1","fileOwnership":["src/impl/**"]}}""",
                    )
                    exec.execute(
                        ClusterToolIds.PUBLISH_CONTRACT,
                        """{"contractBlock":{"subTaskId":"st:$taskId:2","fileOwnership":["src/test/**"]}}""",
                    )
                }

                CognitionPhase.SYNTHESIZE -> exec.execute(ClusterToolIds.SYNTHESIZE, """{"taskId":"$taskId"}""")
                else -> Unit
            }
            return ClusterSlotReport(ok = true, finalText = "lead:${request.phase}", tokens = 120L)
        }

        private suspend fun workerTurn(request: ClusterSlotRequest): ClusterSlotReport {
            workerSlots.add(request.slotId)
            val sub = request.subTaskId ?: return ClusterSlotReport(ok = true, tokens = 80L)
            val exec = request.tools.executor
            val submit = exec.execute(
                ClusterToolIds.SUBMIT_ARTIFACT,
                """{"subTaskId":"$sub","uri":"out/$sub.md","sha256":"aaaaaaaa"}""",
            )
            val evidence = exec.execute(
                ClusterToolIds.SUBMIT_EVIDENCE,
                """{"artifactId":"$sub","bundle":{"kind":"TEST","exitCode":0,"summary":"gradlew test"}}""",
            )
            val review = exec.execute(ClusterToolIds.REQUEST_REVIEW, """{"artifactId":"$sub"}""")
            if (submit.startsWith("Error:") || evidence.startsWith("Error:") || review.startsWith("Error:")) {
                denials.add(submit + "|" + evidence + "|" + review)
                return ClusterSlotReport(ok = true, finalText = "denied", tokens = 200L)
            }
            return ClusterSlotReport(ok = true, finalText = "delivered $sub", tokens = 200L)
        }
    }

    private fun options(confirm: Boolean) = ClusterRuntimeOptions(
        clock = clock,
        escalation = { _: CognitionEscalationRequest ->
            CognitionEscalationOutcome(CognitionEscalationStatus.ANSWERED, "全部单测通过")
        },
        confirm = { confirm },
    )

    @Test
    fun `完整闭环：拆解到综合，证据门全过`() = runTest {
        val agent = ScriptedAgent()
        val runtime = ClusterRuntime(agent, options(confirm = true))
        val sink = RecordingSink()
        val result = runtime.run(
            task(listOf(AcceptanceCriterion("全部单测通过", ClusterEvidenceKind.TEST))),
            sink,
        )
        assertEquals(ClusterRunState.COMPLETED, result.state)
        assertEquals(false, result.partial)
        assertTrue(result.finalAnswer.isNotBlank())
        assertTrue(result.finalAnswer.contains("已验证交付"))
        val session = runtime.session!!
        assertEquals(2, session.subTasks.size)
        assertEquals(2, session.bundles.size)
        assertTrue(session.bundles.values.all { it.items.isNotEmpty() })
        assertEquals(2, agent.workerSlots.size)
        val page = session.journal.replay(0L)
        assertTrue(page.events.isNotEmpty())
        assertTrue(page.events.any { it.kind == EventKind.FINAL_ANSWER })
        assertTrue(page.events.any { it.kind == EventKind.PHASE_CHANGED })
        assertTrue(runtime.auditLines().isNotEmpty())
        assertTrue(sink.transitions.isNotEmpty())
    }

    @Test
    fun `反向：确认闸默认拒绝，交付链走不通，任务按失败收尾`() = runTest {
        val agent = ScriptedAgent()
        val runtime = ClusterRuntime(agent, options(confirm = false))
        val sink = RecordingSink()
        val result = runtime.run(
            task(listOf(AcceptanceCriterion("全部单测通过", ClusterEvidenceKind.TEST))),
            sink,
        )
        assertEquals(ClusterRunState.FAILED, result.state)
        assertEquals(true, result.partial)
        assertTrue(result.gaps.isNotEmpty())
        assertTrue(agent.denials.isNotEmpty())
        assertTrue(agent.denials.all { it.contains("permission denied") })
        val session = runtime.session!!
        assertEquals(0, session.bundles.size)
    }

    @Test
    fun `目标不可验证时经用户补充验收，任务继续闭环`() = runTest {
        val agent = ScriptedAgent()
        val runtime = ClusterRuntime(agent, options(confirm = true))
        val sink = RecordingSink()
        val result = runtime.run(task(emptyList()), sink)
        assertEquals(ClusterRunState.COMPLETED, result.state)
        assertTrue(agent.leadPhases.contains(CognitionPhase.DECOMPOSE))
        val session = runtime.session!!
        assertTrue(session.goalContract?.acceptance?.isNotEmpty() == true)
    }
}
