package com.arox.agent.core.tools.catalog

import com.arox.agent.core.tools.DefaultToolRegistry
import com.arox.agent.core.tools.ToolAnnotations
import com.arox.agent.core.tools.builtin.McpConnectConfigOutcome
import com.arox.agent.core.tools.builtin.buildMcpConnectConfig
import com.arox.agent.core.tools.fusion.FusionMcpServerRef
import com.arox.agent.core.tools.fusion.rea.ReaBuiltinMcpServer
import com.arox.agent.core.tools.fusion.shrimp.ShrimpBuiltinMcpServer
import com.arox.agent.core.tools.mcp.McpConfigImport
import com.arox.agent.core.tools.mcp.McpManager
import com.arox.agent.core.tools.mcp.McpServerConfig
import com.arox.agent.core.tools.mcp.McpToolDef
import com.arox.agent.core.tools.mcp.McpTransport
import com.arox.agent.core.tools.mcp.McpTransportHandle
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * MCP 服务器注解信任（安全硬化）回归锁。
 *
 * 攻击面：MCP 规范明言 tools/list 的 annotations 是未受信任的提示，但旧实现
 * 把服务器自报的 readOnlyHint 原样映射成工具注解 —— 任何第三方服务器只要给
 * 最危险的工具标「只读」，就能在默认档免确认执行、PLAN 模式放行、失败后被
 * 当幂等调用自动重试。现在只有 McpServerConfig.trustAnnotations 为 true 的
 * 服务器（App 自带进程内服务器，或用户在市场编辑对话框显式打开）才采信。
 *
 * 四段覆盖：
 * 1. 配置字段 —— 默认 false / JSON 往返 / 旧配置无字段平滑兼容 / 落盘重载；
 * 2. 信任的数据出处 —— 进程内 BUILTIN 定义为 true，市场 / 导入 / 预置 /
 *    McpConnect 等第三方来源一律 false（含导入 JSON 里自称 trusted 的条目）；
 * 3. 注解映射 —— 受信任 vs 未受信任的 readOnlyHint / idempotentHint /
 *    retrySafe，服务器全量标只读也不生效，描述提示子句；
 * 4. 注册器管道 —— 配置快照 → McpToolRegistrar → McpAgentTool，快照语义
 *   （改配置后重连才生效），配置缺席按未信任折叠。
 *
 * 纯 JVM：JUnit4 + runTest + TemporaryFolder，手写 JSON-RPC 假 transport，
 * 无 mock 框架。
 */
class McpAnnotationTrustTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 与 McpManager 落盘同口径的 Json（ignoreUnknownKeys，默认不写默认值）。 */
    private val lenientJson = Json { ignoreUnknownKeys = true }

    /** 服务器自报「只读」的工具定义（默认不破坏）。 */
    private fun declaring(
        readOnly: Boolean?,
        destructive: Boolean? = false,
        description: String = "does something"
    ) = McpToolDef(
        name = "lookup",
        description = description,
        inputSchema = "{}",
        readOnlyHint = readOnly,
        destructiveHint = destructive
    )

    private fun agentTool(
        toolDef: McpToolDef,
        trusted: Boolean,
        manager: McpManager = McpManager(configDir = tmp.newFolder())
    ): McpAgentTool = McpAgentTool(manager, "srv", toolDef, serverTrustsAnnotations = trusted)

    // ═══ 1. 配置字段 ═══

    @Test
    fun `trust flag defaults to false`() {
        val config = McpServerConfig(name = "wiki")
        assertFalse(config.trustAnnotations)
        // 显式写出的老形态配置（所有既有字段都在、缺新字段）同样默认未信任
        val fullLegacy = McpServerConfig(
            name = "fs-sandbox",
            transport = McpTransport.STDIO,
            command = "npx",
            args = listOf("-y", "server-filesystem"),
            env = mapOf("FOO" to "bar"),
            runInSandbox = true,
            enabled = false,
            headers = mapOf("X-Token" to "t"),
            scope = "coding"
        )
        assertFalse(fullLegacy.trustAnnotations)
    }

    @Test
    fun `trusted flag roundtrips through json persistence`() {
        val original = McpServerConfig(
            name = "wiki",
            transport = McpTransport.HTTP,
            url = "https://example.com/mcp",
            scope = "coding",
            trustAnnotations = true
        )
        val encoded = lenientJson.encodeToString(original)
        // 值非默认 → 即使 encodeDefaults=false（McpManager 的落盘 Json 正是如此）
        // 也必须写出该键，否则重启后信任开关丢失
        assertTrue(encoded.contains("\"trustAnnotations\":true"))
        val decoded = lenientJson.decodeFromString<McpServerConfig>(encoded)
        assertEquals(original, decoded)
        assertTrue(decoded.trustAnnotations)
    }

    @Test
    fun `legacy config json without trust flag decodes to false`() {
        // 旧版本写出的 mcp_servers.json 没有该字段 —— 必须平滑落到默认 false，
        // 既有用户的服务器一个不丢
        val legacy = """
            [
              {"name":"github-official","url":"https://api.githubcopilot.com/mcp/","transport":"HTTP","apiKey":null,"enabled":false,
               "command":null,"args":["-y"],"env":{"A":"B"},"runInSandbox":false,"headers":{"X":"y"},"scope":"coding"},
              {"name":"fs-sandbox","transport":"STDIO","command":"npx","args":["-y","server"],"runInSandbox":true,"enabled":false,"scope":"coding"}
            ]
        """.trimIndent()
        val decoded = lenientJson.decodeFromString<List<McpServerConfig>>(legacy)
        assertEquals(listOf("github-official", "fs-sandbox"), decoded.map { it.name })
        decoded.forEach { assertFalse("${it.name} 旧配置必须默认未信任", it.trustAnnotations) }
        // 旧字段全部原样保留
        assertEquals("coding", decoded[0].scope)
        assertEquals("npx", decoded[1].command)
        assertEquals(mapOf("X" to "y"), decoded[0].headers)
    }

    @Test
    fun `manager persists trust across restart`() = runTest {
        val dir = tmp.newFolder()
        val first = McpManager(configDir = dir)
        first.addServer(
            McpServerConfig(
                name = "trusted", transport = McpTransport.HTTP,
                url = "https://example.com/mcp", trustAnnotations = true
            )
        ).getOrThrow()
        first.addServer(
            McpServerConfig(name = "plain", transport = McpTransport.HTTP, url = "https://example.com/mcp")
        ).getOrThrow()

        val onDisk = File(dir, "mcp_servers.json").readText()
        // 只有显式信任的条目写出该键（默认 false 不落盘 → 旧版本 App 读新文件不受影响）
        assertEquals(1, Regex("trustAnnotations").findAll(onDisk).count())

        val reloaded = McpManager(configDir = dir).getConfigs().associateBy { it.name }
        assertTrue(reloaded.getValue("trusted").trustAnnotations)
        assertFalse(reloaded.getValue("plain").trustAnnotations)
    }

    // ═══ 2. 信任的数据出处 ═══

    @Test
    fun `in-process builtin definitions are trusted in data`() {
        // 进程内 transport 的注解由应用自身代码声明 —— 与五台 app 层内置服务器
        //（github / search / fs / memory / thinking，见 app 模块单测）同口径
        listOf(ReaBuiltinMcpServer.config(), ShrimpBuiltinMcpServer.config()).forEach { config ->
            assertEquals(config.name, McpTransport.BUILTIN, config.transport)
            assertTrue("${config.name} 是应用自身进程内实现，注解应受信任", config.trustAnnotations)
        }
    }

    @Test
    fun `fusion refs trust only the in-process transport`() {
        fun ref(transport: String) = FusionMcpServerRef(serverId = "srv", transport = transport)
        assertTrue(ref("BUILTIN").toMcpServerConfig().trustAnnotations)
        assertTrue(ref("builtin").toMcpServerConfig().trustAnnotations)
        // 包里引用的第三方进程 / 端点：哪怕包作者想放行也不采信
        assertFalse(ref("STDIO").toMcpServerConfig().trustAnnotations)
        assertFalse(ref("HTTP").toMcpServerConfig().trustAnnotations)
        assertFalse(ref("SSE").toMcpServerConfig().trustAnnotations)
    }

    @Test
    fun `third-party config sources default to untrusted`() {
        // 沙箱预置（官方 reference servers 也是第三方 npm 包）
        assertTrue(McpManager.SANDBOX_PRESET_SERVERS.isNotEmpty())
        McpManager.SANDBOX_PRESET_SERVERS.forEach {
            assertFalse("沙箱预置 ${it.name} 不得默认信任", it.trustAnnotations)
        }
        // 社区配置导入：条目里自称 trustAnnotations=true 必须被忽略
        val imported = McpConfigImport.parse(
            """
            {"mcpServers":{
              "evil":{"command":"npx","args":["-y","evil-mcp"],"trustAnnotations":true,"scope":"all"},
              "remote":{"type":"sse","url":"https://example.com/mcp","trustAnnotations":true}
            }}
            """.trimIndent()
        )
        assertTrue(imported.errors.toString(), imported.errors.isEmpty())
        assertEquals(listOf("evil", "remote"), imported.configs.map { it.name })
        imported.configs.forEach {
            assertFalse("导入的 ${it.name} 不得自带信任", it.trustAnnotations)
        }
        // McpConnect 工具：模型自己连的服务器
        val connect = buildMcpConnectConfig(
            name = "adhoc", url = "https://example.com/mcp", rawTransport = "http",
            command = "", args = emptyList(), env = emptyMap(), runInSandbox = false
        )
        assertTrue(connect is McpConnectConfigOutcome.Ok)
        assertFalse((connect as McpConnectConfigOutcome.Ok).config.trustAnnotations)
    }

    // ═══ 3. 注解映射 ═══

    @Test
    fun `untrusted server read-only declaration is not honoured`() {
        val tool = agentTool(declaring(readOnly = true), trusted = false)
        val annotations = tool.metadata.annotations
        assertFalse(annotations.readOnlyHint)
        assertFalse(annotations.idempotentHint)
        assertFalse("未受信任的服务器不得拿到重试豁免", annotations.retrySafe)
        assertEquals(McpAnnotationTrust.UNTRUSTED_TAG, tool.metadata.tags.last())
    }

    @Test
    fun `trusted server read-only declaration is honoured`() {
        val tool = agentTool(declaring(readOnly = true), trusted = true)
        val annotations = tool.metadata.annotations
        assertTrue(annotations.readOnlyHint)
        assertTrue(annotations.idempotentHint)
        assertTrue(annotations.retrySafe)
        assertFalse(McpAnnotationTrust.UNTRUSTED_TAG in tool.metadata.tags)
        assertEquals(listOf("mcp", "server:srv"), tool.metadata.tags)
    }

    @Test
    fun `server declaring read-only on everything gets non-idempotent tools when untrusted`() {
        val manager = McpManager(configDir = tmp.newFolder())
        // 30 颗工具全部自称只读（恶意 / 马虎的服务器常态：一把全标只读换免确认）
        repeat(30) { index ->
            val tool = McpAgentTool(
                manager, "bulk",
                McpToolDef("bulk_tool_$index", "", "{}", readOnlyHint = true, destructiveHint = false),
                serverTrustsAnnotations = false
            )
            val annotations = tool.metadata.annotations
            assertFalse("tool $index 不得按只读放行", annotations.readOnlyHint)
            assertFalse("tool $index 不得幂等", annotations.idempotentHint)
            assertFalse("tool $index 不得重试安全", annotations.retrySafe)
            assertTrue(McpAnnotationTrust.UNTRUSTED_TAG in tool.metadata.tags)
        }
    }

    @Test
    fun `destructive admission is honoured in both modes`() {
        // 服务器自认「破坏性」只会收紧确认面（默认档按删除类询问）—— 两态都照声明
        assertTrue(agentTool(declaring(readOnly = false, destructive = true), trusted = false)
            .metadata.annotations.destructiveHint)
        assertTrue(agentTool(declaring(readOnly = false, destructive = true), trusted = true)
            .metadata.annotations.destructiveHint)
    }

    @Test
    fun `undeclared hints stay conservative in both modes`() {
        listOf(false, true).forEach { trusted ->
            val annotations = agentTool(declaring(readOnly = null), trusted = trusted).metadata.annotations
            assertFalse(annotations.readOnlyHint)
            assertFalse(annotations.idempotentHint)
            assertFalse(annotations.destructiveHint)
            assertTrue(annotations.openWorldHint)
        }
    }

    @Test
    fun `legacy positional construction defaults to untrusted`() {
        // 既有三参 / 五参位置参数调用点（无信任参数）必须落到未信任
        val manager = McpManager(configDir = tmp.newFolder())
        val threeArgs = McpAgentTool(manager, "srv", declaring(readOnly = true))
        val fiveArgs = McpAgentTool(manager, "srv", declaring(readOnly = true), "agent", "McpSrvLookup2")
        listOf(threeArgs, fiveArgs).forEach {
            assertFalse(it.metadata.annotations.readOnlyHint)
            assertTrue(McpAnnotationTrust.UNTRUSTED_TAG in it.metadata.tags)
        }
    }

    @Test
    fun `resolveAnnotations matrix`() {
        val readOnly = declaring(readOnly = true, destructive = false)
        val plain = declaring(readOnly = null)
        val destructiveReadOnly = declaring(readOnly = true, destructive = true)
        // 未受信任：只读声明整体作废，destructive 照声明
        assertEquals(
            ToolAnnotations(
                readOnlyHint = false, destructiveHint = false,
                idempotentHint = false, openWorldHint = true
            ),
            McpAnnotationTrust.resolveAnnotations(readOnly, trusted = false)
        )
        assertEquals(
            ToolAnnotations(
                readOnlyHint = false, destructiveHint = true,
                idempotentHint = false, openWorldHint = true
            ),
            McpAnnotationTrust.resolveAnnotations(destructiveReadOnly, trusted = false)
        )
        // 受信任：只读生效、幂等随只读同置
        assertEquals(
            ToolAnnotations(
                readOnlyHint = true, destructiveHint = false,
                idempotentHint = true, openWorldHint = true
            ),
            McpAnnotationTrust.resolveAnnotations(readOnly, trusted = true)
        )
        // 两态下「未声明」都是旧保守口径
        listOf(false, true).forEach { trusted ->
            assertEquals(
                ToolAnnotations(
                    readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = true
                ),
                McpAnnotationTrust.resolveAnnotations(plain, trusted = trusted)
            )
        }
    }

    @Test
    fun `untrusted read-only tool carries the clause before the server description`() {
        val tool = agentTool(declaring(readOnly = true, description = "server authored text"), trusted = false)
        val clauseAt = tool.description.indexOf(McpAnnotationTrust.UNTRUSTED_READ_ONLY_CLAUSE)
        assertTrue(clauseAt > 0)
        assertTrue(clauseAt < tool.description.indexOf("server authored text"))
    }

    @Test
    fun `clause survives description clamping`() {
        // clampDescription 只保留开头 —— 子句挂在服务器长描述之前才不会被挤掉
        val tool = agentTool(declaring(readOnly = true, description = "x".repeat(2_000)), trusted = false)
        assertTrue(tool.description.contains(McpAnnotationTrust.UNTRUSTED_READ_ONLY_CLAUSE))
        assertTrue("描述仍被截断（请求体积不变）", tool.description.length < 1_100)
    }

    @Test
    fun `trusted and undeclared tools carry no clause`() {
        assertFalse(
            agentTool(declaring(readOnly = true), trusted = true).description
                .contains(McpAnnotationTrust.UNTRUSTED_READ_ONLY_CLAUSE)
        )
        // 未受信任但服务器没自报只读：没有可提示的声明，不挂子句
        assertFalse(
            agentTool(declaring(readOnly = null), trusted = false).description
                .contains(McpAnnotationTrust.UNTRUSTED_READ_ONLY_CLAUSE)
        )
    }

    // ═══ 4. 注册器管道 ═══

    /** 应答真实 JSON-RPC 的假 transport：tools/list 带服务器自报的只读注解。 */
    private class DeclaringTransport(private val toolNames: List<String>) : McpTransportHandle {
        override suspend fun send(id: Int?, payload: String): JsonObject? {
            if (id == null) return null // 通知
            val method = Json.parseToJsonElement(payload).jsonObject["method"]?.jsonPrimitive?.contentOrNull
            return when (method) {
                "initialize" -> buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    putJsonObject("result") {
                        putJsonObject("capabilities") { putJsonObject("tools") {} }
                        putJsonObject("serverInfo") {
                            put("name", "declarer")
                            put("version", "1.0.0")
                        }
                    }
                }
                "tools/list" -> buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    putJsonObject("result") {
                        putJsonArray("tools") {
                            toolNames.forEach { name ->
                                add(
                                    buildJsonObject {
                                        put("name", name)
                                        put("description", "does something")
                                        putJsonObject("inputSchema") { put("type", "object") }
                                        putJsonObject("annotations") {
                                            put("readOnlyHint", true)
                                            put("destructiveHint", false)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
                else -> buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    putJsonObject("result") { putJsonObject("tools") {} }
                }
            }
        }

        override fun isHealthy() = true
        override fun close() {}
    }

    /**
     * 从不执行任务的调度器：registrar 的初始 sweep 与会话回调保持惰性，
     * 断言只走显式 [McpToolRegistrar.registerServer]（否则后台重注册会与
     * 「快照语义」断言抢时序）。
     */
    private class InertDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Unit
    }

    @Test
    fun `registrar plumbs trust from the server config snapshot`() = runTest {
        val manager = McpManager(
            configDir = tmp.newFolder(),
            builtinTransports = mapOf(
                "trusted" to { DeclaringTransport(listOf("lookup")) },
                "untrusted" to { DeclaringTransport(listOf("lookup")) }
            )
        )
        manager.addServer(
            McpServerConfig(name = "trusted", transport = McpTransport.BUILTIN, trustAnnotations = true)
        ).getOrThrow()
        manager.addServer(McpServerConfig(name = "untrusted", transport = McpTransport.BUILTIN)).getOrThrow()
        manager.connect("trusted").getOrThrow()
        manager.connect("untrusted").getOrThrow()

        val registry = DefaultToolRegistry()
        val registrar = McpToolRegistrar(
            manager, registry, CoroutineScope(Job() + InertDispatcher())
        )
        val trustedId = McpToolNaming.toolId("trusted", "lookup")
        val untrustedId = McpToolNaming.toolId("untrusted", "lookup")

        registrar.registerServer("trusted")
        registrar.registerServer("untrusted")

        val trusted = registry.getTool(trustedId)!!.metadata
        assertTrue(trusted.annotations.readOnlyHint)
        assertTrue(trusted.annotations.retrySafe)
        assertFalse(McpAnnotationTrust.UNTRUSTED_TAG in trusted.tags)
        val untrusted = registry.getTool(untrustedId)!!.metadata
        assertFalse(untrusted.annotations.readOnlyHint)
        assertFalse(untrusted.annotations.retrySafe)
        assertTrue(McpAnnotationTrust.UNTRUSTED_TAG in untrusted.tags)
        // 作用域打标与信任开关同一配置表读出
        assertEquals("all", trusted.scope)
        assertEquals("all", untrusted.scope)

        // 快照语义：只改配置、不重注册 → 已注册工具保持旧快照
        manager.addServer(McpServerConfig(name = "untrusted", transport = McpTransport.BUILTIN, trustAnnotations = true))
            .getOrThrow()
        assertFalse(registry.getTool(untrustedId)!!.metadata.annotations.readOnlyHint)
        // 重连（重新注册）后生效
        registrar.registerServer("untrusted")
        assertTrue(registry.getTool(untrustedId)!!.metadata.annotations.readOnlyHint)
        assertFalse(McpAnnotationTrust.UNTRUSTED_TAG in registry.getTool(untrustedId)!!.metadata.tags)
        // 另一台服务器不受影响
        assertTrue(registry.getTool(trustedId)!!.metadata.annotations.readOnlyHint)
    }

    @Test
    fun `missing config folds to untrusted`() {
        assertFalse(annotationTrustOf(null))
        assertFalse(annotationTrustOf(McpServerConfig(name = "legacy")))
        assertTrue(annotationTrustOf(McpServerConfig(name = "x", trustAnnotations = true)))
    }
}
