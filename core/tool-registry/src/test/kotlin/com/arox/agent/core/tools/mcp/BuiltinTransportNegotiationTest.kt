package com.arox.agent.core.tools.mcp

import com.arox.agent.core.tools.fusion.rea.ReaBuiltinMcpTransport
import com.arox.agent.core.tools.fusion.shrimp.ShrimpBuiltinMcpTransport
import com.arox.agent.core.tools.fusion.shrimp.ShrimpTaskStore
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 内置（进程内）MCP 服务器的协议修订版协商回归锁。
 *
 * 规范 Lifecycle「Version Negotiation」服务器侧：客户端请求的版本受支持 →
 * MUST 原样应答；否则 MUST 应答另一个受支持的版本（SHOULD 最新）。七台
 * 内置服务器曾各自写死 `2024-11-05`，本仓客户端一升级宣告就会跟自己的
 * 进程内服务器「协商失败」。现在统一走 [McpProtocolVersions.negotiate]。
 *
 * 取 core 模块内的两台（REA / Shrimp）作代表：app 模块的 GitHub / 搜索 /
 * 思考 / 记忆 / 文件系统五台是同一行协商代码，由
 * [McpProtocolVersionsTest] 与各模块既有的握手测试覆盖。
 */
class BuiltinTransportNegotiationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private suspend fun initializeVersion(handle: McpTransportHandle, requestedParams: String): String? {
        val response = handle.send(
            1,
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":$requestedParams}"""
        )
        return response!!["result"]!!.jsonObject["protocolVersion"]?.jsonPrimitive?.content
    }

    private val transports: List<Pair<String, () -> McpTransportHandle>> = listOf(
        "rea" to { ReaBuiltinMcpTransport() },
        "shrimp" to { ShrimpBuiltinMcpTransport(ShrimpTaskStore(tmp.newFolder("shrimp-${System.nanoTime()}"))) }
    )

    @Test
    fun `受支持的请求修订版一律原样应答`() = runTest {
        for ((name, factory) in transports) {
            for (revision in McpProtocolVersions.SUPPORTED) {
                assertEquals(
                    "$name ← $revision",
                    revision,
                    initializeVersion(factory(), """{"protocolVersion":"$revision"}""")
                )
            }
        }
    }

    @Test
    fun `不支持的请求修订版回最新修订版`() = runTest {
        for ((name, factory) in transports) {
            assertEquals(
                "$name ← 未知修订版",
                McpProtocolVersions.LATEST_SUPPORTED,
                initializeVersion(factory(), """{"protocolVersion":"2099-01-01"}""")
            )
            assertEquals(
                "$name ← 无握手的 2026-07-28",
                McpProtocolVersions.LATEST_SUPPORTED,
                initializeVersion(factory(), """{"protocolVersion":"2026-07-28"}""")
            )
        }
    }

    @Test
    fun `未上报请求修订版回最新修订版`() = runTest {
        for ((name, factory) in transports) {
            assertEquals("$name ← 空 params", McpProtocolVersions.LATEST_SUPPORTED, initializeVersion(factory(), "{}"))
            assertEquals("$name ← 缺 protocolVersion", McpProtocolVersions.LATEST_SUPPORTED, initializeVersion(factory(), """{"capabilities":{}}"""))
            assertEquals("$name ← 空白", McpProtocolVersions.LATEST_SUPPORTED, initializeVersion(factory(), """{"protocolVersion":"  "}"""))
        }
    }
}
