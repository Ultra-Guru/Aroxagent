package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ClusterPolicyIds
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.ForbiddenAction
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CognitionPolicyTest {

    @Test
    fun leadPolicyTable() {
        val lead = CognitionPolicies.LEAD
        assertEquals(ClusterPolicyIds.LEAD_BALANCED, lead.id)
        assertEquals(CognitionAction.ASK_USER, lead.decide(CognitionTrigger.GOAL_UNVERIFIABLE))
        assertEquals(CognitionAction.REPLAN, lead.decide(CognitionTrigger.DECOMPOSE_CYCLE))
        assertEquals(CognitionAction.REJECT_PARALLEL, lead.decide(CognitionTrigger.FILE_OVERLAP))
        assertEquals(CognitionAction.QUEUE, lead.decide(CognitionTrigger.NO_FREE_SLOT))
        assertEquals(CognitionAction.STOP, lead.decide(CognitionTrigger.ALL_VERIFIED))
        assertEquals(CognitionAction.PARTIAL_ANSWER, lead.decide(CognitionTrigger.BUDGET_EXHAUSTED))
        assertEquals(CognitionAction.PROCEED, lead.decide(CognitionTrigger.TIMEOUT))
        assertTrue(lead.forbids(ForbiddenAction.SELF_VERIFY))
        assertTrue(lead.forbids(ForbiddenAction.WRITE_SOURCE))
        assertFalse(lead.forbids(ForbiddenAction.LEAK_KEY))
    }

    @Test
    fun catalogCoversAllRolesWithThirteenPolicies() {
        assertEquals(13, CognitionPolicies.ALL.size)
        assertEquals(13, CognitionPolicies.ALL.map { it.id }.toSet().size)
        for (role in CognitionRole.entries) assertTrue(CognitionPolicies.forRole(role).isNotEmpty())
        assertTrue(CognitionPolicies.forPhase(CognitionPhase.EXECUTE).all { it.role == CognitionRole.WORKER })
        assertTrue(CognitionPolicies.forPhase(CognitionPhase.VERIFY).all { it.role == CognitionRole.REVIEWER })
        assertEquals(CognitionRole.SYNTHESIZER, CognitionPolicies.ownerRole(CognitionPhase.SYNTHESIZE))
        assertNull(CognitionPolicies.find("nope"))
        assertEquals(CognitionPolicies.SYNTHESIZER, CognitionPolicies.mustFind(CognitionPolicies.SYNTHESIZER.id))
    }

    @Test
    fun rolePoliciesForbidSelfVerification() {
        val worker = CognitionPolicies.WORKER_TDD
        assertEquals(CognitionAction.STOP, worker.decide(CognitionTrigger.ACCEPTANCE_PASS))
        assertEquals(CognitionAction.RETRY, worker.decide(CognitionTrigger.LOCAL_GATE_RED))
        assertTrue(worker.forbids(ForbiddenAction.WRITE_FOREIGN_FILE))
        assertTrue(CognitionPolicies.forRole(CognitionRole.REVIEWER).all { it.forbids(ForbiddenAction.SELF_VERIFY) })
        assertTrue(CognitionPolicies.forRole(CognitionRole.WORKER).all { it.forbids(ForbiddenAction.SELF_VERIFY) })
        assertTrue(CognitionPolicies.REVIEWER_SECURITY.forbids(ForbiddenAction.LEAK_KEY))
        assertTrue(CognitionPolicies.SYNTHESIZER.forbids(ForbiddenAction.NEW_FACTS_IN_SYNTHESIS))
        assertTrue(CognitionPolicies.ARBITER.forbids(ForbiddenAction.CONFIDENCE_ONLY_VOTE))
        assertEquals(CognitionAction.STOP, CognitionPolicies.SCOUT.decide(CognitionTrigger.PROBE_EMPTY))
    }

    @Test
    fun policySerializesRoundTrip() {
        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(CognitionPolicy.serializer(), CognitionPolicies.LEAD)
        val decoded = json.decodeFromString(CognitionPolicy.serializer(), encoded)
        assertEquals(CognitionPolicies.LEAD, decoded)
    }
}
