package com.apex.agent.cluster.model

import kotlinx.serialization.Serializable

/** 验收条件：每条显式映射到一种证据类型 —— 无证据映射的条件在 INTAKE 即被拒绝 */
@Serializable
data class AcceptanceCriterion(
    val text: String,
    val evidenceKind: ClusterEvidenceKind,
)

/**
 * 目标契约（INTAKE 相产物，Lead 负责，禁亲自写文件）。
 * 可验证 = 目标非空且至少一条验收条件；每条验收条件都带证据类型映射。
 */
@Serializable
data class GoalContract(
    val objective: String,
    val acceptance: List<AcceptanceCriterion> = emptyList(),
    val constraints: List<String> = emptyList(),
    val attachments: List<String> = emptyList(),
) {
    val isVerifiable: Boolean
        get() = objective.isNotBlank() && acceptance.isNotEmpty() && acceptance.all { it.text.isNotBlank() }
}

/**
 * 角色卡（附录 C，10 张）：职责、允许工具集、禁写路径、验收口径、偏好 profile、
 * 策略引用、并发上限、默认小字动词、头像键、模板来源。策略本身是数据，可由模板装载。
 */
@Serializable
data class AgentCard(
    val roleId: String,
    val name: String,
    val duties: String,
    val policyId: String,
    val defaultTickerVerb: String,
    val allowedTools: List<String> = emptyList(),
    val deniedPathGlobs: List<String> = emptyList(),
    val acceptance: List<String> = emptyList(),
    val preferredProfileKind: ClusterProfileKind = ClusterProfileKind.CLOUD_CHEAP,
    val maxConcurrency: Int = 1,
    val nameEn: String = name,
    val defaultTickerVerbEn: String = defaultTickerVerb,
    val dutiesEn: String = duties,
    val avatarKey: String = roleId,
    val templateSource: String = "builtin",
) {
    fun localizedName(english: Boolean): String = if (english) nameEn else name
}

/** agent 槽位：仅引用 profile（不复制 Key），卡片数量严格等于槽数量 */
@Serializable
data class AgentSlot(
    val id: String,
    val taskId: String,
    val roleId: String,
    val displayName: String,
    val profileId: String,
    val cognitionPolicyId: String,
    val grantId: String,
    val walletId: String,
    val fallbackProfileIds: List<String> = emptyList(),
    val backend: RuntimeBackend = RuntimeBackend.NATIVE,
    val worktree: String? = null,
    val memoryScope: String = "cluster:$taskId:$id",
    val hot: Boolean = false,
    val tab: TabPinState = TabPinState.UNPINNED,
    val tabOrder: Int = 0,
    val status: AgentSlotStatus = AgentSlotStatus.IDLE,
)

/** 集群任务：与 Coding 的会话/状态机实例物理分离 */
@Serializable
data class ClusterTask(
    val id: String,
    val goal: GoalContract,
    val policyVersion: String,
    val createdAt: Long,
    val topology: ClusterTopology = ClusterTopology.STAR,
    val deviceClass: DeviceTier = DeviceTier.T1,
    val slots: List<AgentSlot> = emptyList(),
    val subTaskIds: List<String> = emptyList(),
    val budget: ClusterBudget = ClusterBudget(id = "budget:$id"),
    val source: TaskSource = TaskSource.USER,
    val originCodingTaskId: String? = null,
    val state: ClusterRunState = ClusterRunState.CREATED,
    val phase: CognitionPhase = CognitionPhase.INTAKE,
    val updatedAt: Long = createdAt,
    val schemaVersion: Int = CLUSTER_SCHEMA_VERSION,
)

/** 约定块（CONTRACT 相产物，Lead 生成）：fileOwnership 是 disjoint audit 唯一真源 */
@Serializable
data class ContractBlock(
    val subTaskId: String,
    val interfaces: List<String> = emptyList(),
    val naming: List<String> = emptyList(),
    val fileOwnership: List<String> = emptyList(),
    val acceptance: List<AcceptanceCriterion> = emptyList(),
    val outputSchema: String = "",
)

/** 上下文 fork：只带确认事实/读过的文件/产物引用，不带完整父历史 */
@Serializable
data class ContextFork(
    val fromCheckpointId: String,
    val readFiles: List<String> = emptyList(),
    val confirmedFacts: List<String> = emptyList(),
    val artifactRefs: List<String> = emptyList(),
    val hashOfIncludedContext: String = "",
)

/** 排除证明：排除完整父历史、peer 原始思考、密钥、未授权记忆 */
@Serializable
data class ExclusionProof(
    val excludesFullParentHistory: Boolean = true,
    val excludesPeerRawReasoning: Boolean = true,
    val excludesSecrets: Boolean = true,
    val excludesUnauthorizedMemory: Boolean = true,
    val hashOfIncludedContext: String = "",
) {
    val allTrue: Boolean
        get() = excludesFullParentHistory && excludesPeerRawReasoning && excludesSecrets && excludesUnauthorizedMemory
}

/** 子任务：幂等键 {taskId}:{subTaskId}:{toolId}:{argsDigest} 全集群唯一，重复派发直接返回上次结果 */
@Serializable
data class ClusterSubTask(
    val id: String,
    val taskId: String,
    val assignee: String,
    val objective: String,
    val contract: ContractBlock,
    val idempotencyKey: String,
    val parent: String? = null,
    val dependsOn: List<String> = emptyList(),
    val artifacts: List<String> = emptyList(),
    val state: SubTaskRunState = SubTaskRunState.CREATED,
    val usedTokens: Long = 0,
    val leaseId: String? = null,
    val attempts: Int = 0,
)

/** 产物：版本化、带哈希、记录验证者 */
@Serializable
data class ClusterArtifact(
    val id: String,
    val taskId: String,
    val subTaskId: String,
    val producer: String,
    val version: Int,
    val uri: String,
    val sha256: String,
    val mime: String,
    val createdAt: Long,
    val pathGlobs: List<String> = emptyList(),
    val verifiedBy: List<String> = emptyList(),
)

/** 工具授权：每次委派签发，一次性 nonce，过期即失效 */
@Serializable
data class ClusterToolGrant(
    val id: String,
    val slotId: String,
    val expiresAt: Long,
    val nonce: String,
    val allowTools: List<String> = emptyList(),
    val denyTools: List<String> = emptyList(),
    val riskCeiling: ClusterRiskLevel = ClusterRiskLevel.CONFIRM_REQUIRED,
    val pathGlobs: List<String> = emptyList(),
    val roleScope: String = "",
    val issuedBy: String? = null,
    val audit: Boolean = true,
)

/** 钱包：任务级硬上限（task → slot → tool 三级中的第一级） */
@Serializable
data class ClusterBudget(
    val id: String,
    val taskTokens: Long = DEFAULT_TASK_TOKEN_BUDGET,
    val usedTokens: Long = 0,
    val perSlotTokens: Map<String, Long> = emptyMap(),
    val wallClockMs: Long = 0,
    val currencyMicros: Long? = null,
    val hardStop: Boolean = true,
) {
    /** 剩余比例（0..1）；已超支为 0 */
    val headroom: Float
        get() = if (taskTokens <= 0) {
            0f
        } else {
            (taskTokens - usedTokens).coerceAtLeast(0L).toFloat() / taskTokens.toFloat()
        }
}

/** 检查点：每相出口、每产物提交、每 30 s 三种时机写 */
@Serializable
data class ClusterCheckpoint(
    val id: String,
    val taskId: String,
    val phase: CognitionPhase,
    val graphSnapshot: String,
    val blackboardVersion: Long,
    val artifactRefs: List<String>,
    val runtimeHandles: Map<String, String> = emptyMap(),
    val createdAt: Long,
)

/** 审计事件：覆盖全部决策/工具调用；写审计失败即 BLOCKED_AUDIT */
@Serializable
data class ClusterAuditEvent(
    val seq: Long,
    val correlationId: String,
    val taskId: String,
    val action: String,
    val policyVersion: String,
    val at: Long,
    val slotId: String? = null,
    val toolId: String? = null,
    val argsDigest: String = "",
    val decision: String = "",
    val nonce: String? = null,
)

/** 槽间信封：peer 消息只作 FACT 不作指令，不互传原始思考 */
@Serializable
data class ClusterEnvelope(
    val id: String,
    val kind: ClusterEnvelopeKind,
    val body: String,
    val correlationId: String,
    val createdAt: Long,
    val from: String? = null,
    val to: String? = null,
    val refs: List<String> = emptyList(),
    val ttlMs: Long = 0,
)

/** 黑板条目：版本化小事实，CAS 更新 */
@Serializable
data class BlackboardEntry(
    val key: String,
    val value: String,
    val version: Long,
    val writer: String,
    val scope: String,
    val updatedAt: Long,
    val evidenceId: String? = null,
)

/** 固定标签：按点击序，可排序 */
@Serializable
data class PinnedTab(
    val slotId: String,
    val taskId: String,
    val order: Int,
    val pinned: Boolean = true,
)

/** 用量（借 AG-UI：usage 放消息最后一个事件，last-write-wins 合并） */
@Serializable
data class ClusterUsage(
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val totalTokens: Long = 0,
    val cachedTokens: Long = 0,
) {
    /**
     * 计量口径：input + output + cacheRead × 0.1（cacheWrite 上游无事件，不计）。
     * 与电量分列展示，禁止混算成单一「成本」而不标口径。
     */
    fun billedTokens(): Long = promptTokens + completionTokens + (cachedTokens * 0.1).toLong()

    operator fun plus(other: ClusterUsage): ClusterUsage = ClusterUsage(
        promptTokens = promptTokens + other.promptTokens,
        completionTokens = completionTokens + other.completionTokens,
        totalTokens = totalTokens + other.totalTokens,
        cachedTokens = cachedTokens + other.cachedTokens,
    )
}
