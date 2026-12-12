package com.apex.agent.cluster.runtime

import com.apex.agent.cluster.engine.ClusterBlackboard
import com.apex.agent.cluster.engine.ClusterRunScope
import com.apex.agent.cluster.engine.ClusterStreamJournal
import com.apex.agent.cluster.engine.SlotWallet
import com.apex.agent.cluster.engine.WorkspaceLeaseRegistry
import com.apex.agent.cluster.model.ClusterArtifact
import com.apex.agent.cluster.model.ClusterCheckpoint
import com.apex.agent.cluster.model.ClusterEnvelope
import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.model.ClusterSubTask
import com.apex.agent.cluster.model.ClusterTask
import com.apex.agent.cluster.model.ClusterRoleCatalog
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.ContextFork
import com.apex.agent.cluster.model.GoalContract
import com.apex.agent.cluster.model.PinnedTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/** 冲突记录（DisjointAudit / 评审发现的对立结论，供 ARBITRATE 相位裁定） */
data class ClusterRuntimeConflict(
    val conflictId: String,
    val subject: String,
    val slotIds: List<String>,
    val reason: String,
)

/** 隔离记录（Quarantine 工具落下的条目） */
data class ClusterQuarantineEntry(
    val entryId: String,
    val reason: String,
    val by: String,
    val at: Long,
)

/**
 * 一次集群任务的可变现场：子任务图、黑板、钱包、租约、信封、产物、证据包、检查点、UI 状态。
 * 运行时单实例管一个任务；所有变更经 ClusterRuntime 的家族处理器，处理器按（会话 + 调用槽位）读写。
 */
class ClusterTaskSession(
    val taskId: String,
    initialTask: ClusterTask,
    internal val clock: () -> Long,
) {
    /** 引擎视角的任务快照（goal / topology / state 由运行时同步更新） */
    var task: ClusterTask = initialTask
        private set

    var state: ClusterRunState = initialTask.state
        private set

    var phase: CognitionPhase = initialTask.phase
        private set

    var finalAnswer: String = ""
        internal set

    /** 目标契约（CreateTask 落下；INTAKE 相 plan 从这里取） */
    var goalContract: GoalContract? = null
        internal set

    /** plan 回合序号（幂等键成分） */
    internal val planSeq = AtomicLong(0L)

    /** 黑板回执序号：回执幂等键必须全局唯一，重复会被黑板当同一次提交 */
    internal val factSeq = AtomicLong(0L)

    var runId: String = "run:$taskId:0"
        internal set

    var traceId: String = "trace:$taskId"
        internal set

    var abortRequested: Boolean = false
        internal set

    var thermal: com.apex.agent.cluster.model.ThermalStatus = com.apex.agent.cluster.model.ThermalStatus.NORMAL
        internal set

    var predictedOutputTokens: Long = 0L
        internal set

    var failureHistory: Int = 0
        internal set

    /** 停止条件（SetStopCondition 落下，GetCapacity / 快照汇报） */
    val stopConditions = LinkedHashSet<String>()

    /** 子任务图（按声明序） */
    val subTasks = LinkedHashMap<String, ClusterSubTask>()

    /** 契约块版本：每次 PublishContract 递增 */
    var contractVersion: Int = 0
        internal set

    /** 派单决定：decisionId → (subTaskId, slotId, policyId) */
    data class AssignmentDecision(
        val decisionId: String,
        val subTaskId: String,
        val slotId: String,
        val policyId: String,
    )

    val decisions = LinkedHashMap<String, AssignmentDecision>()
    var dispatchSeq: Long = 0L
        internal set

    /** 上下文 fork：subTaskId → fork（MaterializeContext / ForkContext 落下） */
    val forks = LinkedHashMap<String, ContextFork>()

    /** 产物：artifactId → 版本链（List 按 version 升序，尾为最新） */
    val artifacts = LinkedHashMap<String, MutableList<ClusterArtifact>>()
    var artifactSeq: Int = 0
        internal set

    /** 证据包：按子任务收（认知引擎按 subTaskId 查证据包） */
    val bundles = LinkedHashMap<String, com.apex.agent.cluster.cognition.EvidenceBundle>()

    /** 槽间信封（写入序） */
    val envelopes = ArrayList<ClusterEnvelope>()
    var envelopeSeq: Long = 0L
        internal set

    /** 冲突与隔离 */
    val conflicts = ArrayList<ClusterRuntimeConflict>()
    val quarantined = LinkedHashMap<String, ClusterQuarantineEntry>()

    /** 检查点（写入序；Pause / 每相出口落下） */
    val checkpoints = LinkedHashMap<String, ClusterCheckpoint>()
    var checkpointSeq: Long = 0L
        internal set

    /** UI 状态：置顶标签（点击序）与 ticker */
    val pinnedTabs = LinkedHashMap<String, PinnedTab>()
    var tickerMode: String = "action"
        internal set
    var tickerSpeed: Int = 1
        internal set

    /** 黑板 / 钱包 / 租约 / 审计（每任务一套原语） */
    val blackboard = ClusterBlackboard(clock = clock)
    val wallet = SlotWallet()
    val leases = WorkspaceLeaseRegistry(clock = clock)

    /** slot 协程挂在这里：生命周期是一次集群 run，不是一次模型调用（方案 §13） */
    val scope = ClusterRunScope(CoroutineScope(Dispatchers.Default))

    /** 事件流（页面主流 / ticker / 详情重放的唯一来源） */
    val journal = ClusterStreamJournal(clock = clock)

    /** 结构化锁：家族处理器里「读-改-写」的复合操作都要拿这把锁 */
    val mutex = Mutex()

    internal fun updateTask(transform: (ClusterTask) -> ClusterTask) {
        task = transform(task)
    }

    /** 槽位角色：先查槽位卡，再认子任务的 assignee（若是角色 id），兜底 android-expert */
    fun roleOfSlot(slotId: String, assignee: String?): String {
        task.slots.firstOrNull { it.id == slotId }?.let { return it.roleId }
        if (assignee != null && ClusterRoleCatalog.find(assignee) != null) return assignee
        return "android-expert"
    }

    fun markSubTask(subTaskId: String, transform: (ClusterSubTask) -> ClusterSubTask) {
        subTasks[subTaskId]?.let { subTasks[subTaskId] = transform(it) }
    }

    internal fun transitionTo(next: ClusterRunState) {
        state = next
        updateTask { it.copy(state = next) }
    }

    internal fun enterPhase(next: CognitionPhase) {
        phase = next
        updateTask { it.copy(phase = next, updatedAt = clock()) }
    }

    /** 给引擎看的稳定快照（副本，防外部改内部集合） */
    suspend fun blackboardLines(scope: String? = null, key: String? = null): List<String> {
        val entries = blackboard.snapshot()
        return entries.asSequence()
            .filter { (key == null || it.key == key) && (scope == null || it.scope == scope) }
            .map { "${it.key}=${it.value}@${it.version} by ${it.writer}" }
            .toList()
    }
}
