package com.apex.agent.cluster.model

import com.apex.agent.cluster.stream.ClusterStreamEvent
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 集群数据模型的契约：可验证判定、排除证明、钱包、用量口径与 schema 禁写档位键（INV-01）。 */
class ClusterModelsTest {

    private val tierKey = Regex(""""(mode|tier|deep_think|thinking_mode|thinking_level)"\s*:""")

    @Test
    fun `目标契约可验证需要非空目标与至少一条验收条件`() {
        assertFalse(GoalContract("").isVerifiable)
        assertFalse(GoalContract("重构鉴权模块").isVerifiable)
        assertFalse(GoalContract("重构鉴权模块", listOf(AcceptanceCriterion("  ", ClusterEvidenceKind.TEST))).isVerifiable)
        assertTrue(GoalContract("重构鉴权模块", listOf(AcceptanceCriterion("单测通过", ClusterEvidenceKind.TEST))).isVerifiable)
    }

    @Test
    fun `排除证明四项全真才成立`() {
        assertTrue(ExclusionProof().allTrue)
        assertFalse(ExclusionProof(excludesSecrets = false).allTrue)
        assertFalse(ExclusionProof(excludesPeerRawReasoning = false).allTrue)
    }

    @Test
    fun `钱包剩余比例夹在 0 到 1 且超支为 0`() {
        assertEquals(1f, ClusterBudget(id = "b", taskTokens = 100).headroom, 0.0001f)
        assertEquals(0.25f, ClusterBudget(id = "b", taskTokens = 100, usedTokens = 75).headroom, 0.0001f)
        assertEquals(0f, ClusterBudget(id = "b", taskTokens = 100, usedTokens = 150).headroom, 0.0001f)
        assertEquals(0f, ClusterBudget(id = "b", taskTokens = 0).headroom, 0.0001f)
        assertEquals(DEFAULT_TASK_TOKEN_BUDGET, ClusterBudget(id = "b").taskTokens)
    }

    @Test
    fun `用量口径为 input 加 output 加 cacheRead 的十分之一`() {
        val usage = ClusterUsage(promptTokens = 1000, completionTokens = 200, cachedTokens = 300)
        assertEquals(1030L, usage.billedTokens())
        val sum = usage + ClusterUsage(promptTokens = 10, completionTokens = 5, cachedTokens = 0)
        assertEquals(1010L, sum.promptTokens)
        assertEquals(205L, sum.completionTokens)
        assertEquals(1030L, sum.cachedTokens)
    }

    @Test
    fun `任务与流事件可序列化往返且不含档位键`() {
        val task = ClusterTask(
            id = "t1",
            goal = GoalContract("重构鉴权模块并补单测", listOf(AcceptanceCriterion("单测通过", ClusterEvidenceKind.TEST))),
            policyVersion = ClusterPolicyIds.LEAD_BALANCED,
            createdAt = 1_000L,
            deviceClass = DeviceTier.T3,
            slots = listOf(
                AgentSlot(
                    id = "s1", taskId = "t1", roleId = ClusterRoleCatalog.ARCHITECT, displayName = "架构师",
                    profileId = "cloud-strong", cognitionPolicyId = ClusterPolicyIds.LEAD_BALANCED,
                    grantId = "g1", walletId = "budget:t1",
                ),
            ),
        )
        val event = ClusterStreamEvent(
            seq = 7, taskId = "t1", runId = "r1", kind = EventKind.ARTIFACT_VERSIONED,
            visibility = StreamVisibility.STREAM, ts = 5L, correlationId = "c1",
            meta = mapOf(ClusterStreamEvent.META_FILE to "design.md", ClusterStreamEvent.META_VERSION to "3"),
        )
        val taskJson = Json.encodeToString(task)
        val eventJson = Json.encodeToString(event)
        for (json in listOf(taskJson, eventJson)) {
            assertFalse("持久化 schema 不得出现档位/模式键: $json", tierKey.containsMatchIn(json))
        }
        assertTrue(taskJson.contains("\"deviceClass\":\"T3\""))
        assertEquals(task, Json.decodeFromString<ClusterTask>(taskJson))
        assertEquals(event, Json.decodeFromString<ClusterStreamEvent>(eventJson))
        assertNotNull(task.slots.first().memoryScope)
        assertEquals("cluster:t1:s1", task.slots.first().memoryScope)
    }

    @Test
    fun `检查点与审计事件可序列化往返`() {
        val checkpoint = ClusterCheckpoint(
            id = "cp1", taskId = "t1", phase = CognitionPhase.EXECUTE, graphSnapshot = "{}",
            blackboardVersion = 4, artifactRefs = listOf("a1"), runtimeHandles = mapOf("s1" to "h1"),
            createdAt = 9L,
        )
        val audit = ClusterAuditEvent(
            seq = 1, correlationId = "c1", taskId = "t1", action = "ClusterDispatch",
            policyVersion = "lead.balanced@v1", at = 9L, slotId = "s1", toolId = ClusterToolIds.DISPATCH,
            argsDigest = "abcdef01", decision = "dispatch",
        )
        assertEquals(checkpoint, Json.decodeFromString<ClusterCheckpoint>(Json.encodeToString(checkpoint)))
        assertEquals(audit, Json.decodeFromString<ClusterAuditEvent>(Json.encodeToString(audit)))
        assertFalse(tierKey.containsMatchIn(Json.encodeToString(checkpoint)))
    }

    @Test
    fun `子任务与授权默认值安全`() {
        val sub = ClusterSubTask(
            id = "st1", taskId = "t1", assignee = "s1", objective = "写单测",
            contract = ContractBlock(subTaskId = "st1", fileOwnership = listOf("app/src/test")),
            idempotencyKey = "t1:st1",
        )
        assertEquals(SubTaskRunState.CREATED, sub.state)
        assertTrue(sub.dependsOn.isEmpty())
        val grant = ClusterToolGrant(id = "g1", slotId = "s1", expiresAt = 10L, nonce = "n1")
        assertEquals(ClusterRiskLevel.CONFIRM_REQUIRED, grant.riskCeiling)
        assertTrue(grant.audit)
        assertNull(grant.issuedBy)
        val envelope = ClusterEnvelope(id = "e1", kind = ClusterEnvelopeKind.FACT, body = "b", correlationId = "c", createdAt = 1L)
        assertNull(envelope.to)
    }
}
