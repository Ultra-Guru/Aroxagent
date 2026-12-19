package com.arox.agent.di

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E6：ShellExecute 的执行通道外层包了交互式命令判定。锁两件事：
 * 命中时以 `Error: ` 开头直接返回、执行器不被调用；正常命令原样透传（命令与超时都不变）。
 */
class InteractiveLaunchWiringTest {

    @Test
    fun `interactive command is refused with Error prefix and the executor is not called`() = runBlocking<Unit> {
        var executed = 0
        val gated = gateInteractiveShell { _, _ -> executed++; "输出" }
        for (cmd in listOf("python3", "vim notes.txt", "tail -f app.log")) {
            val out = gated(cmd, 30)
            assertTrue("$cmd → $out", out.startsWith("Error: interactive program rejected"))
            assertTrue(out, out.contains("TerminalCreate"))
        }
        assertEquals(0, executed)
    }

    @Test
    fun `normal command reaches the executor unchanged`() = runBlocking<Unit> {
        val seen = ArrayList<Pair<String, Int>>()
        val gated = gateInteractiveShell { command, timeoutSec -> seen.add(command to timeoutSec); "输出" }
        for (cmd in listOf("python3 app.py", "tail -n 20 app.log", "ls -la")) {
            assertEquals("输出", gated(cmd, 45))
        }
        assertEquals(3, seen.size)
        assertEquals("python3 app.py" to 45, seen[0])
    }
}
