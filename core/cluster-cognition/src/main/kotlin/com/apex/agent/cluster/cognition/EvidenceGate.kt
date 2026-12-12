package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ClusterEvidenceKind
import com.apex.agent.cluster.model.ClusterEvidenceKind.BUILD
import com.apex.agent.cluster.model.ClusterEvidenceKind.DIFF
import com.apex.agent.cluster.model.ClusterEvidenceKind.LINT
import com.apex.agent.cluster.model.ClusterEvidenceKind.SCREENSHOT
import com.apex.agent.cluster.model.ClusterEvidenceKind.TEST
import com.apex.agent.cluster.model.EvidenceFailure
import com.apex.agent.cluster.model.ExclusionProof
import com.apex.agent.cluster.model.GateResult

/** 执行回执类证据：带退出码，可机器复核 */
private val RECEIPT_KINDS: Set<ClusterEvidenceKind> = setOf(BUILD, TEST, LINT)

/** 一条证据：执行回执（命令 + 退出码）、校验器产物或模型自述 */
data class EvidenceItem(
    val kind: ClusterEvidenceKind,
    val producer: String,
    val summary: String = "",
    val source: String? = null,
    val exitCode: Int? = null,
    val artifactRef: String? = null,
    val at: Long = 0,
    val selfReported: Boolean = false,
) {
    /** 证明力：执行回执（BUILD / TEST / LINT）3 分 > 校验器（DIFF / SCREENSHOT）2 分 > 自述 1 分 */
    val strength: Int
        get() = when {
            selfReported -> 1
            kind in RECEIPT_KINDS -> 3
            kind == DIFF || kind == SCREENSHOT -> 2
            else -> 1
        }

    /** 红灯回执：执行回执的退出码非 0 */
    val isReceiptRed: Boolean
        get() = kind in RECEIPT_KINDS && exitCode != null && exitCode != 0
}

/** 一个产物的证据包：生产者、若干条证据、复核 profile、复核时的上下文哈希 */
data class EvidenceBundle(
    val artifactId: String,
    val producer: String,
    val items: List<EvidenceItem> = emptyList(),
    val reviewerProfileId: String? = null,
    val includedContextHash: String = "",
)

/** 证据门判定 */
data class GateOutcome(
    val result: GateResult,
    val reasons: List<String>,
    val missingKinds: List<ClusterEvidenceKind> = emptyList(),
) {
    val passed: Boolean
        get() = result == GateResult.PASS
}

/**
 * 证据门（方案 §8.3）：requiredEvidenceKinds 缺一类即不放行（默认 BLOCKED_AUDIT，
 * 禁止静默完成）；复核 profile 不得复用生产者；必须附排除证明。
 * 证明力排序：执行回执 > 校验器 > 自述；自述不计入「必需证据」。
 */
data class EvidenceGate(
    val requiredEvidenceKinds: Set<ClusterEvidenceKind> = setOf(TEST),
    val minReviewerProfiles: Int = 1,
    val reviewerMustDifferFromProducer: Boolean = true,
    val requireExclusionProof: Boolean = true,
    val onMissing: EvidenceFailure = EvidenceFailure.BLOCKED_AUDIT,
) {
    fun evaluate(bundle: EvidenceBundle, exclusionProof: ExclusionProof? = null): GateOutcome {
        val missing = requiredEvidenceKinds.filter { kind ->
            bundle.items.none { it.kind == kind && !it.selfReported }
        }
        if (missing.isNotEmpty()) {
            val reason = "缺少必需证据: ${missing.joinToString()}"
            return if (onMissing == EvidenceFailure.FAIL) {
                GateOutcome(GateResult.FAIL, listOf(reason), missing)
            } else {
                GateOutcome(GateResult.BLOCKED_AUDIT, listOf("$reason · 审计阻断"), missing)
            }
        }

        val red = bundle.items.filter { it.isReceiptRed }
        if (red.isNotEmpty()) {
            return GateOutcome(
                GateResult.FAIL,
                listOf("门禁未通过: " + red.joinToString { it.summary.ifBlank { "${it.kind} exit ${it.exitCode}" } }),
            )
        }

        val reasons = mutableListOf<String>()
        if (minReviewerProfiles > 0 && bundle.reviewerProfileId.isNullOrBlank()) {
            reasons += "缺少复核 profile"
        }
        if (reviewerMustDifferFromProducer && bundle.reviewerProfileId != null && bundle.reviewerProfileId == bundle.producer) {
            reasons += "复核 profile 不得复用生产者"
        }
        if (reasons.isNotEmpty()) return GateOutcome(GateResult.FAIL, reasons)

        if (requireExclusionProof) {
            val proofMissing = exclusionProof == null || !exclusionProof.allTrue
            val hashMismatch = exclusionProof != null &&
                bundle.includedContextHash.isNotEmpty() &&
                exclusionProof.hashOfIncludedContext.isNotEmpty() &&
                exclusionProof.hashOfIncludedContext != bundle.includedContextHash
            val reason = when {
                proofMissing -> "缺少排除证明（完整父历史 / peer 原始思考 / 密钥 / 未授权记忆）"
                hashMismatch -> "上下文哈希与排除证明不一致"
                else -> ""
            }
            if (reason.isNotEmpty()) return GateOutcome(GateResult.BLOCKED_AUDIT, listOf(reason))
        }
        return GateOutcome(GateResult.PASS, listOf("证据齐备: ${bundle.items.size} 项"))
    }
}
