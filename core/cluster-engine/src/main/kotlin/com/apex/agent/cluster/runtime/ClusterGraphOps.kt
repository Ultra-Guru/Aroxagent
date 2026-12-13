package com.apex.agent.cluster.runtime

import com.apex.agent.cluster.engine.ClusterRunMachine
import com.apex.agent.cluster.model.AcceptanceCriterion
import com.apex.agent.cluster.model.ClusterEvidenceKind
import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.model.ClusterSubTask
import com.apex.agent.cluster.model.ClusterTopology
import com.apex.agent.cluster.model.ClusterToolIds
import com.apex.agent.cluster.model.ContractBlock
import com.apex.agent.cluster.model.ContextFork
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.GoalContract
import com.apex.agent.cluster.model.SubTaskRunState
import com.apex.agent.cluster.cognition.ClusterStrategySelector
import com.apex.agent.cluster.cognition.CognitionEscalationRequest
import com.apex.agent.cluster.cognition.CognitionEscalationStatus
import com.apex.agent.cluster.cognition.CognitionPolicies
import com.apex.agent.cluster.cognition.StrategyInput
import com.apex.agent.cluster.tools.ClusterToolCall
import com.apex.agent.core.tools.ToolErrorCode
import com.apex.agent.core.tools.ToolResult
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** TASK_GRAPH 与 COGNITION 两族的落点：任务图、相位、预算估算、策略选择 */
internal object ClusterGraphOps {

    suspend fun handle(
        s: ClusterTaskSession,
        call: ClusterToolCall,
        slotId: String,
        roleId: String,
        runtime: ClusterRuntime,
    ): ToolResult {
        val args = call.args()
        return s.mutex.withLock {
            when (call.toolId) {
                ClusterToolIds.CREATE_TASK -> createTask(s, args.optionalString("goal"), args)
                ClusterToolIds.UPDATE_TOPOLOGY -> updateTopology(s, args)
                ClusterToolIds.DECOMPOSE -> decompose(s, args)
                ClusterToolIds.ASSIGN_SLOT -> assignSlot(s, args)
                ClusterToolIds.MATERIALIZE_CONTEXT -> materializeContext(s, args)
                ClusterToolIds.DISPATCH -> dispatch(s, args)
                ClusterToolIds.SYNTHESIZE -> synthesize(s, args)
                ClusterToolIds.PAUSE -> pause(s, args)
                ClusterToolIds.RESUME -> resume(s, args)
                ClusterToolIds.TAKEOVER -> takeover(s, args, slotId)
                ClusterToolIds.TERMINATE -> terminate(s)
                ClusterToolIds.REPLAN -> replan(s, args)
                ClusterToolIds.SET_PHASE -> setPhase(s, args, roleId)
                ClusterToolIds.ESTIMATE_TOKEN_BUDGET -> estimateBudget(args)
                ClusterToolIds.SELECT_TOPOLOGY -> selectTopology(args)
                ClusterToolIds.SELECT_STRATEGY -> selectStrategy(s, args)
                ClusterToolIds.ESCALATE -> escalate(s, args, runtime)
                ClusterToolIds.SET_STOP_CONDITION -> setStopCondition(s, args)
                ClusterToolIds.LOAD_COGNITION_POLICY -> loadPolicy(args)
                else -> ToolResult.fail(ToolErrorCode.NOT_FOUND, "unhandled:${call.toolId}")
            }
        }
    }

    private fun createTask(s: ClusterTaskSession, goal: String?, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        if (goal.isNullOrBlank()) return ToolResult.missing("goal")
        val acceptance = (args.optionalString("acceptance") ?: "")
            .split('\n', ';')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .map { AcceptanceCriterion(text = it, evidenceKind = ClusterEvidenceKind.TEST) }
        val topology = args.optionalString("topology")?.let { raw -> runCatching { ClusterTopology.valueOf(raw) }.getOrNull() }
            ?: s.task.topology
        s.goalContract = GoalContract(objective = goal, acceptance = acceptance)
        s.updateTask {
            it.copy(goal = s.goalContract ?: it.goal, topology = topology, updatedAt = s.clock())
        }
        return ToolResult.ok(s.taskId)
    }

    private fun updateTopology(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val topology = runCatching { ClusterTopology.valueOf(args.requireString("topology")) }.getOrNull()
            ?: return ToolResult.invalid("topology", "未知拓扑")
        val reason = args.requireString("reason")
        s.updateTask { it.copy(topology = topology, updatedAt = s.clock()) }
        s.conflicts.removeAll { it.reason.startsWith("topology:") }
        return ToolResult.ok("topology=$topology reason=$reason")
    }

    /** subTaskSpecs：每条 `objective :: assignee(角色) :: files(glob，分号分隔)` */
    private fun decompose(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val specs = args.optionalStringList("subTaskSpecs")
            ?: return ToolResult.missing("subTaskSpecs")
        if (specs.isEmpty()) return ToolResult.invalid("subTaskSpecs", "至少一条子任务")
        val created = ArrayList<ClusterSubTask>()
        for ((index, spec) in specs.withIndex()) {
            val parts = spec.split("::").map { it.trim() }
            if (parts.size < 2 || parts[0].isBlank()) {
                return ToolResult.invalid("subTaskSpecs", "第 ${index + 1} 条缺 objective 或 assignee：$spec")
            }
            val objective = parts[0]
            val assignee = parts[1].ifBlank { "android-expert" }
            val files = parts.getOrNull(2)?.split(';', ',')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
            val id = "st:${s.taskId}:${s.subTasks.size + 1}"
            val sub = ClusterSubTask(
                id = id,
                taskId = s.taskId,
                assignee = assignee,
                objective = objective,
                contract = ContractBlock(subTaskId = id, fileOwnership = files),
                idempotencyKey = "${s.taskId}:$id",
            )
            s.subTasks[id] = sub
            created += sub
        }
        return ToolResult.ok(created.joinToString("\n") { "${it.id} ${it.assignee} ${it.objective}" })
    }

    private fun assignSlot(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val subTaskId = args.requireString("subTaskId")
        val slotId = args.requireString("slotId")
        val policyId = args.requireString("policyId")
        if (s.subTasks[subTaskId] == null) return ToolResult.invalid("subTaskId", "未知子任务 $subTaskId")
        val decisionId = "decision:${s.taskId}:${s.decisions.size + 1}"
        s.decisions[decisionId] = ClusterTaskSession.AssignmentDecision(decisionId, subTaskId, slotId, policyId)
        s.markSubTask(subTaskId) { it.copy(assignee = slotId) }
        return ToolResult.ok(decisionId)
    }

    private suspend fun materializeContext(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val raw = args.rawElement("forkPlan") as? JsonObject
            ?: return ToolResult.missing("forkPlan")
        val checkpointId = raw["checkpointId"]?.jsonPrimitive?.contentOrNull ?: "cp:${s.taskId}:latest"
        val refs = raw["refs"]?.let { element ->
            (element as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
        } ?: emptyList()
        val fork = ContextFork(
            fromCheckpointId = checkpointId,
            readFiles = refs,
            confirmedFacts = s.blackboardLines().take(10),
            artifactRefs = s.artifacts.values.lastOrNull()?.map { it.id } ?: emptyList(),
            hashOfIncludedContext = (checkpointId + refs.joinToString()).hashCode().toString(),
        )
        s.forks[raw["subTaskId"]?.jsonPrimitive?.contentOrNull ?: ClusterRuntime.LEAD_SLOT] = fork
        return ToolResult.ok("fork=${fork.fromCheckpointId} refs=${refs.size} hash=${fork.hashOfIncludedContext}")
    }

    private fun dispatchDecision(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val decisionId = args.requireString("decisionId")
        val decision = s.decisions[decisionId]
            ?: return ToolResult.invalid("decisionId", "未知派单决定 $decisionId")
        s.dispatchSeq += 1
        s.runId = "run:${s.taskId}:${s.dispatchSeq}"
        s.markSubTask(decision.subTaskId) { it.copy(state = SubTaskRunState.RUNNING) }
        return ToolResult.ok(s.runId)
    }

    private fun dispatch(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments) = dispatchDecision(s, args)

    private suspend fun synthesize(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val format = args.stringWithDefault("format", "markdown")
        // 「已验证」= 证据包里有执行回执级证据（认知引擎的证据门已另行把关）
        val verified = s.subTasks.values.filter { sub ->
            s.bundles[sub.id]?.items?.any { !it.selfReported } == true
        }
        if (verified.isEmpty()) return ToolResult.fail(ToolErrorCode.INVALID_ARGUMENT, "没有已验证的子任务，不能综合。")
        val facts = s.blackboardLines()
        val lines = ArrayList<String>()
        lines += "已验证交付（${verified.size}）："
        for (sub in verified) {
            val artifacts = s.artifacts[sub.id]?.lastOrNull()
            lines += "- ${sub.objective}${artifacts?.let { " → ${it.uri}@${it.version}" } ?: ""}"
        }
        if (facts.isNotEmpty()) {
            lines += ""
            lines += "黑板事实："
            lines += facts.take(12)
        }
        s.finalAnswer = lines.joinToString("\n")
        return ToolResult.ok(if (format == "json") "{\"answer\": ${s.finalAnswer.length}}" else s.finalAnswer)
    }

    private suspend fun pause(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val reason = args.requireString("reason")
        val checkpoint = writeCheckpoint(s, "pause:$reason")
        s.transitionTo(ClusterRunState.PAUSED)
        return ToolResult.ok(checkpoint.id)
    }

    private suspend fun writeCheckpoint(s: ClusterTaskSession, reason: String): com.apex.agent.cluster.model.ClusterCheckpoint {
        s.checkpointSeq += 1
        val checkpoint = com.apex.agent.cluster.model.ClusterCheckpoint(
            id = "cp:${s.taskId}:${s.checkpointSeq}",
            taskId = s.taskId,
            phase = s.phase,
            graphSnapshot = s.subTasks.values.joinToString(",") { "${it.id}:${it.state.name}" },
            blackboardVersion = s.blackboard.version(),
            artifactRefs = s.artifacts.values.mapNotNull { it.lastOrNull()?.id },
            runtimeHandles = s.pinnedTabs.map { (slot, pin) -> slot to pin.order.toString() }.toMap(),
            createdAt = s.clock(),
        )
        s.checkpoints[checkpoint.id] = checkpoint
        return checkpoint
    }

    private fun resume(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val checkpointId = args.requireString("checkpointId")
        if (s.checkpoints[checkpointId] == null) return ToolResult.invalid("checkpointId", "未知检查点 $checkpointId")
        s.transitionTo(ClusterRunState.RUNNING)
        s.dispatchSeq += 1
        s.runId = "run:${s.taskId}:${s.dispatchSeq}"
        return ToolResult.ok(s.runId)
    }

    private suspend fun takeover(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val fromSlot = args.requireString("fromSlot")
        val toSlot = args.requireString("toSlot")
        val leaseId = args.requireString("leaseId")
        if (!s.leases.validate(leaseId, fromSlot)) {
            return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "租约 $leaseId 不属于 $fromSlot，不得转移。")
        }
        var moved = 0
        for ((_, sub) in s.subTasks) {
            if (sub.assignee == fromSlot) {
                s.markSubTask(sub.id) { it.copy(assignee = toSlot) }
                moved += 1
            }
        }
        return ToolResult.ok("takeover $fromSlot→$toSlot：子任务 $moved 个，租约随人走。")
    }

    private suspend fun terminate(s: ClusterTaskSession): ToolResult {
        s.abortRequested = true
        val path = ClusterRunMachine.cancelPath(s.state)
        path.lastOrNull()?.let { s.transitionTo(it) }
        s.scope.cancel("user_terminated")
        return ToolResult.ok("terminated:${s.taskId}")
    }

    private fun replan(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val failureClass = args.requireString("failureClass")
        val reset = s.subTasks.values.filter { it.state == SubTaskRunState.FAILED || it.state == SubTaskRunState.CANCELLED }
        if (reset.isEmpty()) return ToolResult.ok("没有需要重规划的子任务。")
        for (sub in reset) {
            s.markSubTask(sub.id) { it.copy(state = SubTaskRunState.CREATED, attempts = it.attempts + 1) }
        }
        s.failureHistory += 1
        return ToolResult.ok("replan($failureClass)：重排 ${reset.size} 个子任务。")
    }

    private fun setPhase(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments, roleId: String): ToolResult {
        val raw = args.requireString("phase")
        val phase = runCatching { CognitionPhase.valueOf(raw) }.getOrNull()
            ?: return ToolResult.invalid("phase", "未知相位 $raw")
        val force = args.booleanWithDefault("force", false)
        if (roleId != ClusterRuntime.ROLE_LEAD && !force) {
            return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "只有 lead 能切相位。")
        }
        val target = ClusterRunMachine.stateForPhase(phase)
        val transition = ClusterRunMachine.transition(s.state, target)
        if (!transition.accepted && !force) {
            return ToolResult.fail(ToolErrorCode.INVALID_ARGUMENT, "非法迁移 ${s.state}→$target：${transition.reason}")
        }
        s.transitionTo(target)
        s.enterPhase(phase)
        return ToolResult.ok("phase=$phase state=$target")
    }

    private fun estimateBudget(args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val draft = args.rawElement("draft")?.toString() ?: return ToolResult.missing("draft")
        val context = args.optionalString("context") ?: ""
        val tokens = (draft.length + context.length) / 4
        return ToolResult.ok("estimated=$tokens")
    }

    private fun selectTopology(args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val input = args.requireString("input").lowercase()
        val topology = when {
            "parallel" in input || "并行" in input -> ClusterTopology.PARALLEL_FAN_OUT
            "debate" in input || "评审" in input || "对抗" in input -> ClusterTopology.DEBATE
            "pipeline" in input || "流水" in input -> ClusterTopology.PIPELINE
            "hierarch" in input || "层级" in input -> ClusterTopology.HIERARCHICAL
            else -> ClusterTopology.STAR
        }
        return ToolResult.ok(topology.name)
    }

    private fun selectStrategy(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val raw = args.rawElement("input") as? JsonObject ?: return ToolResult.missing("input")
        val input = StrategyInput(
            topology = raw["topology"]?.jsonPrimitive?.contentOrNull?.let { runCatching { ClusterTopology.valueOf(it) }.getOrNull() }
                ?: s.task.topology,
            dependencyDensity = raw["dependencyDensity"]?.jsonPrimitive?.contentOrNull?.toFloatOrNull() ?: 0f,
            predictedOutputTokens = s.predictedOutputTokens,
            evidenceConflicts = s.conflicts.size,
            failureHistory = s.failureHistory,
            remainingBudget = s.task.budget.headroom,
            slots = maxOf(1, s.task.slots.size),
        )
        val decision = ClusterStrategySelector.select(input)
        return ToolResult.ok("${decision.strategy}（${decision.reason}）")
    }

    private suspend fun escalate(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments, runtime: ClusterRuntime): ToolResult {
        val reason = args.requireString("reason")
        val target = args.stringWithDefault("target", "lead")
        val outcome = runtime.options.escalation(
            CognitionEscalationRequest(reason = reason, question = reason, options = listOf("继续", "中止")),
        )
        return if (outcome.status == CognitionEscalationStatus.ANSWERED || outcome.status == CognitionEscalationStatus.APPROVED) {
            ToolResult.ok("target=$target answer=${outcome.answer}")
        } else {
            ToolResult.fail(ToolErrorCode.TIMEOUT, "上报 $target 未获答复（${outcome.status}）。")
        }
    }

    private fun setStopCondition(s: ClusterTaskSession, args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val conditions = args.requireArray("conditions").mapNotNull { it.jsonPrimitive.contentOrNull }
        if (conditions.isEmpty()) return ToolResult.invalid("conditions", "至少一条停止条件")
        s.stopConditions.clear()
        s.stopConditions.addAll(conditions)
        return ToolResult.ok(s.stopConditions.joinToString(","))
    }

    private fun loadPolicy(args: com.apex.agent.core.tools.ToolArguments): ToolResult {
        val policyId = args.requireString("policyId")
        return try {
            val policy = CognitionPolicies.mustFind(policyId)
            ToolResult.ok("policy=${policy.id}")
        } catch (e: IllegalArgumentException) {
            ToolResult.invalid("policyId", "未知策略 $policyId")
        }
    }
}
