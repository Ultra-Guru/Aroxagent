package com.arox.agent.mcp.builtin

import com.arox.agent.core.tools.mcp.McpTransport
import com.arox.agent.github.mcp.BuiltinGithubMcpServer
import com.arox.agent.github.mcp.OfficialGithubMcp
import com.arox.agent.mcp.builtin.fs.BuiltinFsMcpServer
import com.arox.agent.mcp.builtin.memory.BuiltinMemoryMcpServer
import com.arox.agent.mcp.builtin.thinking.BuiltinThinkingMcpServer
import com.arox.agent.marketplace.SearchMcpPreset
import com.arox.agent.search.mcp.BuiltinSearchMcpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MCP 注解信任开关在 app 层的数据出处回归锁（安全硬化）。
 *
 * MCP 规范明言工具注解是未受信任的提示：只有 McpServerConfig.trustAnnotations
 * 为 true 的服务器，其自报的只读声明才映射成工具注解（免确认 + 幂等重试）。
 * 信任只应来自两处：用户在市场编辑对话框显式打开，或 App 自带的进程内
 * BUILTIN 服务器（transport 的工具注解由应用自身代码声明，不是第三方）。
 *
 * 本套件钉死 app 层预置定义：五台内置服务器在数据里就是受信任的；App 预置
 * 的第三方服务器（官方远程 GitHub MCP、搜索 MCP 预设）保持未信任。
 *
 * 纯 JVM（JUnit4），与 app 模块既有 MCP 单测同构。
 */
class BuiltinMcpAnnotationTrustTest {

    @Test
    fun `five in-process builtin servers are trusted in data`() {
        val configs = listOf(
            BuiltinGithubMcpServer.config(),
            BuiltinSearchMcpServer.config(),
            BuiltinFsMcpServer.config(),
            BuiltinMemoryMcpServer.config(),
            BuiltinThinkingMcpServer.config()
        )
        assertEquals(listOf("github", "search", "fs", "memory", "thinking"), configs.map { it.name })
        configs.forEach { config ->
            assertEquals(config.name, McpTransport.BUILTIN, config.transport)
            assertTrue("${config.name} 是应用自身进程内实现，注解应受信任", config.trustAnnotations)
        }
    }

    @Test
    fun `app presets of third-party servers stay untrusted`() {
        // 官方远程 GitHub MCP 是 GitHub 托管的第三方端点（HTTP，非进程内）
        val official = OfficialGithubMcp.config()
        assertEquals(McpTransport.HTTP, official.transport)
        assertFalse("官方远程 MCP 是第三方服务器，默认不采信其注解", official.trustAnnotations)

        // 搜索 MCP 预设：沙箱内安装的第三方 pip / npm 包
        assertTrue(SearchMcpPreset.entries.isNotEmpty())
        SearchMcpPreset.entries.forEach { preset ->
            val config = preset.toConfig(enabled = true)
            assertEquals(McpTransport.STDIO, config.transport)
            assertFalse("${preset.serverName} 是第三方包，默认不采信其注解", config.trustAnnotations)
        }
    }
}
