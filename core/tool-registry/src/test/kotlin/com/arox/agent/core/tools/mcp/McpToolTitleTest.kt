package com.arox.agent.core.tools.mcp

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * tools/list 的 `title` 读取回归锁 —— 规范自 2025-06-18 起把 `title` 放在工具顶层，
 * 更早的服务器放在 `annotations` 里；两处都认，顶层优先。
 *
 * 手写假 transport（无 mock 框架），驱动真实的 [McpClient.listTools]。
 */
class McpToolTitleTest {

    /** 手写假 MCP 服务器：tools/list 回一段配置的 tools JSON。 */
    private class FakeCatalogServer(private val toolsJson: String) : McpTransportHandle {
        override suspend fun send(id: Int?, payload: String): JsonObject? {
            if (id == null) return null
            val method = Json.parseToJsonElement(payload).jsonObject["method"]!!.jsonPrimitive.content
            return buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put(
                    "result",
                    if (method == "tools/list") {
                        buildJsonObject { put("tools", Json.parseToJsonElement(toolsJson)) }
                    } else {
                        buildJsonObject {
                            put("protocolVersion", McpProtocolVersions.LATEST_SUPPORTED)
                            putJsonObject("capabilities") { putJsonObject("tools") {} }
                        }
                    }
                )
            }
        }

        override fun isHealthy() = true
        override fun close() = Unit
    }

    private suspend fun titles(toolsJson: String): List<String?> {
        val client = McpClient(
            config = McpServerConfig(name = "fake", transport = McpTransport.BUILTIN),
            httpClient = okhttp3.OkHttpClient(),
            builtinTransportFactory = { FakeCatalogServer(toolsJson) }
        )
        client.initialize().getOrThrow()
        return client.listTools().getOrThrow().map { it.title }
    }

    @Test
    fun `top-level title is read and wins over annotations title`() = runTest {
        assertEquals(
            listOf("Search the web", "Legacy title"),
            titles(
                """[
                {"name":"search","description":"d","inputSchema":{"type":"object"},
                 "title":"Search the web","annotations":{"title":"old"}},
                {"name":"legacy","description":"d","inputSchema":{"type":"object"},
                 "annotations":{"title":"Legacy title"}}
            ]"""
            )
        )
    }

    @Test
    fun `missing or null title yields null`() = runTest {
        assertEquals(
            listOf<String?>(null, null),
            titles(
                """[
                {"name":"a","description":"d","inputSchema":{"type":"object"}},
                {"name":"b","description":"d","inputSchema":{"type":"object"},"title":null}
            ]"""
            )
        )
    }
}
