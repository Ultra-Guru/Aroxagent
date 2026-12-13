package com.apex.cluster.slash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 未登记的斜杠命令原样作为普通消息转发（不报错、不改写），并带集群提示。 */
class ClusterSlashUnknownPassthroughTest {

    private val unregistered = listOf(
        "/model gpt-5",
        "/compact",
        "/clear",
        "/help",
        "/config",
        "/mode build",
        "/resume",
        "/export chat.md",
        "/--force",
        "/home/user/file",
    )

    @Test
    fun `未登记的斜杠命令降级 Unknown：原文、原因、集群提示`() {
        for (raw in unregistered) {
            val command = ClusterSlashParser.parse(raw)
            assertTrue("$raw → $command", command is ClusterSlashCommand.Unknown)
            val unknown = command as ClusterSlashCommand.Unknown
            assertEquals("原文必须原样保留才能被转发", raw, unknown.raw)
            assertEquals("unknown_command", unknown.reason)
            assertTrue("$raw 的提示应指向集群命令", unknown.hint.contains("/phase 与 /budget"))
            assertTrue("$raw 的提示应说明档位不适用", unknown.hint.contains("思考档位不适用"))
        }
    }

    @Test
    fun `畸形命令同样原样转发，不会被丢弃或改写成合法命令`() {
        val malformed = listOf("/", "/budget abc", "/pin", "/arbitrate majority", "/ticker a b")
        for (raw in malformed) {
            val command = ClusterSlashParser.parse(raw)
            assertTrue("$raw → $command", command is ClusterSlashCommand.Unknown)
            assertEquals(raw, command.raw)
            assertTrue((command as ClusterSlashCommand.Unknown).hint.isNotEmpty())
        }
    }

    @Test
    fun `未登记命令可以与合法命令混排：合法的不受影响`() {
        val expected = ClusterSlashParser.parse("/phase verify")
        assertEquals(expected, ClusterSlashParser.parse("/phase verify"))
        ClusterSlashParser.parse("/model ultra")
        ClusterSlashParser.parse("/think deep")
        assertEquals("未登记命令不留状态", expected, ClusterSlashParser.parse("/phase verify"))
    }

    @Test
    fun `命令名大小写不敏感：登记的九条命令都不会落成 Unknown`() {
        val registered = listOf(
            "/CLUSTER g",
            "/Team core",
            "/PHASE",
            "/BUDGET",
            "/PIN s",
            "/UNPIN s",
            "/VERIFY",
            "/ARBITRATE human",
            "/TICKER",
        )
        for (raw in registered) {
            assertFalse("$raw 应是登记命令", ClusterSlashParser.parse(raw) is ClusterSlashCommand.Unknown)
        }
    }

    @Test
    fun `普通消息与 Unknown 是两类：不以斜杠开头的不算未登记命令`() {
        assertTrue(ClusterSlashParser.parse("model gpt-5") is ClusterSlashCommand.Plain)
        assertTrue(ClusterSlashParser.parse("/model gpt-5") is ClusterSlashCommand.Unknown)
        assertFalse(ClusterSlashParser.parse("/model gpt-5") is ClusterSlashCommand.Plain)
    }
}
