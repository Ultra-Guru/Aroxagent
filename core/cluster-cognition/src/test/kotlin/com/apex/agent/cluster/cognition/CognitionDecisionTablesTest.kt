package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ArbitrationRule
import com.apex.agent.cluster.model.ClusterEvidenceKind
import com.apex.agent.cluster.model.ClusterFailureClass
import com.apex.agent.cluster.model.ClusterStrategy
import com.apex.agent.cluster.model.DeviceTier
import com.apex.agent.cluster.model.ExclusionProof
import com.apex.agent.cluster.model.GateResult
import com.apex.agent.cluster.model.ThermalStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CognitionDecisionTablesTest {

    @Test
    fun stopConditionsHitInOrder() {
        val conditions = listOf(StopCondition.AllVerified, StopCondition.UserAbort, StopCondition.ConsecutiveFailures(2))
        assertNull(StopConditionEvaluator.firstHit(conditions, StopSnapshot()))
        assertEquals(
            StopCondition.UserAbort,
            StopConditionEvaluator.firstHit(conditions, StopSnapshot(abortRequested = true))?.condition,
        )
        assertEquals(
            StopCondition.AllVerified,
            StopConditionEvaluator.firstHit(conditions, StopSnapshot(allVerified = true, abortRequested = true))?.condition,
        )
        assertEquals(
            StopCondition.ConsecutiveFailures(2),
            StopConditionEvaluator.firstHit(conditions, StopSnapshot(consecutiveFailures = 2))?.condition,
        )
        val threshold = listOf(StopCondition.BudgetThreshold(0.8f))
        assertNull(StopConditionEvaluator.firstHit(threshold, StopSnapshot(budgetFraction = 0.5f)))
        assertEquals(
            StopCondition.BudgetThreshold(0.8f),
            StopConditionEvaluator.firstHit(threshold, StopSnapshot(budgetFraction = 0.9f))?.condition,
        )
    }

    @Test
    fun budgetLevelsFollowSpentFraction() {
        val budget = CognitionBudget(totalTokens = 1_000L)
        assertEquals(BudgetLevel.NORMAL, budget.level)
        val half = budget.charge("s-a", 500L)
        assertEquals(0.5, half.spentFraction.toDouble(), 0.0001)
        assertEquals(500L, half.perSlotTokens["s-a"])
        assertEquals(BudgetLevel.WARNING, half.charge("s-b", 350L).level)
        val exhausted = half.charge(null, 500L)
        assertEquals(BudgetLevel.EXHAUSTED, exhausted.level)
        assertFalse(exhausted.reserveIntact)
        assertEquals(150L, budget.reserveTokens)
    }

    @Test
    fun phaseSharesSumToOne() {
        assertEquals(1.0, PhaseBudgets.TOTAL_SHARE.toDouble(), 0.0001)
        assertEquals(8, PhaseBudgets.ALL.size)
        assertEquals(com.apex.agent.cluster.model.CognitionPhase.EXECUTE, PhaseBudgets.forPhase(com.apex.agent.cluster.model.CognitionPhase.EXECUTE).phase)
    }

    @Test
    fun strategySelectorRules() {
        assertEquals(ClusterStrategy.ABORT, ClusterStrategySelector.select(StrategyInput(remainingBudget = 0.05f)).strategy)
        assertEquals(ClusterStrategy.SERIALIZE, ClusterStrategySelector.select(StrategyInput(thermal = ThermalStatus.SEVERE)).strategy)
        assertEquals(ClusterStrategy.REPLAN, ClusterStrategySelector.select(StrategyInput(failureHistory = 3)).strategy)
        assertEquals(ClusterStrategy.ESCALATE, ClusterStrategySelector.select(StrategyInput(evidenceConflicts = 2)).strategy)
        assertEquals(ClusterStrategy.SERIALIZE, ClusterStrategySelector.select(StrategyInput(deviceClass = DeviceTier.T2, dependencyDensity = 0.7f)).strategy)
        assertEquals(ClusterStrategy.DECOMPOSE, ClusterStrategySelector.select(StrategyInput(deviceClass = DeviceTier.T2, predictedOutputTokens = 900L, contextCeiling = 1_000L)).strategy)
        assertEquals(ClusterStrategy.PARALLEL_FAN_OUT, ClusterStrategySelector.select(StrategyInput(deviceClass = DeviceTier.T2)).strategy)
        assertEquals(ClusterStrategy.SERIALIZE, ClusterStrategySelector.select(StrategyInput()).strategy)
    }

    private fun receipt(kind: ClusterEvidenceKind = ClusterEvidenceKind.TEST, exit: Int = 0, producer: String = "s-a") =
        EvidenceItem(kind = kind, producer = producer, summary = "gradle test", source = "gradle", exitCode = exit)

    private fun bundle(items: List<EvidenceItem>, reviewer: String? = "reviewer-1", hash: String = "h-a1") =
        EvidenceBundle(artifactId = "a1", producer = "s-a", items = items, reviewerProfileId = reviewer, includedContextHash = hash)

    @Test
    fun evidenceGateDecisions() {
        val gate = EvidenceGate()
        val proof = ExclusionProof(hashOfIncludedContext = "h-a1")
        assertEquals(GateResult.PASS, gate.evaluate(bundle(listOf(receipt())), proof).result)
        val missing = gate.evaluate(bundle(listOf(receipt(kind = ClusterEvidenceKind.LINT))), proof)
        assertEquals(GateResult.BLOCKED_AUDIT, missing.result)
        assertEquals(listOf(ClusterEvidenceKind.TEST), missing.missingKinds)
        assertEquals(GateResult.FAIL, gate.evaluate(bundle(listOf(receipt(exit = 1))), proof).result)
        assertEquals(GateResult.FAIL, gate.evaluate(bundle(listOf(receipt()), reviewer = null), proof).result)
        assertEquals(GateResult.FAIL, gate.evaluate(bundle(listOf(receipt()), reviewer = "s-a"), proof).result)
        assertEquals(GateResult.BLOCKED_AUDIT, gate.evaluate(bundle(listOf(receipt())), null).result)
        val leaky = ExclusionProof(excludesSecrets = false, hashOfIncludedContext = "h-a1")
        assertEquals(GateResult.BLOCKED_AUDIT, gate.evaluate(bundle(listOf(receipt())), leaky).result)
        assertEquals(GateResult.BLOCKED_AUDIT, gate.evaluate(bundle(listOf(receipt()), hash = "other"), proof).result)
    }

    private fun cand(slot: String, receipts: Int = 1, family: String = "fam-a") = ArbitrationCandidate(
        slotId = slot,
        profileId = "p-$slot",
        summary = slot,
        evidenceCount = 2,
        receiptKinds = setOf(ClusterEvidenceKind.TEST, ClusterEvidenceKind.BUILD, ClusterEvidenceKind.LINT).take(receipts).toSet(),
        acceptancePassed = 2,
        acceptanceTotal = 3,
        modelFamily = family,
    )

    @Test
    fun arbiterPrefersReceiptsAndRefusesConfidenceVotes() {
        val strong = cand("s-strong", receipts = 2)
        val weak = cand("s-weak", receipts = 1)
        assertEquals("s-strong", ConflictArbiter.arbitrate(listOf(weak, strong)).winnerSlotId)
        assertFalse(ConflictArbiter.arbitrate(listOf(weak, strong)).needsHuman)
        assertTrue(ConflictArbiter.arbitrate(listOf(cand("s-a"), cand("s-b"))).needsHuman)
        val timeout = ConflictArbiter.arbitrate(listOf(strong, weak), timedOut = true)
        assertTrue(timeout.leadRuling)
        assertEquals("s-strong", timeout.winnerSlotId)
        assertTrue(ConflictArbiter.arbitrate(listOf(strong), rule = ArbitrationRule.HUMAN).needsHuman)
        assertTrue(ConflictArbiter.arbitrate(listOf(cand("s-a"), cand("s-b")), rule = ArbitrationRule.CONTRACT_FIRST).needsHuman)
        assertEquals("s-a", ConflictArbiter.arbitrate(listOf(cand("s-a"))).winnerSlotId)
        assertTrue(ConflictArbiter.arbitrate(emptyList()).needsHuman)
    }

    @Test
    fun recoveryRoutingTable() {
        val retry = FailureRecovery.routeFor(ClusterFailureClass.NETWORK, 0, 0)
        assertEquals(RecoveryAction.RetrySameSlot(1_000L), retry.action)
        assertEquals(RecoveryAction.SwitchProfile(), FailureRecovery.routeFor(ClusterFailureClass.RATE_LIMITED, 2, 0).action)
        assertEquals(
            RecoveryAction.AskArbiter(ClusterFailureClass.TIMEOUT, 0),
            FailureRecovery.routeFor(ClusterFailureClass.TIMEOUT, 2, 0, fallbackAvailable = false).action,
        )
        assertEquals(RecoveryAction.BlockedAudit, FailureRecovery.routeFor(ClusterFailureClass.AUDIT_WRITE_FAILED, 0, 0).action)
        assertEquals(RecoveryAction.ReVerify, FailureRecovery.routeFor(ClusterFailureClass.EVIDENCE_MISSING, 0, 0).action)
        assertEquals(RecoveryAction.ReplayTool("k1"), FailureRecovery.routeFor(ClusterFailureClass.TOOL_ERROR, 0, 0, idempotencyKey = "k1").action)
        assertEquals(RecoveryAction.BackToExecute, FailureRecovery.routeFor(ClusterFailureClass.TEST_FAILED, 0, 1).action)
        assertEquals(RecoveryAction.AskArbiter(ClusterFailureClass.BUILD_FAILED, 2), FailureRecovery.routeFor(ClusterFailureClass.BUILD_FAILED, 0, 2).action)
        assertEquals(RecoveryAction.Fail, FailureRecovery.routeFor(ClusterFailureClass.USER_ABORT, 0, 0).action)
        assertEquals(RecoveryAction.Fail, FailureRecovery.routeFor(ClusterFailureClass.MODEL_REFUSED, 0, 0, fallbackAvailable = false).action)
        assertEquals(16_000L, FailureRecovery.backoffMs(9))
    }
}
