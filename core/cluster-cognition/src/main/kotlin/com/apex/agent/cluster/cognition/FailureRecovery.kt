package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ClusterFailureClass
import com.apex.agent.cluster.model.ClusterFailureClass.AUDIT_WRITE_FAILED
import com.apex.agent.cluster.model.ClusterFailureClass.BUILD_FAILED
import com.apex.agent.cluster.model.ClusterFailureClass.EVIDENCE_MISSING
import com.apex.agent.cluster.model.ClusterFailureClass.MODEL_REFUSED
import com.apex.agent.cluster.model.ClusterFailureClass.NETWORK
import com.apex.agent.cluster.model.ClusterFailureClass.RATE_LIMITED
import com.apex.agent.cluster.model.ClusterFailureClass.TEST_FAILED
import com.apex.agent.cluster.model.ClusterFailureClass.TIMEOUT
import com.apex.agent.cluster.model.ClusterFailureClass.TOOL_ERROR
import com.apex.agent.cluster.model.ClusterFailureClass.USER_ABORT

/** 恢复动作（方案 §8.4） */
sealed interface RecoveryAction {
    /** 网络 / 限流 / 超时：同槽退避重试 */
    data class RetrySameSlot(val backoffMs: Long) : RecoveryAction

    /** 模型拒绝：切换备用 profile 并收缩上下文 */
    data class SwitchProfile(val shrinkContext: Boolean = true) : RecoveryAction

    /** 工具错误：按幂等键只重放这一个工具 */
    data class ReplayTool(val idempotencyKey: String) : RecoveryAction

    /** 编译 / 测试失败：退回 EXECUTE，slot 预算照扣 */
    data object BackToExecute : RecoveryAction

    /** 证据缺失：退回 VERIFY，绝不直接综合 */
    data object ReVerify : RecoveryAction

    /** 审计写入失败：BLOCKED_AUDIT，任务直接失败 */
    data object BlockedAudit : RecoveryAction

    /** 连续失败：交仲裁决定策略 */
    data class AskArbiter(val failure: ClusterFailureClass, val consecutiveFailures: Int) : RecoveryAction

    /** 无路可走：记失败 */
    data object Fail : RecoveryAction
}

/** 恢复决定：动作与人话原因 */
data class RecoveryDecision(val action: RecoveryAction, val reason: String)

/**
 * 失败恢复路由（方案 §8.4 逐行）：同一失败类别的恢复动作是确定的，可单测复现。
 * NETWORK / RATE_LIMITED 同槽退避重试（≤ 2 次）→ 备用 profile；MODEL_REFUSED → 切换备用
 * profile 并收缩上下文；TOOL_ERROR → 按幂等键只重放该工具；BUILD / TEST 失败 → 退回 EXECUTE，
 * 连续 2 次失败交仲裁；EVIDENCE_MISSING → 重新验证；AUDIT_WRITE_FAILED → BLOCKED_AUDIT。
 */
object FailureRecovery {
    const val MAX_SAME_SLOT_RETRIES: Int = 2
    const val ARBITER_AFTER_FAILURES: Int = 2
    const val BASE_BACKOFF_MS: Long = 1_000L

    /** 指数退避：1s / 2s / 4s …（封顶 16s） */
    fun backoffMs(attempts: Int): Long = BASE_BACKOFF_MS shl attempts.coerceIn(0, 4)

    fun routeFor(
        failure: ClusterFailureClass,
        attempts: Int,
        consecutiveFailures: Int,
        idempotencyKey: String? = null,
        fallbackAvailable: Boolean = true,
    ): RecoveryDecision = when (failure) {
        USER_ABORT -> RecoveryDecision(RecoveryAction.Fail, "用户中止 · 收尾")

        AUDIT_WRITE_FAILED -> RecoveryDecision(RecoveryAction.BlockedAudit, "审计写入失败 · BLOCKED_AUDIT")

        EVIDENCE_MISSING -> RecoveryDecision(RecoveryAction.ReVerify, "证据缺失 · 退回 VERIFY，不直接综合")

        TOOL_ERROR ->
            if (idempotencyKey.isNullOrBlank()) {
                RecoveryDecision(RecoveryAction.RetrySameSlot(backoffMs(attempts)), "工具错误且无幂等键 · 同槽重试")
            } else {
                RecoveryDecision(RecoveryAction.ReplayTool(idempotencyKey), "工具错误 · 按幂等键只重放该工具")
            }

        MODEL_REFUSED ->
            if (fallbackAvailable) {
                RecoveryDecision(RecoveryAction.SwitchProfile(), "模型拒绝 · 切换备用 profile 并收缩上下文")
            } else {
                RecoveryDecision(RecoveryAction.Fail, "模型拒绝且没有备用 profile")
            }

        BUILD_FAILED, TEST_FAILED ->
            if (consecutiveFailures >= ARBITER_AFTER_FAILURES) {
                RecoveryDecision(
                    RecoveryAction.AskArbiter(failure, consecutiveFailures),
                    "连续 $consecutiveFailures 次门禁失败 · 交仲裁决定策略",
                )
            } else {
                RecoveryDecision(RecoveryAction.BackToExecute, "门禁未过 · 退回 EXECUTE（slot 预算照扣）")
            }

        NETWORK, RATE_LIMITED, TIMEOUT -> when {
            attempts < MAX_SAME_SLOT_RETRIES ->
                RecoveryDecision(
                    RecoveryAction.RetrySameSlot(backoffMs(attempts)),
                    "网络类失败 · 同槽退避重试（第 ${attempts + 1} 次，退避 ${backoffMs(attempts)} ms）",
                )

            fallbackAvailable ->
                RecoveryDecision(RecoveryAction.SwitchProfile(), "重试耗尽 · 切换备用 profile")

            else ->
                RecoveryDecision(RecoveryAction.AskArbiter(failure, consecutiveFailures), "重试耗尽且没有备用 profile · 交仲裁")
        }
    }
}
