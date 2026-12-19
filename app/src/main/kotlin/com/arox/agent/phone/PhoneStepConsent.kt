package com.arox.agent.phone

import com.arox.agent.core.tools.builtin.phone.PhoneConfirmResult

/**
 * # 逐动作确认的答复映射（纯函数，可 JVM 单测）
 *
 * 沉默≠默许：只有用户显式点了「允许这一次」才算同意。超时、关闭弹窗、跳过、
 * 返回未知选项 id，一律不是同意——其中「超时」与「明确拒绝」分别回报，模型拿到
 * 可行动的原因（在场重试 vs 换方案）。生产接线见 [AndroidPhonePort.confirmStep]：
 * 复用既有的 UserQuestionBridge 提问卡，超时由桥折叠成 `timedOut`。
 */
internal object PhoneStepConsent {

    /** 弹窗选项 id（对应 AgentQuestionOption.id；与权限门 / 风险门的选项语义分开）。 */
    const val OPTION_ALLOW = "phone_allow_once"
    const val OPTION_DENY = "phone_deny"

    fun of(selectedOptionId: String?, skipped: Boolean, timedOut: Boolean): PhoneConfirmResult =
        when {
            !skipped && selectedOptionId == OPTION_ALLOW -> PhoneConfirmResult.GRANTED
            skipped && timedOut -> PhoneConfirmResult.TIMED_OUT
            else -> PhoneConfirmResult.DENIED
        }
}
