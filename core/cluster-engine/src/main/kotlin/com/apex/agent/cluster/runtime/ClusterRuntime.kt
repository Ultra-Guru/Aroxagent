package com.apex.agent.cluster.runtime

import com.apex.agent.cluster.cognition.ClusterCognitionEngine
import com.apex.agent.cluster.cognition.CognitionEscalationOutcome
import com.apex.agent.cluster.cognition.CognitionEscalationRequest
import com.apex.agent.cluster.cognition.CognitionEscalationStatus
import com.apex.agent.cluster.cognition.CognitionPhaseHost
import com.apex.agent.cluster.cognition.CognitionSnapshot
import com.apex.agent.cluster.cognition.CognitionSubTaskOutcome
import com.apex.agent.cluster.cognition.CognitionSubTaskStatus
import com.apex.agent.cluster.cognition.CognitionPhaseOutcome
import com.apex.agent.cluster.cognition.CognitionDelegation
import com.apex.agent.cluster.cognition.CognitionResult
import com.apex.agent.cluster.cognition.CognitionRunOptions
import com.apex.agent.cluster.cognition.CognitionTraceEvent
import com.apex.agent.cluster.cognition.CognitionTraceSink
import com.apex.agent.cluster.cognition.CognitionPhaseTransition
import com.apex.agent.cluster.engine.AuditSink
import com.apex.agent.cluster.engine.AuditOutcome
import com.apex.agent.cluster.engine.ClusterAuditJournal
import com.apex.agent.cluster.stream.ClusterStreamEvent
import com.apex.agent.cluster.model.ClusterFailureClass
import com.apex.agent.cluster.model.ClusterToolGrant
import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.model.ClusterTask
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.EventKind
import com.apex.agent.cluster.model.StreamVisibility
import com.apex.agent.cluster.tools.ClusterToolCall
import com.apex.agent.cluster.tools.ClusterToolCatalog
import com.apex.agent.cluster.tools.ClusterToolFamily
import com.apex.agent.cluster.tools.ClusterToolHost
import com.apex.agent.cluster.tools.ClusterToolRoles
import com.apex.agent.cluster.tools.ClusterToolSpecs
import com.apex.agent.core.tools.AgentTool
import com.apex.agent.core.tools.ToolErrorCode
import com.apex.agent.core.tools.ToolExecutor
import com.apex.agent.core.tools.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * 运行时选项。escalation 必填（fail-closed：没有用户入口就不该有集群）；
 * localGate / remote / browser 为宿主端口，null 即对应工具族拒绝；
 * globalToolSource / globalToolExecutor 是槽位角色卡里通用工具（Read / Edit 等）的来源。
 */
class ClusterRuntimeOptions(
    val clock: () -> Long = System::currentTimeMillis,
    /** 槽位授权 TTL：认知引擎默认 120 s 对真实回合太短，运行时用提供者续租到这个窗口 */
    val leaseMs: Long = 900_000L,
    val maxSlots: Int = 8,
    val maxConcurrency: Int = 4,
    val escalation: suspend (CognitionEscalationRequest) -> CognitionEscalationOutcome,
    val confirm: suspend (ClusterToolCall) -> Boolean = { false },
    val localGate: ClusterLocalGatePort? = null,
    val remote: ClusterRemotePort? = null,
    val browser: ClusterBrowserPort? = null,
    val globalToolSource: (String) -> AgentTool? = { null },
    val globalToolExecutor: ToolExecutor? = null,
    /** 审计落点：null = 只进内存环（QueryAudit 可查，重启即失） */
    val auditSink: AuditSink? = null,
)

/** 页面快照（[ClusterRuntime.uiSnapshot] 的返回类型；事件驱动刷新） */
data class ClusterUiSnapshot(
    val taskId: String,
    val phase: CognitionPhase,
    val state: ClusterRunState,
    val pinnedTabs: List<String>,
    val tickerMode: String,
    val tickerSpeed: Int,
    val slotRoles: List<String>,
    val finalAnswer: String,
    val budgetTokens: Long,
    val usedTokens: Long,
    val running: Boolean,
)

/**
 * Agent 集群运行时：把认知循环（想）与槽位回合（做）缝在一起。
 *
 * - 实现 [CognitionPhaseHost]：plan = lead 槽位回合，execute = worker 槽位回合（并发受 [ClusterRuntimeOptions.maxConcurrency] 钳制）；
 * - 实现 [ClusterToolHost]（经 [SlotHostAdapter] 绑定调用槽位）：62 个集群工具落到会话原语上
 *   （黑板 / 钱包 / 租约 / 审计 / 事件日志 / 检查点）；
 * - 每槽一次 [ClusterToolCatalog.forSlot]：未授权工具整行不注册，授权经提供者续租，闸 fail-closed；
 * - 事件只进 [ClusterStreamJournal]：主流结论、ticker、详情重放都从这里读。
 */
class ClusterRuntime(
    private val agent: ClusterSlotAgent,
    internal val options: ClusterRuntimeOptions,
) : CognitionPhaseHost {

    private val engine = ClusterCognitionEngine()

    /** 审计环（QueryAudit 数据源）；sink 写失败时 journal 进 BLOCKED_AUDIT */
    private val auditRing = ArrayList<String>()
    private val auditSink: AuditSink = options.auditSink
        ?: AuditSink { line -> synchronized(auditRing) { auditRing.add(line); auditRing.size <= AUDIT_RING_MAX } }
    internal val audit = ClusterAuditJournal(auditSink, options.clock)

    @Volatile
    private var current: ClusterTaskSession? = null

    internal val session: ClusterTaskSession?
        get() = current

    /** 页面直读的事件流（主流 / ticker / 详情都从这里来） */
    val journal: com.apex.agent.cluster.engine.ClusterStreamJournal?
        get() = current?.journal

    /** 用户与 UI 内部动作直通口（不经模型工具面；对应 audience = USER / UI_INTERNAL 的工具） */
    suspend fun uiCommand(toolId: String, arguments: String): ToolResult {
        val s = current
            ?: return ToolResult.fail(ToolErrorCode.NOT_FOUND, "集群尚未启动，没有可用的用户命令。")
        val call = ClusterToolCall(toolId, arguments)
        return when (toolId) {
            com.apex.agent.cluster.model.ClusterToolIds.PIN_TAB,
            com.apex.agent.cluster.model.ClusterToolIds.UNPIN_TAB,
            com.apex.agent.cluster.model.ClusterToolIds.SET_TICKER,
            com.apex.agent.cluster.model.ClusterToolIds.QUERY_AUDIT,
            com.apex.agent.cluster.model.ClusterToolIds.EXPORT_TRACE,
            -> ClusterObserveOps.handle(s, call, "ui", this)

            com.apex.agent.cluster.model.ClusterToolIds.TERMINATE ->
                ClusterGraphOps.handle(s, call, "ui", ClusterToolRoles.USER, this)

            com.apex.agent.cluster.model.ClusterToolIds.EXPORT_EVIDENCE_PACK ->
                ClusterContextOps.handle(s, call, "ui", this)

            else -> ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "$toolId 不是用户 / UI 内部命令。")
        }
    }

    /** 页面快照：相位 / 状态 / 置顶 / ticker / 槽位 / 结论（事件驱动刷新） */
    suspend fun uiSnapshot(): ClusterUiSnapshot? {
        val s = current ?: return null
        return ClusterUiSnapshot(
            taskId = s.taskId,
            phase = s.phase,
            state = s.state,
            pinnedTabs = s.pinnedTabs.keys.toList(),
            tickerMode = s.tickerMode,
            tickerSpeed = s.tickerSpeed,
            slotRoles = s.subTasks.values.map { it.assignee }.distinct(),
            finalAnswer = s.finalAnswer,
            budgetTokens = s.task.budget.taskTokens,
            usedTokens = s.task.budget.usedTokens,
            running = !s.state.isTerminal && !s.abortRequested,
        )
    }

    /** 一次性入口：建会话、跑八相循环、收尾。同一个 ClusterRuntime 实例只跑一个任务。 */
    suspend fun run(task: ClusterTask, trace: CognitionTraceSink): CognitionResult {
        // 槽位池播种：任务没带槽位表时给默认编制（容量按设备档与热状态钳制，见 cognition）
        val seeded = if (task.slots.isEmpty()) task.copy(slots = defaultSlots(task.id)) else task
        val s = ClusterTaskSession(seeded.id, seeded, options.clock)
        current = s
        s.wallet.setLimit(LEAD_SLOT, task.budget.taskTokens)
        audit.reset()
        val started = audit.record(
            runId = s.runId, traceId = s.traceId, spanId = "run", consentId = null,
            action = "run_started", taskId = task.id, policyVersion = task.policyVersion,
        )
        if (started is AuditOutcome.Blocked) {
            return failed("审计落点不可用（audit_write_failed），按 BLOCKED_AUDIT 拒绝启动。")
        }
        emit(EventKind.RUN_STARTED, StreamVisibility.TICKER, LEAD_SLOT, task.goal.objective)
        val result = engine.run(
            s.task,
            this,
            ForwardingTraceSink(s, trace),
            CognitionRunOptions(
                clock = options.clock,
                leaseMs = options.leaseMs,
                maxConcurrency = options.maxConcurrency,
            ),
        )
        s.transitionTo(result.state)
        s.finalAnswer = result.finalAnswer
        emit(
            if (result.state == ClusterRunState.COMPLETED) EventKind.FINAL_ANSWER else EventKind.RUN_FINISHED,
            StreamVisibility.STREAM,
            null,
            result.finalAnswer,
        )
        return result
    }

    // ---- CognitionPhaseHost：想与做的边界 ----

    override suspend fun plan(
        task: ClusterTask,
        phase: CognitionPhase,
        policyIds: List<String>,
    ): CognitionPhaseOutcome {
        val s = current ?: return CognitionPhaseOutcome(ok = false, message = "no_session")
        val before = s.subTasks.size
        // SYNTHESIZE 相位的结论由 synthesizer 角色出（ClusterSynthesize 只对该角色开放）
        val planRole = if (phase == CognitionPhase.SYNTHESIZE) ClusterToolRoles.SYNTHESIZER else ROLE_LEAD
        val tools = slotTools(LEAD_SLOT, planRole, phase) { leadGrant(s) }
        val request = ClusterSlotRequest(
            taskId = s.taskId,
            slotId = LEAD_SLOT,
            roleId = planRole,
            phase = phase,
            objective = leadObjective(s, phase),
            contextLines = s.blackboardLines(),
            tools = tools,
            budgetTokens = (s.task.budget.taskTokens - s.task.budget.usedTokens).coerceAtLeast(0L),
            idempotencyKey = "plan:${s.taskId}:${phase.name}:${s.planSeq.incrementAndGet()}",
            journal = s.journal,
            runId = s.runId,
            correlationId = s.traceId,
        )
        val report = runGuarded { agent.runTurn(request) }
            ?: return CognitionPhaseOutcome(ok = false, message = "lead_turn_failed")
        val recorded = s.subTasks.values.drop(before)
        val subTasks = if (phase == CognitionPhase.DECOMPOSE) recorded else s.subTasks.values.toList()
        return CognitionPhaseOutcome(
            ok = report.ok,
            message = report.finalText,
            tokens = report.tokens,
            subTasks = subTasks,
            goal = s.goalContract ?: task.goal,
            answer = if (phase == CognitionPhase.SYNTHESIZE) s.finalAnswer.ifBlank { report.finalText } else null,
        )
    }

    override suspend fun execute(
        task: ClusterTask,
        decisions: List<CognitionDelegation>,
    ): List<CognitionSubTaskOutcome> = coroutineScope {
        val s = current ?: return@coroutineScope emptyList<CognitionSubTaskOutcome>()
        val gate = Semaphore(options.maxConcurrency.coerceAtLeast(1))
        decisions.map { decision ->
            async {
                gate.withPermit { runWorker(s, decision) }
            }
        }.awaitAll()
    }

    override suspend fun snapshot(): CognitionSnapshot {
        val s = current ?: return CognitionSnapshot(emptyList(), emptyList())
        return CognitionSnapshot(
            subTasks = s.subTasks.values.toList(),
            bundles = s.bundles.values.toList(),
            exclusionProofs = s.forks.mapValues { (_, fork) ->
                com.apex.agent.cluster.model.ExclusionProof(hashOfIncludedContext = fork.hashOfIncludedContext)
            },
            // 冲突不进引擎裁定轨道（候选无法机器构造时不硬造），Arbitrate 工具内部处置
            conflicts = emptyList(),
            failureHistory = s.failureHistory,
            thermal = s.thermal,
            predictedOutputTokens = s.predictedOutputTokens,
        )
    }

    override suspend fun escalate(
        task: ClusterTask,
        request: CognitionEscalationRequest,
    ): CognitionEscalationOutcome {
        val s = current
        emit(EventKind.CONFIRM_REQUIRED, StreamVisibility.STREAM, LEAD_SLOT, request.question)
        val outcome = options.escalation(request)
        if (s != null) {
            // 引擎会把答复并成验收条件；会话侧同步镜像（ClusterCreateTask / 快照读同一份）
            if (outcome.status == CognitionEscalationStatus.ANSWERED && outcome.answer.isNotBlank()) {
                val base = s.goalContract ?: task.goal
                if (base.acceptance.none { it.text == outcome.answer }) {
                    s.goalContract = base.copy(
                        acceptance = base.acceptance +
                            com.apex.agent.cluster.model.AcceptanceCriterion(
                                text = outcome.answer,
                                evidenceKind = com.apex.agent.cluster.model.ClusterEvidenceKind.TEST,
                            ),
                    )
                }
            }
            auditNote(s, "escalation:${outcome.status}", decision = request.question.take(120))
        }
        return outcome
    }

    override fun isAbortRequested(): Boolean = current?.abortRequested == true

    // ---- 槽位回合 ----

    private suspend fun runWorker(
        s: ClusterTaskSession,
        decision: CognitionDelegation,
    ): CognitionSubTaskOutcome {
        val sub = s.subTasks[decision.subTaskId]
        val roleId = s.roleOfSlot(decision.slotId, sub?.assignee)
        s.wallet.setLimit(decision.slotId, decision.walletTokens)
        emit(EventKind.STEP_STARTED, StreamVisibility.TICKER, decision.slotId, sub?.objective ?: decision.subTaskId)
        val grantProvider: () -> ClusterToolGrant = {
            // 工人回合的核心八件钉进授权：角色卡的差异不影响「交付 → 证据 → 评审」链
            decision.grant.copy(expiresAt = options.clock() + options.leaseMs, allowTools = WORKER_CORE_TOOLS)
        }
        val tools = slotTools(decision.slotId, roleId, CognitionPhase.EXECUTE, grantProvider)
        val context = ArrayList<String>()
        context += decision.fork.confirmedFacts
        context += decision.fork.readFiles.map { "read: $it" }
        context += decision.fork.artifactRefs.map { "artifact: $it" }
        val request = ClusterSlotRequest(
            taskId = s.taskId,
            slotId = decision.slotId,
            roleId = roleId,
            phase = CognitionPhase.EXECUTE,
            objective = sub?.objective ?: decision.subTaskId,
            subTaskId = decision.subTaskId,
            contextLines = context,
            tools = tools,
            budgetTokens = decision.walletTokens,
            idempotencyKey = decision.idempotencyKey,
            journal = s.journal,
            runId = s.runId,
            correlationId = s.traceId,
        )
        val report = runGuarded { agent.runTurn(request) }
        val outcome = when {
            report == null -> CognitionSubTaskOutcome(
                decision.subTaskId, decision.slotId, CognitionSubTaskStatus.FAILED,
                "slot_turn_failed", failure = ClusterFailureClass.MODEL_REFUSED,
            )

            report.askingUser != null -> CognitionSubTaskOutcome(
                decision.subTaskId, decision.slotId, CognitionSubTaskStatus.ASKING_USER, report.askingUser ?: "",
                tokens = report.tokens,
            )

            !report.ok -> {
                s.failureHistory += 1
                CognitionSubTaskOutcome(
                    decision.subTaskId, decision.slotId, CognitionSubTaskStatus.FAILED,
                    report.finalText, tokens = report.tokens, failure = report.failure ?: ClusterFailureClass.TOOL_ERROR,
                )
            }

            else -> {
                CognitionSubTaskOutcome(
                    decision.subTaskId, decision.slotId, CognitionSubTaskStatus.DONE,
                    report.finalText, tokens = report.tokens,
                    artifactIds = (sub?.artifacts ?: emptyList()).map { it },
                )
            }
        }
        s.markSubTask(decision.subTaskId) { st ->
            st.copy(usedTokens = st.usedTokens + (report?.tokens ?: 0L), attempts = st.attempts + 1)
        }
        emit(
            if (outcome.status == CognitionSubTaskStatus.DONE) EventKind.STEP_FINISHED else EventKind.RUN_ERROR,
            StreamVisibility.TICKER,
            decision.slotId,
            outcome.message.ifBlank { decision.subTaskId },
        )
        return outcome
    }

    // ---- ClusterToolHost：62 个工具的落点 ----

    /** 绑定槽位的宿主适配器：工具类无状态，槽位上下文在适配器里 */
    private class SlotHostAdapter(
        private val runtime: ClusterRuntime,
        private val slotId: String,
        private val roleId: String,
    ) : ClusterToolHost {
        override suspend fun invoke(call: ClusterToolCall): ToolResult = runtime.dispatch(call, slotId, roleId)
    }

    internal suspend fun dispatch(call: ClusterToolCall, slotId: String, roleId: String): ToolResult {
        val s = current
            ?: return ToolResult.fail(ToolErrorCode.NOT_FOUND, "集群尚未启动：${call.toolId} 需要一个活动任务")
        val spec = ClusterToolSpecs.of(call.toolId)
            ?: return ToolResult.fail(ToolErrorCode.INVALID_ARGUMENT, "${call.toolId} 不是集群工具")
        val audited = audit.record(
            runId = s.runId, traceId = s.traceId, spanId = "slot:$slotId", consentId = null,
            action = "tool", taskId = s.taskId, policyVersion = s.task.policyVersion,
            slotId = slotId, toolId = call.toolId,
            argsDigest = call.arguments.hashCode().toString(), decision = "dispatch:${spec.family}",
        )
        if (audited is AuditOutcome.Blocked) {
            return ToolResult.fail(ToolErrorCode.EXECUTION_FAILED, "审计写入失败，本次调用被阻断（BLOCKED_AUDIT）。")
        }
        emit(EventKind.TOOL_STARTED, StreamVisibility.DETAIL, slotId, call.toolId, call.toolId)
        val result = try {
            when (spec.family) {
                ClusterToolFamily.TASK_GRAPH, ClusterToolFamily.COGNITION ->
                    ClusterGraphOps.handle(s, call, slotId, roleId, this)
                ClusterToolFamily.CONTEXT -> ClusterContextOps.handle(s, call, slotId, this)
                ClusterToolFamily.COMMS -> ClusterContextOps.handle(s, call, slotId, this)
                ClusterToolFamily.VERIFY -> ClusterVerifyOps.handle(s, call, slotId, this)
                ClusterToolFamily.WORKSPACE -> ClusterWorkspaceOps.handle(s, call, slotId, this)
                ClusterToolFamily.OBSERVE -> ClusterObserveOps.handle(s, call, slotId, this)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.execution("${call.toolId} 执行失败：${e.message}")
        }
        emit(EventKind.TOOL_FINISHED, StreamVisibility.DETAIL, slotId, call.toolId + " " + (if (result.isSuccess) "ok" else "failed"), call.toolId)
        return result
    }

    /** 槽位工具面：未授权工具整行不注册；闸与确认钩挂在槽位私有执行器上 */
    internal fun slotTools(
        slotId: String,
        roleId: String,
        phase: CognitionPhase,
        grantProvider: () -> ClusterToolGrant,
    ) = ClusterToolCatalog(SlotHostAdapter(this, slotId, roleId)).forSlot(
        roleId = roleId,
        grant = grantProvider,
        phase = phase,
        global = options.globalToolSource,
        globalExecutor = options.globalToolExecutor,
        clock = options.clock,
        confirm = options.confirm,
    )

    private fun leadGrant(s: ClusterTaskSession): ClusterToolGrant = ClusterToolGrant(
        id = "grant:${s.taskId}:lead",
        slotId = LEAD_SLOT,
        expiresAt = options.clock() + options.leaseMs,
        nonce = "lead:${s.taskId}",
    )

    /** 默认槽位编制：执行双槽 + 验证 + 文档，其余补执行位；上限取自 options.maxSlots */
    private fun defaultSlots(taskId: String): List<com.apex.agent.cluster.model.AgentSlot> {
        val roster = listOf("android-expert", "android-expert", "verifier", "doc-writer")
        val count = options.maxSlots.coerceIn(1, 8)
        return (0 until count).map { index ->
            val roleId = roster.getOrNull(index) ?: "android-expert"
            val card = com.apex.agent.cluster.model.ClusterRoleCatalog.find(roleId)
            com.apex.agent.cluster.model.AgentSlot(
                id = "slot-${index + 1}",
                taskId = taskId,
                roleId = roleId,
                displayName = card?.name ?: roleId,
                profileId = "",
                cognitionPolicyId = card?.policyId ?: "lead",
                grantId = "",
                walletId = "",
            )
        }
    }

    private fun leadObjective(s: ClusterTaskSession, phase: CognitionPhase): String = when (phase) {
        CognitionPhase.INTAKE -> "补全目标契约：目标=${s.task.goal.objective}；缺验收标准时用 ClusterCreateTask 带上可判定的验收。"
        CognitionPhase.DECOMPOSE -> "用 ClusterDecompose 拆子任务：每条 objective :: assignee(角色) :: files(glob,分号分隔)。"
        CognitionPhase.CONTRACT -> "用 ClusterPublishContract 给每个子任务落契约块（文件所有权不得重叠）。"
        CognitionPhase.VERIFY -> "用 ClusterSubmitEvidence 复核证据包；缺口即退回，不放过红灯。"
        else -> "用 ClusterSynthesize 汇总已验证交付为最终结论。"
    }

    /** 轨迹转发：认知循环的相位切换同步进会话与事件流 */
    private inner class ForwardingTraceSink(
        private val s: ClusterTaskSession,
        private val delegate: CognitionTraceSink,
    ) : CognitionTraceSink {
        override suspend fun emit(event: CognitionTraceEvent) = delegate.emit(event)

        override suspend fun transition(transition: CognitionPhaseTransition) {
            delegate.transition(transition)
            s.enterPhase(transition.to)
            emit0(EventKind.PHASE_CHANGED, StreamVisibility.TICKER, null, "${transition.from.name}→${transition.to.name}：${transition.reason}")
        }
    }

    private suspend fun emit(kind: EventKind, visibility: StreamVisibility, slotId: String?, text: String, toolId: String? = null) =
        emit0(kind, visibility, slotId, text, toolId)

    private suspend fun emit0(kind: EventKind, visibility: StreamVisibility, slotId: String?, text: String, toolId: String? = null) {
        val s = current ?: return
        s.journal.emit(
            ClusterStreamEvent(
                seq = 0L,
                taskId = s.taskId,
                runId = s.runId,
                kind = kind,
                visibility = visibility,
                ts = 0L,
                correlationId = s.traceId,
                slotId = slotId,
                text = text,
                toolId = toolId,
                phase = s.phase,
            ),
        )
    }

    internal suspend fun auditNote(s: ClusterTaskSession, action: String, decision: String = "") {
        audit.record(
            runId = s.runId, traceId = s.traceId, spanId = "run", consentId = null,
            action = action, taskId = s.taskId, policyVersion = s.task.policyVersion, decision = decision.take(120),
        )
    }

    /** 审计环副本（QueryAudit 数据源；写失败由 journal 的 BLOCKED_AUDIT 语义兜底） */
    internal fun auditLines(): List<String> = synchronized(auditRing) { auditRing.toList() }

    /** agent 回合的护栏：异常一律按「模型拒绝」收场，不让单个槽位拖垮整轮 */
    private suspend fun runGuarded(block: suspend () -> ClusterSlotReport): ClusterSlotReport? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    private fun failed(reason: String): CognitionResult =
        CognitionResult(
            state = ClusterRunState.FAILED,
            phase = CognitionPhase.INTAKE,
            finalAnswer = "",
            gaps = listOf(reason),
            tokensUsed = 0L,
            partial = true,
            reason = reason,
        )

    companion object {
        const val LEAD_SLOT: String = "lead"
        const val ROLE_LEAD: String = "lead"
        const val AUDIT_RING_MAX: Int = 2_000

        /** 工人回合恒可用的核心工具（授权显式列出 → 装配优先级最高，不受角色卡差异影响） */
        val WORKER_CORE_TOOLS: List<String> = listOf(
            com.apex.agent.cluster.model.ClusterToolIds.READ_BLACKBOARD,
            com.apex.agent.cluster.model.ClusterToolIds.SUBMIT_ARTIFACT,
            com.apex.agent.cluster.model.ClusterToolIds.SUBMIT_EVIDENCE,
            com.apex.agent.cluster.model.ClusterToolIds.REQUEST_REVIEW,
            com.apex.agent.cluster.model.ClusterToolIds.ATTACH_EVIDENCE,
            com.apex.agent.cluster.model.ClusterToolIds.ASK_USER,
            com.apex.agent.cluster.model.ClusterToolIds.PUBLISH_FACT,
            com.apex.agent.cluster.model.ClusterToolIds.RUN_LOCAL_GATE,
        )
    }
}
