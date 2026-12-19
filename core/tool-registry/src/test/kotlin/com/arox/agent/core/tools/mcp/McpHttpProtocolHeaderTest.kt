package com.arox.agent.core.tools.mcp

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * HTTP 通道的协议修订版头回归锁（规范 Transports「Protocol Version Header」：
 * initialize 之后的所有 HTTP 请求 MUST 携带 `MCP-Protocol-Version`，值 SHOULD
 * 是握手协商出的版本；服务器收到不支持的版本 MUST 回 400）。
 *
 * 真实链路：[McpClient] + [McpHttpTransport] 对 MockWebServer（纯 JVM，无
 * mock 框架），断言的是线上实际请求体与请求头 —— 旧实现恒回带
 * `2024-11-05`，服务器应答更新的修订版时严格实现会以 400 拒绝后续请求
 * （表象「握手成功但零工具」）。
 *
 * 帧级（不经 McpClient）的回带语义另见 [McpHttpTransportContractTest]。
 * RecordedRequest 的请求体只能读一次（读取即消费），本类每条请求只读一遍。
 */
class McpHttpProtocolHeaderTest {

    private lateinit var server: MockWebServer
    private lateinit var client: McpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = McpClient(
            config = McpServerConfig(
                name = "mock-remote",
                url = server.url("/mcp").toString(),
                transport = McpTransport.HTTP
            ),
            httpClient = OkHttpClient()
        )
    }

    @After
    fun tearDown() {
        client.shutdown()
        server.shutdown()
    }

    /** 入队：initialize 应答（可不上报版本）→ initialized 通知 202 → tools/list 空清单。 */
    private fun enqueueHandshake(answeredVersion: String?) {
        val versionField = if (answeredVersion == null) "" else "\"protocolVersion\":\"$answeredVersion\","
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{" + versionField +
                        "\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"s\",\"version\":\"1\"}}}"
                )
        )
        // notifications/initialized：规范 202 Accepted 空体
        server.enqueue(MockResponse().setResponseCode(202))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[]}}")
        )
    }

    /** 读出一条已记录请求的 JSON-RPC 报文（请求体只读一次）。 */
    private fun bodyOf(request: RecordedRequest): JsonElement =
        Json.parseToJsonElement(request.body.readUtf8())

    private fun methodOf(request: RecordedRequest): String? =
        bodyOf(request).jsonObject["method"]?.jsonPrimitive?.content

    private fun headerOf(request: RecordedRequest): String? =
        request.getHeader(McpProtocolVersions.HEADER)

    @Test
    fun `initialize 请求体宣告最新修订版 且握手请求头即宣告值`() = runTest {
        enqueueHandshake(answeredVersion = "2025-11-25")

        client.initialize().getOrThrow()

        val init = server.takeRequest()
        val initBody = bodyOf(init)
        assertEquals("initialize", initBody.jsonObject["method"]?.jsonPrimitive?.content)
        assertEquals(
            "规范：客户端 MUST 发送自己支持的最新协议版本",
            "2025-11-25",
            McpProtocolVersions.protocolVersionOf(initBody.jsonObject["params"]?.jsonObject)
        )
        assertEquals(
            "握手请求发出时尚无协商结果 请求头回退客户端宣告值",
            "2025-11-25",
            headerOf(init)
        )
    }

    @Test
    fun `服务器应答旧修订版时后续请求回带该修订版`() = runTest {
        // 服务器不支持 2025-11-25 → 应答它支持的 2025-06-18
        enqueueHandshake(answeredVersion = "2025-06-18")

        client.initialize().getOrThrow()
        assertEquals("2025-06-18", client.negotiatedProtocolVersion)
        client.listTools().getOrThrow()

        assertEquals("initialize", methodOf(server.takeRequest()))
        assertEquals("notifications/initialized", methodOf(server.takeRequest()))
        val list = server.takeRequest()
        assertEquals("tools/list", methodOf(list))
        assertEquals(
            "规范：协议版本头 SHOULD 是握手协商出的版本",
            "2025-06-18",
            headerOf(list)
        )
    }

    @Test
    fun `服务器未上报版本时握手后请求头回退宣告值`() = runTest {
        enqueueHandshake(answeredVersion = null)

        client.initialize().getOrThrow()
        assertNull(client.negotiatedProtocolVersion)
        client.listTools().getOrThrow()

        assertEquals("initialize", methodOf(server.takeRequest()))
        assertEquals("notifications/initialized", methodOf(server.takeRequest()))
        val list = server.takeRequest()
        assertEquals("tools/list", methodOf(list))
        assertEquals("2025-11-25", headerOf(list))
    }

    @Test
    fun `initialized 通知是握手后第一条请求 同样回带协商结果`() = runTest {
        enqueueHandshake(answeredVersion = "2025-03-26")

        client.initialize().getOrThrow()

        assertEquals("initialize", methodOf(server.takeRequest()))
        val notification = server.takeRequest()
        assertEquals("notifications/initialized", methodOf(notification))
        assertEquals(
            "通知也是 initialize 之后的请求 规范 MUST 同样回带",
            "2025-03-26",
            headerOf(notification)
        )
        assertTrue("握手成功", client.isInitialized())
    }
}
