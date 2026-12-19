package com.arox.agent.cluster.runtime

import com.arox.agent.cluster.cognition.EvidenceBundle
import com.arox.agent.cluster.cognition.EvidenceGate
import com.arox.agent.cluster.cognition.EvidenceItem
import com.arox.agent.cluster.model.ClusterEvidenceKind
import com.arox.agent.cluster.model.ClusterToolIds
import com.arox.agent.cluster.model.ExclusionProof
import com.arox.agent.cluster.model.SubTaskRunState
import com.arox.agent.cluster.tools.ClusterToolCall
import com.arox.agent.core.tools.ToolErrorCode
import com.arox.agent.core.tools.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** VERIFY 族落点：disjoint audit、本地闸门、证据包、评审与验证 */
internal object ClusterVerifyOps {

    suspend fun handle(
        s: ClusterTaskSession,
        call: ClusterToolCall,
        slotId: String,
        runtime: ClusterRuntime,
    ): ToolResult {
        val args = call.args()
        return when (call.toolId) {
            ClusterToolIds.DISJOINT_AUDIT -> disjointAudit(s)
            ClusterToolIds.RUN_LOCAL_GATE -> runLocalGate(s, args, slotId, runtime)
            ClusterToolIds.SUBMIT_EVIDENCE -> submitEvidence(s, args, slotId)
            ClusterToolIds.REQUEST_REVIEW -> requestReview(s, args)
            ClusterToolIds.MERGE_QUEUE -> mergeQueue(s, args)
            ClusterToolIds.REJECT_PARALLEL -> rejectParallel(s, args)
            ClusterToolIds.VERIFY_ARTIFACT -> verifyArtifact(s, args)
            else -> ToolResult.fail(ToolErrorCode.NOT_FOUND, "unhandled:${call.toolId}")
        }
    }

    private fun disjointAudit(s: ClusterTaskSession): ToolResult {
        val report = com.arox.agent.cluster.engine.ClusterDisjointAudit.audit(s.subTasks.values.toList())
        if (!report.allowParallel) {
            s.conflicts += ClusterRuntimeConflict(
                conflictId = "conflict:${s.taskId}:${s.conflicts.size + 1}",
                subject = "文件归属重叠 ${report.overlappingPairs.size} 对",
                slotIds = s.subTasks.values.map { it.assignee }.distinct(),
                reason = "overlap:${report.overlapFraction}",
            )
        }
        return ToolResult.ok(
            "pairs=${report.overlappingPairs.size} overlap=${report.overlapFraction} parallel=${report.allowParallel}",
        )
    }

    private suspend fun runLocalGate(
        s: ClusterTaskSession,
        args: com.arox.agent.core.tools.ToolArguments,
        slotId: String,
        runtime: ClusterRuntime,
    ): ToolResult {
        val commands = args.optionalStringList("commands") ?: return ToolResult.missing("commands")
        if (commands.isEmpty()) return ToolResult.invalid("commands", "至少一条命令")
        val cwd = args.requireString("cwd")
        val timeoutMs = args.optionalInt("timeoutMs")?.toLong() ?: 120_000L
        val port = runtime.options.localGate
            ?: return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "宿主未接入本地闸门（local_gate_unavailable），命令不执行。")
        val run = port.run(commands, cwd, timeoutMs)
            ?: return ToolResult.fail(ToolErrorCode.EXECUTION_FAILED, "本地闸门执行失败（gate_null）。")
        val bundleKey = s.decisions.values.lastOrNull { it.slotId == slotId }?.subTaskId
            ?: s.subTasks.values.firstOrNull { it.assignee == slotId }?.id
        if (bundleKey != null) {
            val items = commands.mapIndexed { index, command ->
                val exit = run.exitCodes.getOrNull(index)
                EvidenceItem(
                    kind = gateKind(command),
                    producer = slotId,
                    summary = run.tails.getOrNull(index)?.take(160) ?: command,
                    exitCode = exit,
                    selfReported = false,
                    at = s.clock(),
                )
            }
            val existing = s.bundles[bundleKey]
            s.bundles[bundleKey] = (existing ?: EvidenceBundle(artifactId = bundleKey, producer = slotId))
                .copy(items = ((existing?.items ?: emptyList()) + items))
        }
        return ToolResult.ok(if (run.allGreen) "all green (${commands.size})" else "red: ${run.exitCodes}")
    }

    private fun gateKind(command: String): ClusterEvidenceKind = when {
        "test" in command || "./gradlew test" in command -> ClusterEvidenceKind.TEST
        "lint" in command -> ClusterEvidenceKind.LINT
        else -> ClusterEvidenceKind.BUILD
    }

    private fun submitEvidence(
        s: ClusterTaskSession,
        args: com.arox.agent.core.tools.ToolArguments,
        slotId: String,
    ): ToolResult {
        val artifactId = args.requireString("artifactId")
        val raw = args.rawElement("bundle") as? JsonObject
            ?: return ToolResult.missing("bundle")
        val kind = raw["kind"]?.jsonPrimitive?.contentOrNull?.let { runCatching { ClusterEvidenceKind.valueOf(it) }.getOrNull() }
            ?: ClusterEvidenceKind.TEST
        val exit = raw["exitCode"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        val summary = raw["summary"]?.jsonPrimitive?.contentOrNull ?: raw["command"]?.jsonPrimitive?.contentOrNull ?: ""
        val existing = s.bundles[artifactId]
            ?: return ToolResult.invalid("artifactId", "该子任务还没有产物与证据包 $artifactId")
        s.bundles[artifactId] = existing.copy(
            items = existing.items + EvidenceItem(
                kind = kind, producer = slotId, summary = summary.take(160),
                exitCode = exit, selfReported = false, at = s.clock(),
            ),
        )
        return ToolResult.ok("evidence+1（${s.bundles[artifactId]?.items?.size}）")
    }

    private fun requestReview(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val artifactId = args.requireString("artifactId")
        val reviewer = args.stringWithDefault("reviewerPolicy", "reviewer.adversarial@v1")
        val bundle = s.bundles[artifactId]
            ?: return ToolResult.invalid("artifactId", "没有证据包 $artifactId")
        if (bundle.producer == reviewer) {
            return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "复核 profile 不得复用生产者。")
        }
        s.bundles[artifactId] = bundle.copy(reviewerProfileId = reviewer)
        return ToolResult.ok("reviewer=$reviewer")
    }

    private fun mergeQueue(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val ids = args.optionalStringList("artifactIds") ?: return ToolResult.missing("artifactIds")
        if (ids.isEmpty()) return ToolResult.invalid("artifactIds", "至少一个产物")
        val strategy = args.stringWithDefault("strategy", "sequential")
        val missing = ids.filter { id -> s.artifacts.values.none { chain -> chain.any { it.id == id } } }
        if (missing.isNotEmpty()) return ToolResult.invalid("artifactIds", "未知产物：${missing.joinToString()}")
        return ToolResult.ok("merged(${strategy}) ${ids.size} artifacts: ${ids.joinToString()}")
    }

    private fun rejectParallel(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val slotIds = args.requireArray("slotIds").mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
        val reason = args.requireString("reason")
        if (slotIds.isEmpty()) return ToolResult.invalid("slotIds", "至少一个槽位")
        var reset = 0
        for ((_, sub) in s.subTasks) {
            if (sub.assignee in slotIds && sub.state != SubTaskRunState.COMPLETED) {
                s.markSubTask(sub.id) { it.copy(state = SubTaskRunState.CREATED, attempts = it.attempts + 1) }
                reset += 1
            }
        }
        return ToolResult.ok("rejected ${slotIds.size} slots（$reason）：子任务 $reset 个退回重排。")
    }

    private fun verifyArtifact(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val artifactId = args.requireString("artifactId")
        val reviewerProfile = args.stringWithDefault("reviewerProfile", "reviewer.adversarial@v1")
        val bundle = s.bundles[artifactId]
            ?: return ToolResult.invalid("artifactId", "没有证据包 $artifactId")
        val withReviewer = if (bundle.reviewerProfileId.isNullOrBlank()) {
            bundle.copy(reviewerProfileId = reviewerProfile)
        } else {
            bundle
        }
        val proof = s.forks[artifactId]?.let { ExclusionProof(hashOfIncludedContext = it.hashOfIncludedContext) }
        val outcome = EvidenceGate().evaluate(withReviewer, proof)
        return if (outcome.passed) {
            ToolResult.ok("PASS：${outcome.reasons.joinToString("；")}")
        } else {
            ToolResult.fail(ToolErrorCode.INVALID_ARGUMENT, "${outcome.result}：${outcome.reasons.joinToString("；")}")
        }
    }
}
