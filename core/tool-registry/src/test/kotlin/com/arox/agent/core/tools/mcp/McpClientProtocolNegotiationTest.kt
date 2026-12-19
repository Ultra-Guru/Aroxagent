package com.arox.agent.core.tools.mcp

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * MCP 客户端协议修订版协商回归锁（事实源 [McpProtocolVersions]，BUILTIN 通道）。
 *
 * 规范 Lifecycle「Version Negotiation」：客户端在 initialize 里宣告自己支持的
 * 最新版本；服务器支持则原样应答，否则应答它支持的另一版本；客户端不支持
 * 应答版本时 SHOULD 断开。本仓的客户端刻意宽松（连通优先）：不支持的应答
 * 版本只留告警 + 启动事件详情，会话照常继续 —— 这份锁同时钉住「宣告最新
 * 修订版」「按应答版本协商」「宽松不断开」三件事。
 *
 * 手写假 transport（仓库无 mock 框架纪律）：initialize 应答可配置的
 * protocolVersion，直接驱动真实的 [McpClient.initialize]；事件流里的每个
 * detail 都来自对假件应答的真实解析。HTTP 请求头的回带另见
 * McpHttpProtocolHeaderTest。
 */
class McpClientProtocolNegotiationTest {

    /**
     * 手写假 MCP 服务器：initialize 应答 [answeredVersion]（null = 不上报，
     * 规范上属畸形握手）；tools/list 回空清单。
     */
    private class FakeServer(private val answeredVersion: String?) : McpTransportHandle {
        /** 收到的全部报文（含通知），按到达顺序。 */
        val received = CopyOnWriteArrayList<Pair<Int?, String>>()

        override suspend fun send(id: Int?, payload: String): JsonObject? {
            received += id to payload
            if (id == null) return null
            val method = Json.parseToJsonElement(payload).jsonObject["method"]!!.jsonPrimitive.content
            return buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                put("result", buildJsonObject {
                    when (method) {
                        "initialize" -> {
                            if (answeredVersion != null) put("protocolVersion", answeredVersion)
                            putJsonObject("capabilities") { putJsonObject("tools") {} }
                            putJsonObject("serverInfo") {
                                put("name", "fake-server")
                                put("version", "9.9.9")
                            }
                        }
                        "tools/list" -> putJsonArray("tools") { }
                        else -> putJsonObject("capabilities") { putJsonObject("tools") {} }
                    }
                })
            }
        }

        override fun isHealthy() = true
        override fun close() = Unit

        /** 指定方法的报文数（通知也算）。 */
        fun countOf(method: String): Int = received.count { (_, payload) ->
            Json.parseToJsonElement(payload).jsonObject["method"]?.jsonPrimitive?.content == method
        }
    }

    /** 每次 handshake() 建一台假件 + 一个真实客户端，返回两者。 */
    private class Session(val server: FakeServer, val client: McpClient)

    private val events = CopyOnWriteArrayList<McpStartupEvent>()

    private suspend fun handshake(answeredVersion: String?): Session {
        val server = FakeServer(answeredVersion)
        val client = McpClient(
            config = McpServerConfig(name = "fake", transport = McpTransport.BUILTIN),
            httpClient = okhttp3.OkHttpClient(),
            builtinTransportFactory = { server },
            startupListener = { events += it }
        )
        client.initialize().getOrThrow()
        return Session(server, client)
    }

    private fun detailOf(stage: McpStartupStage): String =
        events.single { it.stage == stage }.detail

    @Test
    fun `initialize 宣告最新握手修订版 2025-11-25`() = runTest {
        val session = handshake(answeredVersion = "2025-11-25")

        val initPayload = session.server.received.first { it.first != null }.second
        val params = Json.parseToJsonElement(initPayload).jsonObject["params"]!!.jsonObject
        assertEquals(
            "规范：客户端 MUST 发送自己支持的最新协议版本",
            "2025-11-25",
            McpProtocolVersions.protocolVersionOf(params)
        )
        val sent = detailOf(McpStartupStage.INITIALIZE_SENT)
        assertTrue("INITIALIZE_SENT 事件如实带宣告版本: $sent", sent.contains("protocol 2025-11-25"))
    }

    @Test
    fun `服务器应答列表内修订版即协商结果`() = runTest {
        for (revision in McpProtocolVersions.SUPPORTED) {
            events.clear()
            val client = handshake(answeredVersion = revision).client

            assertEquals(revision, client.negotiatedProtocolVersion)
            val detail = detailOf(McpStartupStage.INITIALIZE_RESULT)
            assertTrue("detail=$detail", detail.contains("protocol $revision"))
            assertFalse("列表内版本不得带宽松标记: $detail", detail.contains("宽松"))
        }
    }

    @Test
    fun `协商后 initialized 通知照常发出 握手阶段完整走完`() = runTest {
        val session = handshake(answeredVersion = "2025-06-18")

        assertEquals(1, session.server.countOf("notifications/initialized"))
        assertEquals(
            listOf(
                McpStartupStage.SPAWN,
                McpStartupStage.INITIALIZE_SENT,
                McpStartupStage.INITIALIZE_RESULT,
                McpStartupStage.INITIALIZED
            ),
            events.map { it.stage }
        )
    }

    @Test
    fun `服务器应答未知修订版时宽松继续并留事件详情`() = runTest {
        val client = handshake(answeredVersion = "2099-01-01").client

        // 规范 SHOULD 断开；本仓连通优先：握手已成功（handshake 不会抛）、会话照常建立
        assertTrue(client.isInitialized())
        assertEquals("协商结果如实记录服务器应答", "2099-01-01", client.negotiatedProtocolVersion)
        assertFalse(McpProtocolVersions.isSupported(client.negotiatedProtocolVersion))
        val detail = detailOf(McpStartupStage.INITIALIZE_RESULT)
        assertTrue("detail=$detail", detail.contains("protocol 2099-01-01"))
        assertTrue("未知版本必须在时间线上标明: $detail", detail.contains("宽松继续未断开"))
        assertFalse("握手失败事件不得出现", events.any { it.stage == McpStartupStage.FAILED })
        // 握手后的调用照常可用
        assertTrue(client.listTools().isSuccess)
    }

    @Test
    fun `服务器未上报 protocolVersion 时宽松继续`() = runTest {
        val session = handshake(answeredVersion = null)

        assertNull(session.client.negotiatedProtocolVersion)
        val detail = detailOf(McpStartupStage.INITIALIZE_RESULT)
        assertTrue("detail=$detail", detail.contains("未上报"))
        assertEquals(1, session.server.countOf("notifications/initialized"))
    }

    @Test
    fun `shutdown 清空协商结果`() = runTest {
        val client = handshake(answeredVersion = "2025-06-18").client
        assertEquals("2025-06-18", client.negotiatedProtocolVersion)

        client.shutdown()

        assertNull(client.negotiatedProtocolVersion)
    }
}
