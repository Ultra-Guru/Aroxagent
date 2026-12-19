package com.arox.agent.core.tools.mcp

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [McpProtocolVersions] 回归锁 —— 全仓协议修订版的唯一事实源。
 *
 * 锁三件事：
 * 1. 支持列表的成员与顺序（新 → 旧）：头是仍以 initialize 握手的最新修订版
 *    2025-11-25，其后依次是 2025-06-18 / 2025-03-26 / 2024-11-05；2026-07-28
 *    （取消 initialize 握手的无状态修订版）不在列；
 * 2. 服务器侧协商 [McpProtocolVersions.negotiate]：请求版本受支持 → 原样
 *    应答，否则（缺失 / 空白 / 不支持）回最新修订版；
 * 3. 防御式读取 [McpProtocolVersions.protocolVersionOf]：缺失 / JSON null /
 *    非字符串 / 空白一律视为未上报，不向上抛。
 *
 * 修订版字面量在这里钉死是刻意的：升级 LATEST_SUPPORTED 必须同步改这份锁，
 * 而不是悄悄漂移。
 */
class McpProtocolVersionsTest {

    // ═══ 支持列表 ═══

    @Test
    fun `支持列表按新到旧排列且不含无握手的 2026-07-28`() {
        assertEquals(
            listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05"),
            McpProtocolVersions.SUPPORTED
        )
        assertEquals(McpProtocolVersions.SUPPORTED.first(), McpProtocolVersions.LATEST_SUPPORTED)
        assertEquals("2025-11-25", McpProtocolVersions.LATEST_SUPPORTED)
        assertEquals("MCP-Protocol-Version", McpProtocolVersions.HEADER)
        assertFalse("2026-07-28" in McpProtocolVersions.SUPPORTED)
    }

    @Test
    fun `isSupported 对列表内为真 对未知与空值为假`() {
        for (revision in McpProtocolVersions.SUPPORTED) {
            assertTrue(McpProtocolVersions.isSupported(revision))
        }
        assertFalse(McpProtocolVersions.isSupported(null))
        assertFalse(McpProtocolVersions.isSupported(""))
        assertFalse(McpProtocolVersions.isSupported("2026-07-28"))
        assertFalse(McpProtocolVersions.isSupported("2099-01-01"))
        assertFalse(McpProtocolVersions.isSupported("1.0.0"))
    }

    // ═══ 服务器侧协商 ═══

    @Test
    fun `negotiate 原样应答受支持的请求版本`() {
        for (revision in McpProtocolVersions.SUPPORTED) {
            assertEquals(revision, McpProtocolVersions.negotiate(revision))
        }
    }

    @Test
    fun `negotiate 对不支持或缺失的请求版本回最新修订版`() {
        assertEquals(McpProtocolVersions.LATEST_SUPPORTED, McpProtocolVersions.negotiate("2099-01-01"))
        assertEquals(McpProtocolVersions.LATEST_SUPPORTED, McpProtocolVersions.negotiate("2026-07-28"))
        assertEquals(McpProtocolVersions.LATEST_SUPPORTED, McpProtocolVersions.negotiate(null))
        assertEquals(McpProtocolVersions.LATEST_SUPPORTED, McpProtocolVersions.negotiate(""))
        assertEquals(McpProtocolVersions.LATEST_SUPPORTED, McpProtocolVersions.negotiate("   "))
    }

    // ═══ 防御式读取 ═══

    @Test
    fun `protocolVersionOf 读出字符串字段`() {
        val params = buildJsonObject { put("protocolVersion", "2025-03-26") }
        assertEquals("2025-03-26", McpProtocolVersions.protocolVersionOf(params))
        val result = buildJsonObject {
            putJsonObject("capabilities") { put("tools", JsonPrimitive(1)) }
            put("protocolVersion", "2025-06-18")
        }
        assertEquals("2025-06-18", McpProtocolVersions.protocolVersionOf(result))
    }

    @Test
    fun `protocolVersionOf 对缺失 null 非字符串与空白一律返回 null`() {
        assertNull(McpProtocolVersions.protocolVersionOf(null))
        assertNull(McpProtocolVersions.protocolVersionOf(buildJsonObject { }))
        assertNull(
            "JSON null 不是字符串",
            McpProtocolVersions.protocolVersionOf(buildJsonObject { put("protocolVersion", JsonNull) })
        )
        assertNull(
            "数字不是协议修订版",
            McpProtocolVersions.protocolVersionOf(buildJsonObject { put("protocolVersion", 20250618) })
        )
        assertNull(
            "布尔不是协议修订版",
            McpProtocolVersions.protocolVersionOf(buildJsonObject { put("protocolVersion", true) })
        )
        assertNull(
            "空白视为未上报",
            McpProtocolVersions.protocolVersionOf(buildJsonObject { put("protocolVersion", "  ") })
        )
        assertNull(
            "嵌套对象是畸形字段 不得上抛",
            McpProtocolVersions.protocolVersionOf(
                buildJsonObject { putJsonObject("protocolVersion") { put("version", "x") } }
            )
        )
        assertNull(
            "数组是畸形字段 不得上抛",
            McpProtocolVersions.protocolVersionOf(
                buildJsonObject { put("protocolVersion", kotlinx.serialization.json.JsonArray(emptyList())) }
            )
        )
    }
}
