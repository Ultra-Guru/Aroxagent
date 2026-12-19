package com.arox.agent.core.tools.marketplace

import com.arox.agent.core.tools.mcp.McpTransport
import com.arox.agent.core.tools.skill.SkillRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [MarketContentHash] 内容指纹口径：Skill 取注册表内 manifest 的规范文本，重启重载后
 * 可复算；MCP / 连接器保持首批账本的稳定字段拼接（既有条目不因口径搬家而失效）。
 */
class MarketContentHashTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /**
     * 紧凑排版的安装原文：注册表落盘的是解码后重新编码的 prettyPrint 结果，
     * 与原文逐字节不同 —— 取原文做指纹，注册表侧永远复算不出来。
     */
    private val rawManifest =
        """{"schema":"apex-skill-v1","id":"web-scraper","name":"Web Scraper","version":"1.0.0","description":"Scrapes pages","author":"someone","promptInjection":"line one\nline two \"quoted\"","tags":["web","scrape"]}"""

    @Test
    fun `skill hash is reproducible after the registry reloads from disk`() {
        val dir = tmp.newFolder("skills")
        val installed = SkillRegistry(dir).install(rawManifest).getOrThrow()

        val recorded = MarketContentHash.skill(installed)

        // 模拟进程重启：注册表从磁盘重新加载落盘的 manifest
        val reloaded = SkillRegistry(dir).getInstalled().single().manifest
        assertEquals("重启重载后复算一致（已装清单不会误报漂移）", recorded, MarketContentHash.skill(reloaded))
    }

    @Test
    fun `skill hash differs from the raw install text and tracks content changes`() {
        val manifest = SkillRegistry(tmp.newFolder("skills")).install(rawManifest).getOrThrow()

        assertNotEquals(
            "注册表落盘的是规范编码，不是安装原文",
            MarketLedger.sha256(rawManifest),
            MarketContentHash.skill(manifest)
        )
        assertNotEquals(
            "内容变了指纹必须变",
            MarketContentHash.skill(manifest),
            MarketContentHash.skill(manifest.copy(description = "edited"))
        )
        assertEquals(
            "字段相等的对象指纹不变",
            MarketContentHash.skill(manifest),
            MarketContentHash.skill(manifest.copy())
        )
    }

    @Test
    fun `mcp and connector hashes keep the first slice rules`() {
        assertEquals(
            MarketLedger.sha256("github|https://api.github.local|HTTP"),
            MarketContentHash.mcp("github", "https://api.github.local", McpTransport.HTTP.name)
        )
        assertEquals(
            MarketLedger.sha256("fs||STDIO"),
            MarketContentHash.mcp("fs", "", McpTransport.STDIO.name)
        )
        assertEquals(
            MarketLedger.sha256("feishu|messaging|https://open.feishu.cn"),
            MarketContentHash.connector("feishu", "messaging", "https://open.feishu.cn")
        )
    }
}
