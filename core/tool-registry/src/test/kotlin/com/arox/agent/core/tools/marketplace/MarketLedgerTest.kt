package com.arox.agent.core.tools.marketplace

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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

    // ═══ 指纹口径标记 ═══

    @Test
    fun `record stamps the unified hash scheme and legacy files read as legacy`() {
        val ledger = ledger()
        val entry = ledger.record(MarketLedger.KIND_SKILL, "s", "manifest", "h", now = 1L)

        assertEquals(MarketLedger.HASH_SCHEME_UNIFIED, entry.hashScheme)
        assertEquals(
            MarketLedger.HASH_SCHEME_UNIFIED,
            ledger().find(MarketLedger.KIND_SKILL, "s")!!.hashScheme
        )

        // 首批账本文件没有 hashScheme 字段（Skill 指纹取安装原文）：缺字段按初版读入
        val file = File(tmp.root, "market/market.lock")
        file.writeText(
            """{"schema":"apex-market-lock-v1","entries":""" +
                """[{"key":"skill:s","kind":"skill","id":"s","source":"manifest","origin":"","version":"",""" +
                """"contentHash":"h","installedAt":1,"updatedAt":1,"reinstallCount":0}]}"""
        )
        assertEquals(
            MarketLedger.HASH_SCHEME_LEGACY,
            MarketLedger(file).find(MarketLedger.KIND_SKILL, "s")!!.hashScheme
        )
    }

    @Test
    fun `reinstall upgrades a legacy entry to the unified hash scheme`() {
        val ledger = ledger()
        ledger.record(
            MarketLedger.KIND_SKILL, "s", "manifest", "raw-hash", now = 1L,
            hashScheme = MarketLedger.HASH_SCHEME_LEGACY
        )

        val upgraded = ledger.record(MarketLedger.KIND_SKILL, "s", "manifest", "unified-hash", now = 2L)

        assertEquals(MarketLedger.HASH_SCHEME_UNIFIED, upgraded.hashScheme)
        assertEquals("首次安装时刻保留", 1L, upgraded.installedAt)
        assertEquals(1, upgraded.reinstallCount)
    }

    // ═══ 对账安全网 ═══

    @Test
    fun `reconcile removes orphaned entries and keeps installed ones`() {
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "kept", "manifest", "h", now = 1L)
        ledger.record(MarketLedger.KIND_SKILL, "gone", "manifest", "h", now = 1L)
        ledger.record(MarketLedger.KIND_MCP, "mcp-kept", "manual", "h", now = 1L)
        ledger.record(MarketLedger.KIND_CONNECTOR, "connector-gone", "manual", "h", now = 1L)

        val orphans = ledger.reconcile { _, id -> id == "kept" || id == "mcp-kept" }

        assertEquals(
            listOf("connector:connector-gone", "skill:gone"),
            orphans.map { it.key }
        )
        assertEquals(
            listOf("mcp:mcp-kept", "skill:kept"),
            ledger().entries().map { it.key }
        )
    }

    @Test
    fun `reconcile on an empty ledger is a no-op`() {
        assertTrue(ledger().reconcile { _, _ -> false }.isEmpty())
        assertFalse("空账本不得凭空落盘", File(tmp.root, "market/market.lock").exists())
    }

    @Test
    fun `reconcile does not touch the file when nothing is orphaned`() {
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "s", "manifest", "h", now = 1L)
        val before = File(tmp.root, "market/market.lock").readText()

        assertTrue(ledger.reconcile { _, _ -> true }.isEmpty())
        assertEquals(before, File(tmp.root, "market/market.lock").readText())
    }

    @Test
    fun `reconcile aborts without writing when a predicate throws`() {
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "s", "manifest", "h", now = 1L)
        ledger.record(MarketLedger.KIND_SKILL, "t", "manifest", "h", now = 1L)
        val before = File(tmp.root, "market/market.lock").readText()
        var judged = 0
        // s 先被判为「未安装」（孤儿候选），t 的谓词抛异常：必须整次作废，而不是删掉 s 就落盘
        val probe: (String, String) -> Boolean = { _, id ->
            judged += 1
            if (id == "t") throw IllegalStateException("registry unavailable") else false
        }

        try {
            ledger.reconcile(probe)
            fail("谓词抛异常时对账必须作废")
        } catch (e: IllegalStateException) {
            assertEquals("registry unavailable", e.message)
        }

        assertEquals(2, judged)
        assertEquals(before, File(tmp.root, "market/market.lock").readText())
    }
}
