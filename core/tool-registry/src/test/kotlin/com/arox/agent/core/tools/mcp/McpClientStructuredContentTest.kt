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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * tools/call 结果渲染回归锁 —— 结构化工具输出（2025-06-18 起的
 * `structuredContent` / `outputSchema`）。
 *
 * 规范 Tools「Structured Content」：结构化内容放在结果的 `structuredContent`
 * 字段；为了向后兼容，工具 SHOULD 同时把序列化 JSON 放进一个 TextContent 块
 * —— 但这只是 SHOULD，服务器完全可以**只**回 `structuredContent`
 * （content 缺席或为空数组）。旧实现只认 text，这种结果会被渲染成空串，
 * 模型看到「工具已运行但无输出」。现在 content 无文本时回退到
 * `structuredContent` 的完整 JSON（模型可消费的机器可读形态）。
 *
 * 手写假 transport（无 mock 框架），驱动真实的 [McpClient.callTool]。
 */
class McpClientStructuredContentTest {

    /** 手写假 MCP 服务器：tools/call 原样回一段配置的 result JSON。 */
    private class FakeToolServer(private val callResultJson: String) : McpTransportHandle {
        override suspend fun send(id: Int?, payload: String): JsonObject? {
            if (id == null) return null
            val method = Json.parseToJsonElement(payload).jsonObject["method"]!!.jsonPrimitive.content
            return buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put(
                    "result",
                    if (method == "tools/call") {
                        Json.parseToJsonElement(callResultJson).jsonObject
                    } else {
                        buildJsonObject {
                            put("protocolVersion", "2025-11-25")
                            putJsonObject("capabilities") { putJsonObject("tools") {} }
                        }
                    }
                )
            }
        }

        override fun isHealthy() = true
        override fun close() = Unit
    }

    private fun clientOf(callResultJson: String): McpClient = McpClient(
        config = McpServerConfig(name = "fake", transport = McpTransport.BUILTIN),
        httpClient = okhttp3.OkHttpClient(),
        builtinTransportFactory = { FakeToolServer(callResultJson) }
    )

    private suspend fun call(callResultJson: String): McpToolResult {
        val client = clientOf(callResultJson)
        client.initialize().getOrThrow()
        return client.callTool("get_weather_data", "{}").getOrThrow()
    }

    private fun parsed(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `结果只有 structuredContent 时整段 JSON 渲染给模型`() = runTest {
        val result = call("""{"structuredContent":{"temperature":22.5,"conditions":"Partly cloudy"}}""")

        assertEquals(
            "structuredContent 整段即模型可见输出",
            parsed("""{"temperature":22.5,"conditions":"Partly cloudy"}"""),
            parsed(result.content)
        )
        assertTrue("不能是空串（否则模型看到「工具已运行但无输出」）", result.content.isNotBlank())
        assertFalse(result.isError)
    }

    @Test
    fun `content 为空数组且带 structuredContent 时同样回退 structuredContent`() = runTest {
        val result = call("""{"content":[],"structuredContent":{"city":"Shanghai","aqi":42}}""")

        assertEquals(parsed("""{"city":"Shanghai","aqi":42}"""), parsed(result.content))
        assertFalse(result.isError)
    }

    @Test
    fun `content 有文本时文本优先 不用 structuredContent 覆盖`() = runTest {
        // 规范的向后兼容形态：TextContent 块 + structuredContent 并存
        val result = call(
            """{"content":[{"type":"text","text":"Partly cloudy, 22.5"}],"structuredContent":{"temperature":22.5}}"""
        )

        assertEquals("Partly cloudy, 22.5", result.content)
    }

    @Test
    fun `只有 structuredContent 的工具执行错误保留 isError`() = runTest {
        val result = call("""{"structuredContent":{"error":"city not found"},"isError":true}""")

        assertEquals(parsed("""{"error":"city not found"}"""), parsed(result.content))
        assertTrue("isError 必须透传（McpCall 据此走 Error 文案）", result.isError)
    }
}
