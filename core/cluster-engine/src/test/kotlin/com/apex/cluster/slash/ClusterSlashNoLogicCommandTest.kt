package com.apex.cluster.slash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 契约：集群作用域内没有任何思考档位类命令 —— 思考档位命令一律落 Unknown 并提示
 * 「集群使用 /phase 与 /budget，思考档位不适用」；主源码不登记、不 import Coding 的斜杠命令表。
 */
class ClusterSlashNoLogicCommandTest {

    private val thinkingCommands = listOf(
        "/logic",
        "/logic on",
        "/logic off",
        "/model ultra",
        "/model gpt-5",
        "/think deep",
        "/ultra",
        "/effort high",
        "/reasoning high",
        "/mode deep-think",
    )

    @Test
    fun `思考档位类命令在集群内一律 Unknown 并提示改用 phase 与 budget`() {
        for (raw in thinkingCommands) {
            val command = ClusterSlashParser.parse(raw)
            assertTrue("$raw → $command", command is ClusterSlashCommand.Unknown)
            val unknown = command as ClusterSlashCommand.Unknown
            assertEquals(raw, unknown.raw)
            assertEquals("unknown_command", unknown.reason)
            assertTrue("$raw 的提示应指向集群命令", unknown.hint.contains("/phase 与 /budget"))
            assertTrue("$raw 的提示应说明档位不适用", unknown.hint.contains("思考档位不适用"))
        }
    }

    @Test
    fun `解析无状态：档位命令夹在合法命令之间不改变合法命令的结果`() {
        val expected = ClusterSlashParser.parse("/phase verify")
        ClusterSlashParser.parse("/think deep")
        ClusterSlashParser.parse("/logic on")
        assertEquals("未登记命令不建任何档位状态", expected, ClusterSlashParser.parse("/phase verify"))
        assertEquals(expected, ClusterSlashParser.parse("/phase verify"))
    }

    @Test
    fun `命令表不含任何档位类命令名`() {
        val banned = setOf("logic", "model", "think", "ultra", "effort", "reasoning", "mode", "deep", "tier")
        for (name in ClusterSlashParser.COMMANDS) {
            assertFalse("$name 不应出现在集群命令表", name in banned)
        }
        assertEquals(9, ClusterSlashParser.COMMANDS.size)
    }

    @Test
    fun `主源码不登记档位命令字面量也不 import Coding 的斜杠命令表与思考档位包`() {
        val source = mainSource()
        assumeTrue("源码文件不在可定位路径内", source != null)
        val text = source!!.readText()
        assertFalse("不得出现档位命令字面量", text.contains("/logic"))
        assertFalse(
            "不得 import Coding 的斜杠命令表",
            Regex("^import com\\.apex\\.agent\\.slash\\b", RegexOption.MULTIPLE).containsMatchIn(text),
        )
        assertFalse(
            "不得 import 思考档位包",
            Regex("^import com\\.apex\\.agent\\.thinking\\b", RegexOption.MULTIPLE).containsMatchIn(text),
        )
    }

    /** 从测试工作目录（模块目录）向上找主源码；找不到时由调用方跳过而不是误报 */
    private fun mainSource(): File? {
        val relative = "src/main/kotlin/com/apex/cluster/slash/ClusterSlash.kt"
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        repeat(5) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir?.parentFile
        }
        return null
    }
}
