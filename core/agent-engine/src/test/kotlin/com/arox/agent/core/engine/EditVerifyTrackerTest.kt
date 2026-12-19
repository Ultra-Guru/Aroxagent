package com.arox.agent.core.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [EditVerifyTracker]：改文件成功后挂「未验证」标记；之后任何其它工具成功即清零；
 * 催促每任务至多一次；新任务复位。
 */
class EditVerifyTrackerTest {

    private val tracker = EditVerifyTracker()

    @Test
    fun `successful edit marks pending`() {
        tracker.onToolCallOutcome("CodeEdit", success = true)
        assertTrue(tracker.hasUnverifiedEdits)

        tracker.reset()
        tracker.onToolCallOutcome("CodeWrite", success = true)
        assertTrue(tracker.hasUnverifiedEdits)
    }

    @Test
    fun `failed edit does not mark pending`() {
        tracker.onToolCallOutcome("CodeEdit", success = false)

        assertFalse(tracker.hasUnverifiedEdits)
    }

    @Test
    fun `any other successful call clears the mark`() {
        tracker.onToolCallOutcome("CodeEdit", success = true)
        tracker.onToolCallOutcome("CodeRead", success = true)

        assertFalse(tracker.hasUnverifiedEdits)
    }

    @Test
    fun `a failed follow-up call keeps the mark`() {
        tracker.onToolCallOutcome("CodeEdit", success = true)
        tracker.onToolCallOutcome("TerminalExec", success = false)

        assertTrue(tracker.hasUnverifiedEdits)
    }

    @Test
    fun `agent-mode write tools are not tracked`() {
        tracker.onToolCallOutcome("Write", success = true)

        assertFalse(tracker.hasUnverifiedEdits)
    }

    @Test
    fun `nudge is consumed at most once per task`() {
        tracker.onToolCallOutcome("CodeEdit", success = true)

        assertTrue(tracker.consumeNudge())
        assertFalse("second time in the same task must not nudge again", tracker.consumeNudge())
        assertFalse(tracker.consumeNudge())
    }

    @Test
    fun `no nudge without a pending edit`() {
        assertFalse(tracker.consumeNudge())

        tracker.onToolCallOutcome("CodeEdit", success = false)
        assertFalse(tracker.consumeNudge())
    }

    @Test
    fun `reset allows a fresh nudge in the next task`() {
        tracker.onToolCallOutcome("CodeEdit", success = true)
        assertTrue(tracker.consumeNudge())

        tracker.reset()

        assertFalse(tracker.hasUnverifiedEdits)
        assertFalse(tracker.consumeNudge())
        tracker.onToolCallOutcome("CodeEdit", success = true)
        assertTrue(tracker.consumeNudge())
    }
}
