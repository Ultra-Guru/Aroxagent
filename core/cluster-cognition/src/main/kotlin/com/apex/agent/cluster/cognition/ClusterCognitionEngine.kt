package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.AcceptanceCriterion
import com.apex.agent.cluster.model.ClusterEvidenceKind
import com.apex.agent.cluster.model.ClusterFailureClass
import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.model.ClusterStrategy
import com.apex.agent.cluster.model.ClusterSubTask
import com.apex.agent.cluster.model.ClusterTask
import com.apex.agent.cluster.model.ClusterToolGrant
import com.apex.agent.cluster.model.ExclusionProof
import com.apex.agent.cluster.model.ClusterTraceKind
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.CognitionPhase.ARBITRATE
import com.apex.agent.cluster.model.CognitionPhase.CONTRACT
import com.apex.agent.cluster.model.CognitionPhase.DELEGATE
import com.apex.agent.cluster.model.CognitionPhase.DECOMPOSE
import com.apex.agent.cluster.model.CognitionPhase.EXECUTE
import com.apex.agent.cluster.model.CognitionPhase.INTAKE
import com.apex.agent.cluster.model.CognitionPhase.SYNTHESIZE
import com.apex.agent.cluster.model.CognitionPhase.VERIFY
import com.apex.agent.cluster.model.GateResult
import com.apex.agent.cluster.model.GoalContract
import com.apex.agent.cluster.model.ThermalStatus

/**
 * 八相认知循环（方案 §8）：INTAKE → DECOMPOSE → CONTRACT → DELEGATE → EXECUTE ↔ VERIFY →
 * ARBITRATE → SYNTHESIZE。循环只负责「想」：策略选择、派发决定、证据门、恢复路由、停止条件；
 * 「做」全部交给 [CognitionPhaseHost]。只有通过证据门的子任务才有资格进入综合。
 */
class ClusterCognitionEngine {

    suspend fun run(
        task: ClusterTask,
        host: CognitionPhaseHost,
        sink: CognitionTraceSink,
        options: CognitionRunOptions = CognitionRunOptions(),
    ): CognitionResult = CognitionLoop(task, host, sink, options).execute()

    /** 重规划：策略选择器给出中止 / 升级 / 重规划 / 串行时原样采纳，其余情况退回 REPLAN */
    fun replan(from: CognitionPhase, reason: String, input: StrategyInput): StrategyDecision {
        val decision = ClusterStrategySelector.select(input)
        return when (decision.strategy) {
            ClusterStrategy.ABORT,
            ClusterStrategy.ESCALATE,
            ClusterStrategy.REPLAN,
            ClusterStrategy.SERIALIZE,
            -> decision

            else -> StrategyDecision(strategy = ClusterStrategy.REPLAN, rule = "replan:$from", reason = reason)
        }
    }

    fun stopConditions(policyId: String): List<StopCondition> = CognitionPolicies.mustFind(policyId).stopConditions
}

private class CognitionLoop(
    private val task: ClusterTask,
    private val host: CognitionPhaseHost,
    private val sink: CognitionTraceSink,
    private val options: CognitionRunOptions,
) {
    private val lead: CognitionPolicy = CognitionPolicies.LEAD
    private val stopConditions: List<StopCondition> = listOf(
        StopCondition.UserAbort,
        StopCondition.BudgetThreshold(1.0f),
        StopCondition.ConsecutiveFailures(2),
    )

    private var effectiveTask: ClusterTask = task
    private var budget = CognitionBudget(totalTokens = task.budget.taskTokens)
    private var tokensUsed = 0L
    private var seq = 0L
    private var phase: CognitionPhase = CognitionPhase.INTAKE
    private var serial = false
    private var replans = 0
    private var verifyRounds = 0
    private var failures = 0
    private var blocked = false
    private var warned = false
    private var thermal = ThermalStatus.NORMAL
    private var graph = SubTaskGraph(emptyList())

    private val gaps = mutableListOf<String>()
    private val verified = mutableSetOf<String>()
    private val failed = mutableSetOf<String>()
    private val pendingVerify = mutableSetOf<String>()
    private val proofs = mutableMapOf<String, ExclusionProof>()

    suspend fun execute(): CognitionResult {
        trace(ClusterTraceKind.DECISION, "认知循环启动 · 预算 ${budget.totalTokens} tokens")
        var rounds = 0
        while (true) {
            rounds += 1
            if (rounds > options.maxRounds) {
                gaps += "认知循环轮次耗尽（${options.maxRounds} 轮）"
                return conclude(ClusterRunState.FAILED, "轮次耗尽，按已完成部分收尾。", "轮次耗尽", null)
            }
            if (!warned && budget.level != BudgetLevel.NORMAL) {
                warned = true
                trace(ClusterTraceKind.STOP, "预算 80% · 收尾中")
            }
            val stop = stopHit()
            if (stop != null) {
                val condition = stop.condition
                val state = when (condition) {
                    StopCondition.UserAbort -> ClusterRunState.PAUSED
                    is StopCondition.BudgetThreshold ->
                        if (verified.isEmpty()) ClusterRunState.FAILED else ClusterRunState.COMPLETED

                    else -> ClusterRunState.FAILED
                }
                trace(ClusterTraceKind.STOP, "停止：${stop.reason}")
                return conclude(state, partialHeadline(state), stop.reason, condition)
            }
            when (phase) {
                INTAKE -> runIntake()?.let { return it }
                DECOMPOSE -> runDecompose()?.let { return it }
                CONTRACT -> runContract()?.let { return it }
                DELEGATE -> {
                    trace(ClusterTraceKind.DELEGATE, "派发：${if (serial) "串行" else "并行"}")
                    enter(EXECUTE, "进入执行")
                }

                EXECUTE -> runExecute()?.let { return it }
                VERIFY -> runVerify()?.let { return it }
                ARBITRATE -> runArbitrate()?.let { return it }
                else -> return runSynthesize()
            }
        }
    }

    private suspend fun runIntake(): CognitionResult? {
        var goal = effectiveTask.goal
        if (!goal.isVerifiable) {
            val outcome = host.plan(effectiveTask, INTAKE, CognitionPolicies.forPhase(INTAKE).map { it.id })
            charge(null, outcome.tokens)
            val proposed = outcome.goal
            if (proposed != null) goal = proposed
        }
        if (goal.isVerifiable) {
            if (goal != effectiveTask.goal) effectiveTask = effectiveTask.copy(goal = goal)
            enter(DECOMPOSE, "目标可验证 · 进入拆解")
            return null
        }
        trace(ClusterTraceKind.ESCALATE, "目标不可验证 · ${lead.decide(CognitionTrigger.GOAL_UNVERIFIABLE)}")
        val escalation = host.escalate(
            effectiveTask,
            CognitionEscalationRequest(reason = "目标缺少可验证的验收标准", question = "请补充可以判定的验收标准"),
        )
        val answered = escalation.status == CognitionEscalationStatus.ANSWERED ||
            escalation.status == CognitionEscalationStatus.APPROVED
        if (!answered || escalation.answer.isBlank()) {
            gaps += "目标不可验证且未获补充"
            return conclude(ClusterRunState.CANCELLED, "", "目标不可验证 · 已取消", null)
        }
        val criterion = AcceptanceCriterion(text = escalation.answer, evidenceKind = ClusterEvidenceKind.TEST)
        val fixed = GoalContract(
            objective = goal.objective,
            acceptance = goal.acceptance + criterion,
            constraints = goal.constraints,
            attachments = goal.attachments,
        )
        effectiveTask = effectiveTask.copy(goal = fixed)
        trace(ClusterTraceKind.DECISION, "已补充验收标准 · 继续拆解")
        enter(DECOMPOSE, "验收标准已补充 · 进入拆解")
        return null
    }

    private suspend fun runDecompose(): CognitionResult? {
        val policyIds = CognitionPolicies.forPhase(DECOMPOSE).map { it.id }
        var outcome = host.plan(effectiveTask, DECOMPOSE, policyIds)
        charge(null, outcome.tokens)
        graph = SubTaskGraph(outcome.subTasks)
        var cycle = graph.hasCycle()
        while ((cycle || graph.size == 0) && replans < options.maxReplans) {
            replans += 1
            trace(ClusterTraceKind.DECISION, "拆解成环或为空 · 重新规划（第 $replans 次）")
            outcome = host.plan(effectiveTask, DECOMPOSE, policyIds)
            charge(null, outcome.tokens)
            graph = SubTaskGraph(outcome.subTasks)
            cycle = graph.hasCycle()
        }
        if (graph.size == 0) {
            gaps += "拆解为空：没有可执行的子任务"
            return conclude(ClusterRunState.FAILED, "拆解阶段没有产出可执行的子任务。", "拆解为空", null)
        }
        if (cycle) {
            serial = true
            graph = SubTaskGraph(breakCycle(graph.subTasks))
            trace(ClusterTraceKind.DECISION, "拆解依赖成环 · 改为按声明序串行执行")
        }
        val decision = ClusterStrategySelector.select(strategyInput())
        trace(ClusterTraceKind.DECISION, "策略 ${decision.strategy} · ${decision.reason}")
        when (decision.strategy) {
            ClusterStrategy.ABORT -> {
                gaps += "策略选择器判定中止：${decision.reason}"
                return conclude(ClusterRunState.FAILED, partialHeadline(ClusterRunState.FAILED), decision.reason, null)
            }

            ClusterStrategy.SERIALIZE -> serial = true
            ClusterStrategy.ESCALATE -> {
                serial = true
                trace(ClusterTraceKind.ESCALATE, "证据冲突 · 无人工裁决入口，降级串行并继续")
            }

            else -> Unit
        }
        if (outcome.timedOut && PhaseBudgets.forPhase(DECOMPOSE).onTimeout == PhaseTimeoutAction.SERIALIZE) {
            serial = true
            trace(ClusterTraceKind.DECISION, "拆解无进展超时 · 按预算表改串行")
        }
        enter(CONTRACT, "子任务 ${graph.size} 个 · 进入契约与 disjoint audit")
        return null
    }

    private suspend fun runContract(): CognitionResult? {
        val outcome = host.plan(effectiveTask, CONTRACT, CognitionPolicies.forPhase(CONTRACT).map { it.id })
        charge(null, outcome.tokens)
        if (outcome.subTasks.isNotEmpty()) graph = SubTaskGraph(outcome.subTasks)
        val audit = DisjointAudit.audit(graph)
        trace(
            ClusterTraceKind.GATE,
            "disjoint audit：重叠 ${audit.overlappingPairs.size} 对 · 重叠率 ${audit.overlapFraction}",
        )
        if (!audit.allowParallel) {
            val action = lead.decide(CognitionTrigger.FILE_OVERLAP)
            if (action == CognitionAction.REJECT_PARALLEL || action == CognitionAction.SERIALIZE) {
                serial = true
                trace(ClusterTraceKind.DECISION, "文件归属重叠 · $action · 改串行")
            }
        }
        enter(DELEGATE, "契约就绪 · ${if (serial) "串行派发" else "并行派发"}")
        return null
    }

    private suspend fun runExecute(): CognitionResult? {
        val snapshot = host.snapshot()
        thermal = snapshot.thermal
        val liveGraph = SubTaskGraph(snapshot.subTasks)
        // 成环的快照不能覆盖拆环后的图，否则就绪集永远为空
        if (snapshot.subTasks.isNotEmpty() && !liveGraph.hasCycle()) graph = liveGraph
        if (ThermalPolicy.shouldDrain(thermal)) {
            gaps += "热状态 SEVERE · 停止派发"
            return conclude(ClusterRunState.DRAINING, "设备过热，按已完成部分收尾并保存检查点。", "热状态 SEVERE", null)
        }
        if (budget.level != BudgetLevel.NORMAL || !ThermalPolicy.allowsDispatch(thermal)) {
            if (pendingVerify.isNotEmpty()) enter(VERIFY, "预算告急或热限流 · 只验证已产出部分") else enter(ARBITRATE, "不再派发")
            return null
        }
        val readyList = graph.ready(settled()).filter { it.id !in pendingVerify }
        val batch = readyList.take(capacity())
        if (batch.isEmpty()) {
            if (pendingVerify.isNotEmpty()) {
                enter(VERIFY, "有 ${pendingVerify.size} 个产物待验证")
            } else {
                enter(ARBITRATE, "没有待执行的子任务")
            }
            return null
        }
        val decisions = batch.map { decide(it) }
        trace(
            ClusterTraceKind.DELEGATE,
            "派发 ${decisions.size} 个子任务：" + decisions.joinToString { "${it.subTaskId}→${it.slotId}" },
        )
        val outcomes = host.execute(effectiveTask, decisions)
        for (outcome in outcomes) {
            charge(outcome.slotId, outcome.tokens)
            when (outcome.status) {
                CognitionSubTaskStatus.DONE -> {
                    pendingVerify += outcome.subTaskId
                    failures = 0
                }

                CognitionSubTaskStatus.ASKING_USER -> onAsking(outcome)
                CognitionSubTaskStatus.FAILED -> onFailure(outcome, decisions)
                CognitionSubTaskStatus.ABORTED -> {
                    failed += outcome.subTaskId
                    gaps += "${outcome.subTaskId}（执行被中止）"
                }
            }
        }
        if (pendingVerify.isNotEmpty()) enter(VERIFY, "有 ${pendingVerify.size} 个产物待验证")
        return null
    }

    private suspend fun runVerify(): CognitionResult? {
        verifyRounds += 1
        val review = host.plan(effectiveTask, VERIFY, CognitionPolicies.forPhase(VERIFY).map { it.id })
        charge(null, review.tokens)
        val snapshot = host.snapshot()
        thermal = snapshot.thermal
        val bundles = snapshot.bundles.associateBy { it.artifactId }
        for (subTaskId in pendingVerify.toList()) {
            val bundle = bundles[subTaskId]
            val outcome = if (bundle == null) null else options.gate.evaluate(bundle, proofs[subTaskId])
            val summary = when {
                bundle == null -> "没有证据包"
                outcome == null -> "证据包为空"
                else -> outcome.reasons.joinToString("；").ifBlank { outcome.result.toString() }
            }
            trace(ClusterTraceKind.GATE, "$subTaskId · ${outcome?.result ?: GateResult.FAIL} · $summary")
            if (outcome != null && outcome.passed) {
                verified += subTaskId
                pendingVerify -= subTaskId
                failures = 0
                continue
            }
            pendingVerify -= subTaskId
            if (outcome != null && outcome.result == GateResult.BLOCKED_AUDIT) {
                blocked = true
                gaps += "$subTaskId（审计写入失败 · BLOCKED_AUDIT）"
            } else if (verifyRounds <= options.maxVerifyRounds) {
                trace(ClusterTraceKind.DECISION, "$subTaskId 门禁未过 · 退回执行 / 重审（第 $verifyRounds 次）")
            } else {
                failed += subTaskId
                gaps += "$subTaskId（$summary）"
            }
        }
        val stranded = graph.subTasks.filter { st ->
            st.id !in settled() && st.id !in pendingVerify && st.dependsOn.any { it in failed }
        }
        for (st in stranded) {
            failed += st.id
            gaps += "${st.id}（依赖的子任务失败，未执行）"
        }
        if (hasWork() && budget.level == BudgetLevel.NORMAL && ThermalPolicy.allowsDispatch(thermal)) {
            enter(EXECUTE, "验证完成 · 继续执行剩余子任务")
        } else {
            enter(ARBITRATE, "验证完成 · 已验证 ${verified.size} / ${graph.size}")
        }
        return null
    }

    private suspend fun runArbitrate(): CognitionResult? {
        val snapshot = host.snapshot()
        for (conflict in snapshot.conflicts) {
            var verdict = ConflictArbiter.arbitrate(conflict.candidates)
            if (verdict.needsHuman) {
                trace(ClusterTraceKind.ESCALATE, "${conflict.subject} · ${verdict.rationale}")
                val escalation = host.escalate(
                    effectiveTask,
                    CognitionEscalationRequest(
                        reason = verdict.rationale,
                        question = "证据冲突：${conflict.subject}",
                        options = conflict.candidates.map { it.summary },
                    ),
                )
                verdict = ConflictArbiter.arbitrate(conflict.candidates, timedOut = true)
            }
            val winner = if (verdict.winner != null) "采纳 ${verdict.winnerSlotId}" else "未裁定"
            val ruling = if (verdict.leadRuling) "（Lead 裁定并标注）" else ""
            trace(ClusterTraceKind.ARBITRATE, "${conflict.subject} · $winner$ruling · ${verdict.rationale}")
            if (verdict.winner == null) gaps += "${conflict.subject}（证据冲突未裁定）"
        }
        enter(SYNTHESIZE, "进入综合")
        return null
    }

    private suspend fun runSynthesize(): CognitionResult {
        if (blocked) {
            return conclude(ClusterRunState.FAILED, "审计写入失败，结果不可信（BLOCKED_AUDIT）。", "审计写入失败", null)
        }
        if (verified.isEmpty()) {
            return conclude(ClusterRunState.FAILED, "没有任何子任务通过证据门，不能给出结论。", "没有通过验证的交付", null)
        }
        if (gaps.isNotEmpty() || budget.level != BudgetLevel.NORMAL) {
            gaps.addAll(pendingVerify.map { "$it（未验证）" })
            return conclude(
                ClusterRunState.COMPLETED,
                "部分子任务未闭环，以下只汇总已验证的交付：${verified.joinToString("、")}。",
                "部分完成 · 存在未闭环项",
                null,
            )
        }
        val outcome = host.plan(effectiveTask, SYNTHESIZE, CognitionPolicies.forPhase(SYNTHESIZE).map { it.id })
        charge(null, outcome.tokens)
        val answer = outcome.answer ?: ""
        if (answer.isBlank()) {
            return conclude(ClusterRunState.FAILED, "综合阶段没有产出结论。", "综合未产出", null)
        }
        return conclude(ClusterRunState.COMPLETED, answer, "全部子任务通过验证", null)
    }

    private fun decide(sub: ClusterSubTask): CognitionDelegation {
        val slots = effectiveTask.slots
        val slot = slots.firstOrNull { it.id == sub.assignee } ?: slots.firstOrNull()
        val slotId = slot?.id ?: "slot:${sub.id}"
        val dependencyArtifacts = sub.dependsOn.mapNotNull { graph.find(it)?.artifacts }.flatten()
        val forkBundle = ContextForkBuilder.build(
            fromCheckpointId = "cp:${task.id}:${sub.id}",
            readFiles = sub.contract.fileOwnership,
            confirmedFacts = sub.contract.acceptance.map { it.text },
            artifactRefs = dependencyArtifacts + sub.artifacts,
        )
        proofs[sub.id] = forkBundle.proof
        val wallet = if (graph.size == 0) 0L else budget.totalTokens / graph.size
        return CognitionDelegation(
            subTaskId = sub.id,
            slotId = slotId,
            policyId = slot?.cognitionPolicyId ?: lead.id,
            fork = forkBundle.fork,
            grant = ClusterToolGrant(
                id = "grant:${task.id}:${sub.id}",
                slotId = slotId,
                expiresAt = options.clock() + options.leaseMs,
                nonce = forkBundle.fork.hashOfIncludedContext.take(12),
                pathGlobs = sub.contract.fileOwnership,
            ),
            walletTokens = wallet,
            idempotencyKey = ClusterIdempotency.key(task.id, sub.id, "execute", sub.idempotencyKey),
        )
    }

    private suspend fun onAsking(outcome: CognitionSubTaskOutcome) {
        val escalation = host.escalate(
            effectiveTask,
            CognitionEscalationRequest(
                reason = "子任务需要用户确认",
                question = outcome.message.ifBlank { "请确认是否继续执行 ${outcome.subTaskId}" },
            ),
        )
        if (escalation.status == CognitionEscalationStatus.ANSWERED ||
            escalation.status == CognitionEscalationStatus.APPROVED
        ) {
            trace(ClusterTraceKind.ESCALATE, "${outcome.subTaskId} · 用户已答复，重新排队")
        } else {
            failed += outcome.subTaskId
            gaps += "${outcome.subTaskId}（等待用户确认未果）"
        }
    }

    private suspend fun onFailure(outcome: CognitionSubTaskOutcome, decisions: List<CognitionDelegation>) {
        val sub = graph.find(outcome.subTaskId)
        val failure = outcome.failure ?: ClusterFailureClass.TOOL_ERROR
        failures += 1
        val key = decisions.firstOrNull { it.subTaskId == outcome.subTaskId }?.idempotencyKey
        val slot = effectiveTask.slots.firstOrNull { it.id == outcome.slotId }
        val recovery = FailureRecovery.routeFor(
            failure = failure,
            attempts = sub?.attempts ?: 0,
            consecutiveFailures = failures,
            idempotencyKey = key,
            fallbackAvailable = slot?.fallbackProfileIds?.isNotEmpty() == true,
        )
        trace(ClusterTraceKind.DECISION, "${outcome.subTaskId} 失败（$failure）· ${recovery.reason}")
        when (recovery.action) {
            RecoveryAction.BlockedAudit -> {
                blocked = true
                gaps += "${outcome.subTaskId}（${recovery.reason}）"
            }

            is RecoveryAction.Fail -> {
                failed += outcome.subTaskId
                gaps += "${outcome.subTaskId}（${recovery.reason}）"
            }

            is RecoveryAction.AskArbiter -> {
                replans += 1
                if (replans > options.maxReplans) {
                    failed += outcome.subTaskId
                    gaps += "${outcome.subTaskId}（${recovery.reason}，重规划次数耗尽）"
                }
            }

            is RecoveryAction.ReVerify -> pendingVerify += outcome.subTaskId
            else -> Unit
        }
    }

    private suspend fun strategyInput(): StrategyInput {
        val snapshot = host.snapshot()
        thermal = snapshot.thermal
        return StrategyInput(
            topology = effectiveTask.topology,
            dependencyDensity = graph.dependencyDensity,
            predictedOutputTokens = snapshot.predictedOutputTokens,
            evidenceConflicts = snapshot.conflicts.size,
            failureHistory = snapshot.failureHistory,
            deviceClass = effectiveTask.deviceClass,
            remainingBudget = budget.headroomFraction,
            thermal = snapshot.thermal,
            slots = effectiveTask.slots.size,
            fileOwnershipOverlap = graph.fileOwnershipOverlap(),
        )
    }

    private fun capacity(): Int {
        val hotLimit = DeviceClassPolicy.hotSlotLimit(effectiveTask.deviceClass, effectiveTask.slots.size)
        val cap = if (serial) 1 else minOf(hotLimit, options.maxConcurrency)
        return ThermalPolicy.concurrencyCap(cap, thermal)
    }

    private fun hasWork(): Boolean = graph.ready(settled()).any { it.id !in pendingVerify }

    private fun settled(): Set<String> = verified + failed

    private fun stopHit(): StopVerdict? = StopConditionEvaluator.firstHit(
        stopConditions,
        StopSnapshot(
            budgetFraction = budget.spentFraction,
            consecutiveFailures = failures,
            abortRequested = host.isAbortRequested(),
        ),
    )

    private fun charge(slotId: String?, tokens: Long) {
        val safe = tokens.coerceAtLeast(0L)
        budget = budget.charge(slotId, safe)
        tokensUsed += safe
    }

    private suspend fun trace(kind: ClusterTraceKind, summary: String) {
        seq += 1
        sink.emit(
            CognitionTraceEvent(
                seq = seq,
                correlationId = task.id,
                taskId = task.id,
                slotId = null,
                phase = phase,
                kind = kind,
                summary = summary,
                at = options.clock(),
            ),
        )
    }

    private suspend fun enter(next: CognitionPhase, reason: String) {
        sink.transition(
            CognitionPhaseTransition(from = phase, to = next, reason = reason, tokens = tokensUsed, at = options.clock()),
        )
        phase = next
    }

    private fun partialHeadline(state: ClusterRunState): String {
        val done = if (verified.isEmpty()) "" else "已验证交付：${verified.joinToString("、")}。"
        return "任务以 $state 收尾。$done 未闭环：${gaps.joinToString("；")}"
    }

    private fun conclude(state: ClusterRunState, answer: String, reason: String, stop: StopCondition?): CognitionResult {
        val fullAnswer = if (gaps.isEmpty()) answer else "$answer\n未完成：${gaps.joinToString("；")}"
        return CognitionResult(
            state = state,
            phase = phase,
            finalAnswer = fullAnswer,
            gaps = gaps.toList(),
            tokensUsed = tokensUsed,
            partial = gaps.isNotEmpty(),
            reason = reason,
            stopCondition = stop,
        )
    }

    private fun breakCycle(subTasks: List<ClusterSubTask>): List<ClusterSubTask> {
        val seen = mutableSetOf<String>()
        return subTasks.map { st ->
            val kept = st.dependsOn.filter { it in seen }
            seen += st.id
            if (kept.size == st.dependsOn.size) st else st.copy(dependsOn = kept)
        }
    }
}
