package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ClusterStrategy
import com.apex.agent.cluster.model.DeviceTier
import com.apex.agent.cluster.model.ThermalStatus
import com.apex.agent.cluster.stream.ArgsDigest

/** disjoint audit 结果：重叠对、重叠率、是否允许并行 */
data class DisjointAuditResult(
    val overlappingPairs: List<Pair<String, String>>,
    val overlapFraction: Float,
    val allowParallel: Boolean,
)

/** disjoint audit：fileOwnership 是唯一真源，任何一对重叠即拒绝并行（改串行） */
object DisjointAudit {
    const val MAX_OVERLAP: Float = 0.20f

    fun audit(graph: SubTaskGraph): DisjointAuditResult {
        val pairs = graph.overlappingPairs()
        val fraction = graph.fileOwnershipOverlap()
        return DisjointAuditResult(
            overlappingPairs = pairs,
            overlapFraction = fraction,
            allowParallel = pairs.isEmpty() && fraction <= MAX_OVERLAP,
        )
    }
}

/** 热状态策略：LIGHT 降一档并发、MODERATE 停止新派发、SEVERE 进 DRAINING */
object ThermalPolicy {
    fun concurrencyCap(baseCap: Int, status: ThermalStatus): Int = when (status) {
        ThermalStatus.LIGHT -> (baseCap - 1).coerceAtLeast(1)
        else -> baseCap.coerceAtLeast(1)
    }

    fun allowsDispatch(status: ThermalStatus): Boolean =
        status == ThermalStatus.NORMAL || status == ThermalStatus.LIGHT

    fun shouldDrain(status: ThermalStatus): Boolean = status == ThermalStatus.SEVERE

    /** 热状态对策略选择器的影响：SEVERE 等价于剩余预算告急，走中止 / 串行收尾 */
    fun strategyFor(status: ThermalStatus): ClusterStrategy? = when (status) {
        ThermalStatus.SEVERE -> ClusterStrategy.SERIALIZE
        else -> null
    }
}

/** 设备档位策略：低电量（< 20% 且未充电）按 T0 行为；热槽上限来自档位表 */
object DeviceClassPolicy {
    const val LOW_BATTERY_PERCENT: Int = 20

    fun effectiveDeviceClass(deviceClass: DeviceTier, batteryPercent: Int, charging: Boolean): DeviceTier =
        if (batteryPercent in 0 until LOW_BATTERY_PERCENT && !charging) DeviceTier.T0 else deviceClass

    fun hotSlotLimit(deviceClass: DeviceTier, availableSlots: Int): Int =
        minOf(deviceClass.hotSlots, availableSlots.coerceAtLeast(0))
}

/** 幂等键：{taskId}:{subTaskId}:{toolId}:{argsDigest}，全集群唯一；重复派发直接返回上次结果 */
object ClusterIdempotency {
    fun key(taskId: String, subTaskId: String, toolId: String, arguments: String?): String =
        "$taskId:$subTaskId:$toolId:${ArgsDigest.digest8(arguments ?: "")}"
}

/** 上下文 fork 与排除证明 */
data class ForkBundle(
    val fork: com.apex.agent.cluster.model.ContextFork,
    val proof: com.apex.agent.cluster.model.ExclusionProof,
    val scrubbedSecrets: Int,
)

/** 密钥特征：命中即从 fork 输入里剔除（excludesSecrets 由这里强制，不靠提示词自觉） */
object SecretScrubber {
    private val patterns = listOf(
        Regex("""gh[pousr]_[A-Za-z0-9]{16,}"""),
        Regex("""github_pat_[A-Za-z0-9_]{20,}"""),
        Regex("""sk-[A-Za-z0-9_-]{20,}"""),
        Regex("""AKIA[0-9A-Z]{16}"""),
        Regex("""xox[baprs]-[A-Za-z0-9-]{10,}"""),
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----"""),
        Regex("""(?i)(password|passwd|secret|api[_-]?key|access[_-]?key|client[_-]?secret)\s*[:=]\s*\S+"""),
    )

    fun containsSecret(text: String): Boolean = patterns.any { it.containsMatchIn(text) }

    fun countSecrets(items: List<String>): Int = items.count { containsSecret(it) }
}

/**
 * 上下文 fork 构造器（方案 §8.2）：只带确认事实、读过的文件、产物引用，不带完整父历史；
 * 命中密钥特征的输入被剔除，并给出排除证明与纳入上下文的哈希。
 */
object ContextForkBuilder {
    fun build(
        fromCheckpointId: String,
        readFiles: List<String>,
        confirmedFacts: List<String>,
        artifactRefs: List<String>,
    ): ForkBundle {
        val safeFiles = readFiles.filterNot { SecretScrubber.containsSecret(it) }
        val safeFacts = confirmedFacts.filterNot { SecretScrubber.containsSecret(it) }
        val scrubbed = (readFiles.size - safeFiles.size) + (confirmedFacts.size - safeFacts.size)
        val hash = hashOf(safeFiles, safeFacts, artifactRefs)
        return ForkBundle(
            fork = com.apex.agent.cluster.model.ContextFork(
                fromCheckpointId = fromCheckpointId,
                readFiles = safeFiles,
                confirmedFacts = safeFacts,
                artifactRefs = artifactRefs,
                hashOfIncludedContext = hash,
            ),
            proof = com.apex.agent.cluster.model.ExclusionProof(hashOfIncludedContext = hash),
            scrubbedSecrets = scrubbed,
        )
    }

    private fun hashOf(files: List<String>, facts: List<String>, artifacts: List<String>): String =
        ArgsDigest.sha256Hex((files + facts + artifacts).joinToString("\n"))
}
