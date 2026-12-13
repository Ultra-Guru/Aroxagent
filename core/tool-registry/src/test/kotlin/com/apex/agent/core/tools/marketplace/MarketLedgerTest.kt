package com.apex.agent.core.tools.marketplace

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [MarketLedger] 安装账本：记录 / 覆盖 / 移除 / 漂移校验 / 持久化纪律。
 *
 * JUnit4 + 临时目录（仓库无 mock 框架纪律）；时间由 [MarketLedger.record] 的
 * `now` 参数注入，不读墙钟。
 */
class MarketLedgerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun ledger(): MarketLedger = MarketLedger(File(tmp.root, "market/market.lock"))

    @Test
    fun `missing file yields empty ledger`() {
        assertTrue(ledger().entries().isEmpty())
        assertNull(ledger().find(MarketLedger.KIND_SKILL, "coding_principles"))
    }

    @Test
    fun `record then reload round trips every field`() {
        val ledger = ledger()
        val hash = MarketLedger.sha256("manifest-text")

        val entry = ledger.record(
            kind = MarketLedger.KIND_SKILL,
            id = "web_scraper",
            source = "builtin",
            contentHash = hash,
            version = "1.0.0",
            now = 1_000L
        )

        val reloaded = ledger().find(MarketLedger.KIND_SKILL, "web_scraper")
        assertNotNull(reloaded)
        assertEquals(entry, reloaded)
        assertEquals("skill:web_scraper", reloaded!!.key)
        assertEquals(hash, reloaded.contentHash)
        assertEquals(1_000L, reloaded.installedAt)
        assertEquals(1_000L, reloaded.updatedAt)
        assertEquals(0, reloaded.reinstallCount)
    }

    @Test
    fun `re-recording same key overwrites and counts reinstalls`() {
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "s", "url", "h1", origin = "https://a", now = 1_000L)
        val second = ledger.record(MarketLedger.KIND_SKILL, "s", "url", "h2", origin = "https://b", now = 2_000L)

        val entries = ledger.entries()
        assertEquals("同键只保留一条", 1, entries.size)
        assertEquals(second, entries.single())
        assertEquals("首次安装时刻保留", 1_000L, second.installedAt)
        assertEquals(2_000L, second.updatedAt)
        assertEquals(1, second.reinstallCount)
        assertEquals("h2", second.contentHash)
        assertEquals("https://b", second.origin)
    }

    @Test
    fun `entries are sorted by key across kinds`() {
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_CONNECTOR, "z", "builtin", "h", now = 1L)
        ledger.record(MarketLedger.KIND_MCP, "m", "builtin", "h", now = 2L)
        ledger.record(MarketLedger.KIND_SKILL, "a", "builtin", "h", now = 4L)

        assertEquals(
            listOf("connector:z", "mcp:m", "skill:a"),
            ledger.entries().map { it.key }
        )
    }

    @Test
    fun `remove deletes only the targeted entry`() {
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_MCP, "m1", "github", "h", now = 1L)
        ledger.record(MarketLedger.KIND_MCP, "m2", "github", "h", now = 2L)

        val removed = ledger.remove(MarketLedger.KIND_MCP, "m1")

        assertNotNull(removed)
        assertEquals("m1", removed!!.id)
        assertEquals(listOf("mcp:m2"), ledger().entries().map { it.key })
        assertNull("重复移除返回 null", ledger.remove(MarketLedger.KIND_MCP, "m1"))
    }

    @Test
    fun `verify reports only entries whose hash differs`() {
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "same", "builtin", "aa", now = 1L)
        ledger.record(MarketLedger.KIND_SKILL, "changed", "builtin", "bb", now = 1L)
        ledger.record(MarketLedger.KIND_SKILL, "absent", "builtin", "cc", now = 1L)

        val drift = ledger.verify(
            mapOf(
                "skill:same" to "AA",
                "skill:changed" to "bb2",
                "skill:unknown" to "zz"
            )
        )

        assertEquals(1, drift.size)
        val single = drift.single()
        assertEquals("skill:changed", single.key)
        assertEquals("bb", single.expectedHash)
        assertEquals("bb2", single.actualHash)
    }

    @Test
    fun `corrupt file is quarantined and ledger restarts empty`() {
        val file = File(tmp.root, "market/market.lock")
        file.parentFile.mkdirs()
        file.writeText("{ this is not json")

        val ledger = MarketLedger(file)

        assertTrue(ledger.entries().isEmpty())
        assertTrue(File(tmp.root, "market/market.lock.corrupt").isFile)
        // 隔离后可正常写入
        ledger.record(MarketLedger.KIND_SKILL, "s", "builtin", "h", now = 1L)
        assertEquals(1, MarketLedger(file).size())
    }

    @Test
    fun `unknown fields in file are ignored on read`() {
        val file = File(tmp.root, "market/market.lock")
        file.parentFile.mkdirs()
        file.writeText(
            """{"schema":"apex-market-lock-v1","future":"x","entries":""" +
                """[{"key":"skill:s","kind":"skill","id":"s","source":"builtin","origin":"","version":"",""" +
                """"contentHash":"h","installedAt":1,"updatedAt":1,"reinstallCount":0,"extra":9}]}"""
        )

        val entry = MarketLedger(file).find(MarketLedger.KIND_SKILL, "s")

        assertNotNull(entry)
        assertEquals("h", entry!!.contentHash)
    }

    @Test
    fun `sha256 is stable and empty input yields empty string`() {
        assertEquals("", MarketLedger.sha256(""))
        assertEquals(64, MarketLedger.sha256("abc").length)
        // 同输入同摘要，不同输入不同摘要
        assertEquals(MarketLedger.sha256("abc"), MarketLedger.sha256("abc"))
        assertTrue(MarketLedger.sha256("abc") != MarketLedger.sha256("abd"))
    }
}
