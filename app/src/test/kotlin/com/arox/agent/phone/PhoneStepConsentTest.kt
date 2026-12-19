package com.arox.agent.phone

import com.arox.agent.core.tools.builtin.phone.PhoneConfirmResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 逐动作确认的答复映射：沉默≠默许——只有显式「允许这一次」才算同意；
 * 拒绝 / 关闭 / 未知选项都不是同意；超时单独回报。
 */
class PhoneStepConsentTest {

    @Test
    fun `only an explicit allow is consent`() {
        assertEquals(
            PhoneConfirmResult.GRANTED,
            PhoneStepConsent.of(PhoneStepConsent.OPTION_ALLOW, skipped = false, timedOut = false)
        )
    }

    @Test
    fun `deny dismissal and unknown answers are not consent`() {
        assertEquals(
            PhoneConfirmResult.DENIED,
            PhoneStepConsent.of(PhoneStepConsent.OPTION_DENY, skipped = false, timedOut = false)
        )
        // 关闭弹窗 / 按返回 = 跳过（skipped），不是同意
        assertEquals(PhoneConfirmResult.DENIED, PhoneStepConsent.of(null, skipped = true, timedOut = false))
        assertEquals(PhoneConfirmResult.DENIED, PhoneStepConsent.of("", skipped = false, timedOut = false))
        // 文字里的「同意」/ 未知选项 id 一律不算
        assertEquals(PhoneConfirmResult.DENIED, PhoneStepConsent.of("yes", skipped = false, timedOut = false))
        assertEquals(PhoneConfirmResult.DENIED, PhoneStepConsent.of("allow_session", skipped = false, timedOut = false))
        // 被标记为跳过的答复即使带着允许的选项 id 也不是同意
        assertEquals(
            PhoneConfirmResult.DENIED,
            PhoneStepConsent.of(PhoneStepConsent.OPTION_ALLOW, skipped = true, timedOut = false)
        )
    }

    @Test
    fun `timeout is reported as timed out`() {
        assertEquals(PhoneConfirmResult.TIMED_OUT, PhoneStepConsent.of(null, skipped = true, timedOut = true))
        assertEquals(
            PhoneConfirmResult.TIMED_OUT,
            PhoneStepConsent.of(PhoneStepConsent.OPTION_DENY, skipped = true, timedOut = true)
        )
    }
}
