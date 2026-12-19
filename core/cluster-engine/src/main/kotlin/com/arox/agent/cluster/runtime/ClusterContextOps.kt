package com.arox.agent.cluster.runtime

import com.arox.agent.cluster.cognition.EvidenceBundle
import com.arox.agent.cluster.cognition.EvidenceItem
import com.arox.agent.cluster.model.ClusterArtifact
import com.arox.agent.cluster.model.ClusterEvidenceKind
import com.arox.agent.cluster.model.ClusterToolIds
import com.arox.agent.cluster.model.ContractBlock
import com.arox.agent.cluster.tools.ClusterToolCall
import com.arox.agent.core.tools.ToolErrorCode
import com.arox.agent.core.tools.ToolResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** CONTEXT 与 COMMS 两族的落点：黑板、产物与证据包、槽间信封 */
internal object ClusterContextOps {

    suspend fun handle(
        s: ClusterTaskSession,
        call: ClusterToolCall,
        slotId: String,
        runtime: ClusterRuntime,
    ): ToolResult {
        val args = call.args()
        return when (call.toolId) {
            ClusterToolIds.FORK_CONTEXT -> forkContext(s, args)
            ClusterToolIds.PUBLISH_CONTRACT -> publishContract(s, args)
            ClusterToolIds.READ_BLACKBOARD -> readBlackboard(s, args)
            ClusterToolIds.PUBLISH_FACT -> publishFact(s, args, slotId)
            ClusterToolIds.COMPARE_AND_SWAP_FACT -> casFact(s, args, slotId)
            ClusterToolIds.SUBMIT_ARTIFACT -> submitArtifact(s, args, slotId)
            ClusterToolIds.GET_ARTIFACT -> getArtifact(s, args)
            ClusterToolIds.LIST_ARTIFACTS -> listArtifacts(s, args)
            ClusterToolIds.ATTACH_EVIDENCE -> attachEvidence(s, args, slotId)
            ClusterToolIds.EXPORT_EVIDENCE_PACK -> exportPack(s, args)
            ClusterToolIds.SEND_MESSAGE -> sendMessage(s, args, slotId)
            ClusterToolIds.BROADCAST -> broadcast(s, args, slotId)
            ClusterToolIds.ASK_PEER -> askPeer(s, args, slotId)
            ClusterToolIds.ASK_USER -> askUser(s, args, runtime)
            ClusterToolIds.NEGOTIATE -> negotiate(s, args, slotId)
            ClusterToolIds.VOTE -> vote(s, args, slotId)
            ClusterToolIds.ARBITRATE -> arbitrate(s, args)
            ClusterToolIds.HANDOFF -> handoff(s, args)
            else -> ToolResult.fail(ToolErrorCode.NOT_FOUND, "unhandled:${call.toolId}")
        }
    }

    private fun forkContext(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val checkpointId = args.requireString("checkpointId")
        val refs = args.optionalStringList("refs") ?: emptyList()
        val fork = forkOf(checkpointId, refs)
        s.forks[ClusterRuntime.LEAD_SLOT] = fork
        return ToolResult.ok("fork=$checkpointId refs=${refs.size} hash=${fork.hashOfIncludedContext}")
    }

    private fun forkOf(checkpointId: String, refs: List<String>) =
        com.arox.agent.cluster.model.ContextFork(
            fromCheckpointId = checkpointId,
            readFiles = refs,
            hashOfIncludedContext = (checkpointId + refs.joinToString()).hashCode().toString(),
        )

    private fun publishContract(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val raw = args.rawElement("contractBlock") as? JsonObject
            ?: return ToolResult.missing("contractBlock")
        val subTaskId = raw["subTaskId"]?.jsonPrimitive?.contentOrNull
            ?: return ToolResult.invalid("contractBlock", "contractBlock 缺 subTaskId")
        val sub = s.subTasks[subTaskId] ?: return ToolResult.invalid("subTaskId", "未知子任务 $subTaskId")
        val files = raw.stringList("fileOwnership")
        val contract = ContractBlock(
            subTaskId = subTaskId,
            interfaces = raw.stringList("interfaces"),
            naming = raw.stringList("naming"),
            fileOwnership = files,
            outputSchema = raw["outputSchema"]?.jsonPrimitive?.contentOrNull ?: "",
        )
        s.contractVersion += 1
        s.markSubTask(subTaskId) { it.copy(contract = contract) }
        return ToolResult.ok("contract@$subTaskId v${s.contractVersion} files=${files.size}")
    }

    private fun JsonObject.stringList(field: String): List<String> {
        val array = this[field] as? JsonArray ?: return emptyList()
        return array.mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
    }

    private suspend fun readBlackboard(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val key = args.optionalString("key")
        val scope = args.optionalString("scope")
        val lines = s.blackboardLines(scope = scope, key = key)
        if (lines.isEmpty()) return ToolResult.ok("(empty)")
        return ToolResult.ok(lines.joinToString("\n"))
    }

    private suspend fun publishFact(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val key = args.requireString("key")
        val value = args.requireString("value")
        val expected = args.optionalInt("expectedVersion")
        val receipt = if (expected == null) {
            s.blackboard.publish(receiptId = "fact:${s.taskId}:$key:${s.factSeq.incrementAndGet()}", key, value, slotId)
        } else {
            val outcome = s.blackboard.compareAndSwap(
                receiptId = "cas:${s.taskId}:$key:${s.factSeq.incrementAndGet()}",
                key, expected.toLong(), value, slotId,
            )
            if (!outcome.applied) {
                return ToolResult.fail(ToolErrorCode.INVALID_ARGUMENT, "版本冲突：${outcome.reason}")
            }
            return ToolResult.ok("version=${outcome.entry?.version}")
        }
        if (!receipt.accepted) return ToolResult.fail(ToolErrorCode.INVALID_ARGUMENT, receipt.reason)
        return ToolResult.ok("version=${receipt.version}")
    }

    private suspend fun casFact(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val key = args.requireString("key")
        val expected = args.requireString("expected")
        val value = args.requireString("value")
        val current = s.blackboard.read(key)
        if (current == null || current.value != expected) {
            return ToolResult.fail(
                ToolErrorCode.INVALID_ARGUMENT,
                "CAS 未命中：当前值=${current?.value ?: "(absent)"}@${current?.version ?: 0}",
            )
        }
        val receipt = s.blackboard.publish(
            receiptId = "cas:${s.taskId}:$key:${s.factSeq.incrementAndGet()}", key, value, slotId,
        )
        if (!receipt.accepted) return ToolResult.fail(ToolErrorCode.INVALID_ARGUMENT, receipt.reason)
        return ToolResult.ok("version=${receipt.version}")
    }

    private fun submitArtifact(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val subTaskId = args.requireString("subTaskId")
        val uri = args.requireString("uri")
        val sha256 = args.requireString("sha256")
        val globs = args.optionalStringList("globs") ?: emptyList()
        if (s.subTasks[subTaskId] == null) return ToolResult.invalid("subTaskId", "未知子任务 $subTaskId")
        s.artifactSeq += 1
        val previous = s.artifacts[subTaskId]?.lastOrNull()
        val artifact = ClusterArtifact(
            id = "art:$subTaskId:${previous?.version?.plus(1) ?: 1}",
            taskId = s.taskId,
            subTaskId = subTaskId,
            producer = slotId,
            version = (previous?.version ?: 0) + 1,
            uri = uri,
            sha256 = sha256,
            mime = mimeOf(uri),
            createdAt = s.clock(),
            pathGlobs = globs,
        )
        s.artifacts.getOrPut(subTaskId) { ArrayList() }.add(artifact)
        s.markSubTask(subTaskId) { it.copy(artifacts = it.artifacts + artifact.id) }
        s.bundles.getOrPut(subTaskId) { EvidenceBundle(artifactId = subTaskId, producer = slotId) }
        return ToolResult.ok("${artifact.id}@${artifact.version}")
    }

    private fun mimeOf(uri: String): String = when {
        uri.endsWith(".md") -> "text/markdown"
        uri.endsWith(".json") -> "application/json"
        uri.endsWith(".png") || uri.endsWith(".jpg") -> "image/*"
        else -> "text/plain"
    }

    private fun getArtifact(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val artifactId = args.requireString("artifactId")
        val version = args.optionalInt("version")
        val chain = s.artifacts.values.flatten().filter { it.id == artifactId || it.subTaskId == artifactId }
        val found = chain.filter { version == null || it.version == version }.maxByOrNull { it.version }
            ?: return ToolResult.invalid("artifactId", "未知产物 $artifactId")
        return ToolResult.ok("${found.id} v${found.version} ${found.uri} sha=${found.sha256.take(8)}")
    }

    private fun listArtifacts(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val taskId = args.requireString("taskId")
        if (taskId != s.taskId) return ToolResult.invalid("taskId", "未知任务 $taskId")
        val lines = s.artifacts.map { (subId, chain) ->
            val latest = chain.lastOrNull()
            "$subId → ${latest?.uri ?: "(none)"}@${latest?.version ?: 0} evidence=${s.bundles[subId]?.items?.size ?: 0}"
        }
        return ToolResult.ok(if (lines.isEmpty()) "(empty)" else lines.joinToString("\n"))
    }

    private fun attachEvidence(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val artifactId = args.requireString("artifactId")
        val kindRaw = args.requireString("kind")
        val kind = runCatching { ClusterEvidenceKind.valueOf(kindRaw) }.getOrNull()
            ?: return ToolResult.invalid("kind", "未知证据类型 $kindRaw")
        val detail = args.optionalString("detail") ?: ""
        val bundle = s.bundles[artifactId]
            ?: return ToolResult.invalid("artifactId", "该子任务还没有产物与证据包 $artifactId")
        val exit = Regex("exit=(-?\\d+)").find(detail)?.groupValues?.get(1)?.toIntOrNull()
        s.bundles[artifactId] = bundle.copy(
            items = bundle.items + EvidenceItem(
                kind = kind, producer = slotId, summary = detail.take(160), exitCode = exit, selfReported = exit == null,
            ),
        )
        return ToolResult.ok("evidence+1（${s.bundles[artifactId]?.items?.size}）")
    }

    private suspend fun exportPack(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val taskId = args.requireString("taskId")
        val redact = args.booleanWithDefault("redact", true)
        if (taskId != s.taskId) return ToolResult.invalid("taskId", "未知任务 $taskId")
        val lines = ArrayList<String>()
        for ((subId, bundle) in s.bundles) {
            val items = bundle.items.joinToString(";") {
                val exit = if (redact) "" else ",exit=${it.exitCode}"
                "${it.kind}:${if (redact) it.summary.take(40) else it.summary}$exit"
            }
            lines += "$subId producer=${bundle.producer} reviewer=${bundle.reviewerProfileId ?: "-"} [$items]"
        }
        if (lines.isEmpty()) return ToolResult.ok("(no evidence)")
        return ToolResult.ok(lines.joinToString("\n"))
    }

    private suspend fun sendMessage(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val to = args.requireString("to")
        val kind = runCatching { com.arox.agent.cluster.model.ClusterEnvelopeKind.valueOf(args.requireString("kind")) }.getOrNull()
            ?: return ToolResult.invalid("kind", "未知信封种类")
        val body = args.requireString("body")
        val refs = args.optionalStringList("refs") ?: emptyList()
        s.envelopeSeq += 1
        s.envelopes += com.arox.agent.cluster.model.ClusterEnvelope(
            id = "env:${s.taskId}:${s.envelopeSeq}",
            kind = kind,
            body = body,
            correlationId = s.traceId,
            createdAt = s.clock(),
            from = slotId,
            to = to,
            refs = refs,
        )
        return ToolResult.ok("delivered:${to}")
    }

    private suspend fun broadcast(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val kind = runCatching { com.arox.agent.cluster.model.ClusterEnvelopeKind.valueOf(args.requireString("kind")) }.getOrNull()
            ?: return ToolResult.invalid("kind", "未知信封种类")
        val body = args.requireString("body")
        s.envelopeSeq += 1
        s.envelopes += com.arox.agent.cluster.model.ClusterEnvelope(
            id = "env:${s.taskId}:${s.envelopeSeq}",
            kind = kind,
            body = body,
            correlationId = s.traceId,
            createdAt = s.clock(),
            from = slotId,
        )
        return ToolResult.ok("broadcast:${kind}")
    }

    private fun askPeer(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val to = args.requireString("to")
        val question = args.requireString("question")
        s.envelopeSeq += 1
        s.envelopes += com.arox.agent.cluster.model.ClusterEnvelope(
            id = "env:${s.taskId}:${s.envelopeSeq}",
            kind = com.arox.agent.cluster.model.ClusterEnvelopeKind.QUESTION,
            body = question,
            correlationId = s.traceId,
            createdAt = s.clock(),
            from = slotId,
            to = to,
        )
        val answer = s.envelopes.lastOrNull {
            it.from == to && it.kind == com.arox.agent.cluster.model.ClusterEnvelopeKind.ANSWER
        }
        return if (answer != null) {
            ToolResult.ok(answer.body)
        } else {
            ToolResult.fail(ToolErrorCode.TIMEOUT, "$to 尚未答复；问题已登记（对等问答在真实多进程宿主里等待）。")
        }
    }

    private suspend fun askUser(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, runtime: ClusterRuntime): ToolResult {
        val question = args.requireString("question")
        val options = args.optionalStringList("options") ?: emptyList()
        val scope = args.requireString("scope")
        val outcome = runtime.options.escalation(
            com.arox.agent.cluster.cognition.CognitionEscalationRequest(
                reason = "scope=$scope", question = question, options = options,
            ),
        )
        return if (outcome.status == com.arox.agent.cluster.cognition.CognitionEscalationStatus.ANSWERED ||
            outcome.status == com.arox.agent.cluster.cognition.CognitionEscalationStatus.APPROVED
        ) {
            ToolResult.ok(outcome.answer)
        } else {
            ToolResult.fail(ToolErrorCode.TIMEOUT, "等待用户答复超时（${outcome.status}）。")
        }
    }

    private suspend fun negotiate(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val parties = args.requireArray("parties").mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
        val proposal = args.requireString("proposal")
        if (parties.size < 2) return ToolResult.invalid("parties", "协商至少两方")
        s.envelopeSeq += 1
        s.envelopes += com.arox.agent.cluster.model.ClusterEnvelope(
            id = "env:${s.taskId}:${s.envelopeSeq}",
            kind = com.arox.agent.cluster.model.ClusterEnvelopeKind.QUESTION,
            body = "[negotiate] $proposal",
            correlationId = s.traceId,
            createdAt = s.clock(),
            from = slotId,
        )
        return ToolResult.ok("negotiation opened among ${parties.size} parties; proposal recorded.")
    }

    private suspend fun vote(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val motion = args.requireString("motion")
        val voters = args.requireArray("voters").mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
        if (voters.isEmpty()) return ToolResult.invalid("voters", "没有投票人")
        s.envelopeSeq += 1
        s.envelopes += com.arox.agent.cluster.model.ClusterEnvelope(
            id = "env:${s.taskId}:${s.envelopeSeq}",
            kind = com.arox.agent.cluster.model.ClusterEnvelopeKind.QUESTION,
            body = "[vote] $motion",
            correlationId = s.traceId,
            createdAt = s.clock(),
            from = slotId,
            to = voters.joinToString(","),
        )
        return ToolResult.ok("motion recorded; ${voters.size} voters invited.")
    }

    private fun arbitrate(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val conflictId = args.requireString("conflictId")
        val rule = args.requireString("rule")
        val conflict = s.conflicts.firstOrNull { it.conflictId == conflictId }
            ?: return ToolResult.invalid("conflictId", "未知冲突 $conflictId")
        val verdict = "按 $rule 裁定 ${conflict.subject}；涉及 ${conflict.slotIds.joinToString("、")}"
        return ToolResult.ok(verdict)
    }

    private fun handoff(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val fromSlot = args.requireString("fromSlot")
        val toSlot = args.requireString("toSlot")
        val checkpointId = args.requireString("checkpointId")
        if (s.checkpoints[checkpointId] == null) return ToolResult.invalid("checkpointId", "未知检查点 $checkpointId")
        var moved = 0
        for ((_, sub) in s.subTasks) {
            if (sub.assignee == fromSlot) {
                s.markSubTask(sub.id) { it.copy(assignee = toSlot) }
                moved += 1
            }
        }
        return ToolResult.ok("handoff $fromSlot→$toSlot via $checkpointId：子任务 $moved 个。")
    }
}
