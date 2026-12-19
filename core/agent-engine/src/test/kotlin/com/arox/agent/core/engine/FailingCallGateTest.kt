package com.arox.agent.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FailingCallGate]：同一条调用失败达到阈值后不再放行；任何一次成功清空连败
 * 窗口；不同实参 / 不同工具互不牵连；新任务复位。
 */
class FailingCallGateTest {

    private val gate = FailingCallGate()

    @Test
    fun `passes until the same call has failed the threshold times`() {
        gate.reset(FailingCallGate.DEFAULT_MAX_IDENTICAL_FAILURES)

        assertNull(gate.screen("ShellExecute", """{"cmd":"ls"}"""))

        gate.record("ShellExecute", """{"cmd":"ls"}""", success = false)
        assertNull("first failure still passes", gate.screen("ShellExecute", """{"cmd":"ls"}"""))

        gate.record("ShellExecute", """{"cmd":"ls"}""", success = false)
        val blocked = gate.screen("ShellExecute", """{"cmd":"ls"}""")
        assertNotNull(blocked)
        assertTrue(blocked.orEmpty(), blocked.orEmpty().startsWith("Error: repeated failure"))
        assertTrue(blocked.orEmpty(), blocked.orEmpty().contains("ShellExecute"))
        assertTrue(blocked.orEmpty(), blocked.orEmpty().contains("NOT executed again"))
        assertEquals(1, gate.blockedCount)
    }

    @Test
    fun `a success clears the failure window`() {
        gate.reset(2)
        gate.record("ShellExecute", """{"cmd":"ls"}""", success = false)
        gate.record("ShellExecute", """{"cmd":"ls"}""", success = false)
        assertNotNull(gate.screen("ShellExecute", """{"cmd":"ls"}"""))

        gate.record("Read", """{"path":"a"}""", success = true)

        assertNull(gate.screen("ShellExecute", """{"cmd":"ls"}"""))
        assertEquals(0, gate.trackedCount())
    }

    @Test
    fun `different arguments or tools do not accumulate together`() {
        gate.reset(2)
        gate.record("ShellExecute", """{"cmd":"ls"}""", success = false)
        gate.record("ShellExecute", """{"cmd":"ls -l"}""", success = false)
        gate.record("Write", """{"cmd":"ls"}""", success = false)

        assertNull(gate.screen("ShellExecute", """{"cmd":"ls"}"""))
        assertNull(gate.screen("ShellExecute", """{"cmd":"ls -l"}"""))
        assertNull(gate.screen("Write", """{"cmd":"ls"}"""))
    }

    @Test
    fun `argument whitespace does not defeat identity`() {
        gate.reset(2)
        gate.record("ShellExecute", """{"cmd":"ls"}""", success = false)
        gate.record("ShellExecute", """  {"cmd":"ls"}  """, success = false)

        assertNotNull(gate.screen("ShellExecute", """{"cmd":"ls"}"""))
    }

    @Test
    fun `reset restores a clean gate and applies the new threshold`() {
        gate.reset(1)
        gate.record("ShellExecute", """{"cmd":"ls"}""", success = false)
        assertNotNull(gate.screen("ShellExecute", """{"cmd":"ls"}"""))

        gate.reset(3)

        assertNull(gate.screen("ShellExecute", """{"cmd":"ls"}"""))
        assertEquals(0, gate.trackedCount())
        assertEquals(0, gate.blockedCount)
    }

    @Test
    fun `tracked signatures are bounded`() {
        gate.reset(2)
        repeat(70) { i -> gate.record("Tool$i", """{"i":$i}""", success = false) }

        assertEquals(64, gate.trackedCount())
    }

    @Test
    fun `a huge threshold never blocks`() {
        gate.reset(Int.MAX_VALUE)
        repeat(5) { gate.record("ShellExecute", """{"cmd":"ls"}""", success = false) }

        assertNull(gate.screen("ShellExecute", """{"cmd":"ls"}"""))
    }
}
