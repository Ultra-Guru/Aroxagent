package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.AcceptanceCriterion
import com.apex.agent.cluster.model.ClusterEvidenceKind
import com.apex.agent.cluster.model.ClusterFailureClass
import com.apex.agent.cluster.model.ClusterPolicyIds
import com.apex.agent.cluster.model.ClusterSubTask
import com.apex.agent.cluster.model.ClusterTask
import com.apex.agent.cluster.model.AgentSlot
import com.apex.agent.cluster.model.ContractBlock
import com.apex.agent.cluster.model.DeviceTier
import com.apex.agent.cluster.model.GoalContract
import com.apex.agent.cluster.model.ThermalStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClusterCognitionEngineTest {

    private val options = CognitionRunOptions(clock = { 1_000L })

    private fun sub(id: String, deps: List<String> = emptyList()) = ClusterSubTask(
        id = id,
        taskId = "t-1",
        assignee = "s1",
        objective = "实现 $id",
        contract = ContractBlock(subTaskId = id, fileOwnership = listOf("core/$id/")),
        idempotencyKey = "key-$id",
        dependsOn = deps,
    )

    private fun task(deviceClass: DeviceTier = DeviceTier.T1, verifiable: Boolean = true) = ClusterTask(
        id = "t-1",
        goal = GoalContract(
            objective = "重构鉴权模块",
            acceptance = if (verifiable) listOf(AcceptanceCriterion("单测通过", ClusterEvidenceKind.TEST)) else emptyList(),
        ),
        policyVersion = "pv1",
        createdAt = 0L,
        deviceClass = deviceClass,
        slots = (1..3).map {
            AgentSlot(
                id = "s$it",
                taskId = "t-1",
                roleId = "android-expert",
                displayName = "安卓$it",
                profileId = "p$it",
                cognitionPolicyId = ClusterPolicyIds.WORKER_IMPL,
                grantId = "g$it",
                walletId = "w$it",
            )
        },
    )

    private class FakeHost(
        private val subTasks: List<ClusterSubTask>,
        private val tokensPerCall: Long = 100L,
        private val receiptExit: Int = 0,
        private val evidenceKind: ClusterEvidenceKind = ClusterEvidenceKind.TEST,
        private val omitEvidence: Boolean = false,
        private val thermal: ThermalStatus = ThermalStatus.NORMAL,
    ) : CognitionPhaseHost {
        val executed = mutableListOf<String>()
        private val bundles = mutableMapOf<String, EvidenceBundle>()
        var planCalls = 0
        var escalateCalls = 0
        var escalateStatus = CognitionEscalationStatus.ANSWERED
        var networkFailFirst = false
        var abort = false

        override suspend fun plan(
            task: ClusterTask,
            phase: com.apex.agent.cluster.model.CognitionPhase,
            policyIds: List<String>,
        ): CognitionPhaseOutcome {
            planCalls += 1
            return when (phase) {
                com.apex.agent.cluster.model.CognitionPhase.DECOMPOSE ->
                    CognitionPhaseOutcome(ok = true, tokens = tokensPerCall, subTasks = subTasks)

                com.apex.agent.cluster.model.CognitionPhase.SYNTHESIZE ->
                    CognitionPhaseOutcome(ok = true, tokens = tokensPerCall, answer = "最终答案：全部子任务已验证")

                else -> CognitionPhaseOutcome(ok = true, tokens = tokensPerCall)
            }
        }

        override suspend fun execute(task: ClusterTask, decisions: List<CognitionDelegation>): List<CognitionSubTaskOutcome> =
            decisions.map { d ->
                executed += d.subTaskId
                if (networkFailFirst) {
                    networkFailFirst = false
                    return@map CognitionSubTaskOutcome(
                        subTaskId = d.subTaskId,
                        slotId = d.slotId,
                        status = CognitionSubTaskStatus.FAILED,
                        tokens = 100L,
                        failure = ClusterFailureClass.NETWORK,
                    )
                }
                if (!omitEvidence) {
                    bundles[d.subTaskId] = EvidenceBundle(
                        artifactId = d.subTaskId,
                        producer = d.slotId,
                        items = listOf(
                            EvidenceItem(
                                kind = evidenceKind,
                                producer = d.slotId,
                                summary = "gradle test",
                                source = "gradle",
                                exitCode = receiptExit,
                            ),
                        ),
                        reviewerProfileId = "reviewer-1",
                        includedContextHash = d.fork.hashOfIncludedContext,
                    )
                }
                CognitionSubTaskOutcome(subTaskId = d.subTaskId, slotId = d.slotId, status = CognitionSubTaskStatus.DONE, tokens = 100L)
            }

        override suspend fun snapshot(): CognitionSnapshot =
            CognitionSnapshot(subTasks = subTasks, bundles = bundles.values.toList(), thermal = thermal)

        override suspend fun escalate(task: ClusterTask, request: CognitionEscalationRequest): CognitionEscalationOutcome {
            escalateCalls += 1
            return CognitionEscalationOutcome(status = escalateStatus, answer = "补充的验收标准")
        }

        override fun isAbortRequested(): Boolean = abort
    }

    private class RecordingSink : CognitionTraceSink {
        val events = mutableListOf<CognitionTraceEvent>()
        val transitions = mutableListOf<CognitionPhaseTransition>()

        override suspend fun emit(event: CognitionTraceEvent) {
            events += event
        }

        override suspend fun transition(transition: CognitionPhaseTransition) {
            transitions += transition
        }
    }

    @Test
    fun happyPathVerifiesEachSubTaskBeforeSynthesis() = runTest {
        val host = FakeHost(listOf(sub("a"), sub("c", deps = listOf("a"))))
        val sink = RecordingSink()
        val result = ClusterCognitionEngine().run(task(), host, sink, options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.COMPLETED, result.state)
        assertEquals(listOf("a", "c"), host.executed)
        assertTrue(result.gaps.isEmpty())
        assertFalse(result.partial)
        assertEquals(700L, result.tokensUsed)
        assertTrue(result.finalAnswer.startsWith("最终答案"))
        assertEquals(2, sink.events.count { it.kind == com.apex.agent.cluster.model.ClusterTraceKind.GATE && it.summary.contains("PASS") })
    }

    @Test
    fun t2DeviceFansOutIndependentSubTasksInOneBatch() = runTest {
        val host = FakeHost(listOf(sub("a"), sub("d")))
        val sink = RecordingSink()
        val result = ClusterCognitionEngine().run(task(deviceClass = DeviceTier.T2), host, sink, options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.COMPLETED, result.state)
        assertEquals(listOf("a", "d"), host.executed)
        assertTrue(sink.transitions.any { it.reason.contains("并行派发") })
    }

    @Test
    fun unverifiableGoalIsEscalatedThenCancelled() = runTest {
        val host = FakeHost(listOf(sub("a"))).apply { escalateStatus = CognitionEscalationStatus.TIMEOUT }
        val result = ClusterCognitionEngine().run(task(verifiable = false), host, RecordingSink(), options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.CANCELLED, result.state)
        assertEquals(1, host.escalateCalls)
        assertTrue(host.executed.isEmpty())
        assertTrue(result.gaps.isNotEmpty())
    }

    @Test
    fun dependencyCycleFallsBackToDeclarationOrder() = runTest {
        val host = FakeHost(listOf(sub("a", deps = listOf("c")), sub("c", deps = listOf("a"))))
        val sink = RecordingSink()
        val result = ClusterCognitionEngine().run(task(), host, sink, options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.COMPLETED, result.state)
        assertEquals(listOf("a", "c"), host.executed)
        assertTrue(sink.events.any { it.summary.contains("成环") })
    }

    @Test
    fun redReceiptGoesBackToExecuteThenBecomesGap() = runTest {
        val host = FakeHost(listOf(sub("a")), receiptExit = 1)
        val result = ClusterCognitionEngine().run(task(), host, RecordingSink(), options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.FAILED, result.state)
        assertEquals(3, host.executed.size)
        assertTrue(result.gaps.single().startsWith("a"))
        assertTrue(result.partial)
    }

    @Test
    fun missingEvidenceNeverReachesSynthesis() = runTest {
        val host = FakeHost(listOf(sub("a")), omitEvidence = true)
        val result = ClusterCognitionEngine().run(task(), host, RecordingSink(), options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.FAILED, result.state)
        assertTrue(result.gaps.single().contains("没有证据包"))
        assertEquals(3, host.executed.size)
    }

    @Test
    fun blockedAuditFailsTheTask() = runTest {
        val host = FakeHost(listOf(sub("a")), evidenceKind = ClusterEvidenceKind.LINT)
        val result = ClusterCognitionEngine().run(task(), host, RecordingSink(), options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.FAILED, result.state)
        assertTrue(result.gaps.any { it.contains("BLOCKED_AUDIT") })
    }

    @Test
    fun failedDependencyStrandsDownstreamSubTask() = runTest {
        val host = FakeHost(listOf(sub("a"), sub("c", deps = listOf("a"))), receiptExit = 1)
        val result = ClusterCognitionEngine().run(task(), host, RecordingSink(), options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.FAILED, result.state)
        assertEquals(2, result.gaps.size)
        assertEquals(listOf("a", "a", "a"), host.executed)
    }

    @Test
    fun budgetWarningStopsDispatching() = runTest {
        val host = FakeHost(listOf(sub("a")), tokensPerCall = 400_000L)
        val result = ClusterCognitionEngine().run(task(), host, RecordingSink(), options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.FAILED, result.state)
        assertTrue(host.executed.isEmpty())
        assertEquals(800_000L, result.tokensUsed)
    }

    @Test
    fun abortPausesAndThermalSevereDrains() = runTest {
        val aborting = FakeHost(listOf(sub("a"))).apply { abort = true }
        val paused = ClusterCognitionEngine().run(task(), aborting, RecordingSink(), options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.PAUSED, paused.state)
        assertEquals(StopCondition.UserAbort, paused.stopCondition)

        val hot = FakeHost(listOf(sub("a")), thermal = ThermalStatus.SEVERE)
        val drained = ClusterCognitionEngine().run(task(), hot, RecordingSink(), options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.DRAINING, drained.state)
        assertTrue(hot.executed.isEmpty())
    }

    @Test
    fun networkFailureIsRetriedOnTheSameSlot() = runTest {
        val host = FakeHost(listOf(sub("a"))).apply { networkFailFirst = true }
        val result = ClusterCognitionEngine().run(task(), host, RecordingSink(), options)
        assertEquals(com.apex.agent.cluster.model.ClusterRunState.COMPLETED, result.state)
        assertEquals(listOf("a", "a"), host.executed)
        assertTrue(result.gaps.isEmpty())
    }

    @Test
    fun replanPassesAbortThroughAndDowngradesFanOut() {
        val engine = ClusterCognitionEngine()
        assertEquals(
            com.apex.agent.cluster.model.ClusterStrategy.ABORT,
            engine.replan(com.apex.agent.cluster.model.CognitionPhase.DELEGATE, "x", StrategyInput(remainingBudget = 0.05f)).strategy,
        )
        assertEquals(
            com.apex.agent.cluster.model.ClusterStrategy.REPLAN,
            engine.replan(com.apex.agent.cluster.model.CognitionPhase.DELEGATE, "x", StrategyInput(deviceClass = DeviceTier.T2)).strategy,
        )
        assertTrue(engine.stopConditions(ClusterPolicyIds.LEAD_BALANCED).size >= 3)
    }
}
