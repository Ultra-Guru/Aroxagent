package com.arox.agent.core.tools.marketplace

import com.arox.agent.core.tools.connector.ConnectorDef
import com.arox.agent.core.tools.mcp.McpServerConfig
import com.arox.agent.core.tools.mcp.McpTransport
import com.arox.agent.core.tools.skill.SkillManifest
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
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
 * [MarketLedgerSync] 账本同步漏斗：卸载出账顺序 / 对账安全网 / 已装清单的漂移投影。
 *
 * 注册表用手写 fake（仓库无 mock 框架纪律）：三张注册表各一个集合，删除结果可被
 * 脚本化为「成功 / 返回 false / 抛异常 / 取消」。账本落临时目录；挂起删除路径
 * 走 runTest（不依赖墙钟）。
 */
class MarketLedgerSyncTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 注册表删除的可脚本化结局。 */
    private enum class Outcome { OK, FAIL, THROW, CANCEL }

    /** 三张注册表的 fake：集合即「注册表现状」，删除按结局脚本演出。 */
    private class FakePorts : MarketLedgerSync.Ports {
        val skills = mutableSetOf<String>()
        val mcps = mutableSetOf<String>()
        val connectors = mutableSetOf<String>()
        var skillOutcome = Outcome.OK
        var mcpOutcome = Outcome.OK
        var connectorOutcome = Outcome.OK
        var mcpCalls = 0

        override fun uninstallSkill(id: String): Boolean = when (skillOutcome) {
            Outcome.OK -> skills.remove(id)
            Outcome.FAIL -> false
            Outcome.THROW -> throw IllegalStateException("registry locked")
            Outcome.CANCEL -> throw CancellationException("cancelled")
        }

        override suspend fun removeMcpServer(name: String) {
            mcpCalls += 1
            when (mcpOutcome) {
                Outcome.OK -> mcps.remove(name)
                Outcome.FAIL -> Unit
                Outcome.THROW -> throw IllegalStateException("save failed")
                Outcome.CANCEL -> throw CancellationException("cancelled")
            }
        }

        override fun removeConnector(id: String): Boolean = when (connectorOutcome) {
            Outcome.OK -> connectors.remove(id)
            Outcome.FAIL -> false
            Outcome.THROW -> throw IllegalStateException("disk full")
            Outcome.CANCEL -> throw CancellationException("cancelled")
        }

        override fun isSkillInstalled(id: String): Boolean = id in skills

        override fun isMcpInstalled(name: String): Boolean = name in mcps

        override fun isConnectorInstalled(id: String): Boolean = id in connectors
    }

    private val logs = mutableListOf<String>()

    private fun ledger(): MarketLedger = MarketLedger(File(tmp.root, "market/market.lock"))

    private fun sync(ports: FakePorts): MarketLedgerSync =
        MarketLedgerSync(ledger(), ports) { message -> logs += message }

    private fun manifest(id: String, description: String = "desc"): SkillManifest =
        SkillManifest(id = id, name = id, version = "1.0.0", description = description)

    // ═══ 卸载漏斗：注册表移除成功才删账本条目 ═══

    @Test
    fun `skill uninstall removes the ledger entry only after the registry removal succeeded`() {
        val ports = FakePorts().apply { skills += "WebScraper" }
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "WebScraper", "manifest", "h", now = 1L)
        ledger.record(MarketLedger.KIND_SKILL, "OtherSkill", "manifest", "h", now = 1L)

        assertTrue(sync(ports).uninstallSkill("WebScraper"))

        assertFalse("注册表已移除", ports.isSkillInstalled("WebScraper"))
        assertNull("注册表移除成功 → 账本条目删除", ledger.find(MarketLedger.KIND_SKILL, "WebScraper"))
        assertNotNull("其它条目不受影响", ledger.find(MarketLedger.KIND_SKILL, "OtherSkill"))
    }

    @Test
    fun `skill uninstall keeps the ledger entry when the registry removal fails`() {
        val ports = FakePorts().apply {
            skills += "WebScraper"
            skillOutcome = Outcome.FAIL
        }
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "WebScraper", "manifest", "h", now = 1L)

        assertFalse(sync(ports).uninstallSkill("WebScraper"))

        assertTrue(ports.isSkillInstalled("WebScraper"))
        assertNotNull("注册表未移除 → 账本条目保留", ledger.find(MarketLedger.KIND_SKILL, "WebScraper"))
    }

    @Test
    fun `skill uninstall keeps the ledger entry when the registry removal throws and logs why`() {
        val ports = FakePorts().apply {
            skills += "WebScraper"
            skillOutcome = Outcome.THROW
        }
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "WebScraper", "manifest", "h", now = 1L)

        assertFalse(sync(ports).uninstallSkill("WebScraper"))

        assertNotNull(ledger.find(MarketLedger.KIND_SKILL, "WebScraper"))
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("WebScraper"))
        assertTrue(logs.single().contains("registry locked"))
    }

    @Test
    fun `skill uninstall without a registry entry keeps the orphan for reconcile`() {
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "Ghost", "manifest", "h", now = 1L)

        assertFalse("注册表里本就没有 → 注册表未移除", sync(FakePorts()).uninstallSkill("Ghost"))

        assertNotNull("未成功即不删账本（孤儿交给对账收尾）", ledger.find(MarketLedger.KIND_SKILL, "Ghost"))
    }

    @Test
    fun `skill uninstall rethrows cancellation and keeps the ledger entry`() {
        val ports = FakePorts().apply {
            skills += "WebScraper"
            skillOutcome = Outcome.CANCEL
        }
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "WebScraper", "manifest", "h", now = 1L)

        try {
            sync(ports).uninstallSkill("WebScraper")
            fail("取消必须上抛，不得被吞")
        } catch (e: CancellationException) {
            // 预期：取消照常传播
        }

        assertNotNull(ledger.find(MarketLedger.KIND_SKILL, "WebScraper"))
    }

    @Test
    fun `mcp removal removes the ledger entry on success`() = runTest {
        val ports = FakePorts().apply { mcps += "github" }
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_MCP, "github", "manual", "h", now = 1L)

        sync(ports).removeMcpServer("github")

        assertEquals(1, ports.mcpCalls)
        assertFalse(ports.isMcpInstalled("github"))
        assertNull(ledger.find(MarketLedger.KIND_MCP, "github"))
    }

    @Test
    fun `mcp removal keeps the ledger entry when removal throws and logs why`() = runTest {
        val ports = FakePorts().apply {
            mcps += "github"
            mcpOutcome = Outcome.THROW
        }
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_MCP, "github", "manual", "h", now = 1L)

        sync(ports).removeMcpServer("github")

        assertNotNull(ledger.find(MarketLedger.KIND_MCP, "github"))
        assertEquals(1, logs.size)
        assertTrue(logs.single().contains("save failed"))
    }

    @Test
    fun `mcp removal propagates cancellation and keeps the ledger entry`() = runTest {
        val ports = FakePorts().apply {
            mcps += "github"
            mcpOutcome = Outcome.CANCEL
        }
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_MCP, "github", "manual", "h", now = 1L)

        try {
            sync(ports).removeMcpServer("github")
            fail("取消必须上抛，不得被吞")
        } catch (e: CancellationException) {
            // 预期：取消照常传播
        }

        assertNotNull(ledger.find(MarketLedger.KIND_MCP, "github"))
        assertTrue("取消不写留痕（不是失败）", logs.isEmpty())
    }

    @Test
    fun `connector removal removes the ledger entry on success and keeps it on failure`() {
        val removed = FakePorts().apply { connectors += "feishu" }
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_CONNECTOR, "feishu", "manual", "h", now = 1L)

        assertTrue(sync(removed).removeConnector("feishu"))
        assertNull(ledger.find(MarketLedger.KIND_CONNECTOR, "feishu"))

        val failing = FakePorts().apply {
            connectors += "notion"
            connectorOutcome = Outcome.THROW
        }
        ledger.record(MarketLedger.KIND_CONNECTOR, "notion", "manual", "h", now = 1L)

        assertFalse(sync(failing).removeConnector("notion"))
        assertNotNull(ledger.find(MarketLedger.KIND_CONNECTOR, "notion"))
    }

    // ═══ 对账安全网 ═══

    @Test
    fun `reconcile removes orphaned entries and keeps installed ones`() {
        val ports = FakePorts().apply {
            skills += "kept-skill"
            mcps += "kept-mcp"
        }
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "kept-skill", "manifest", "h", now = 1L)
        ledger.record(MarketLedger.KIND_SKILL, "orphan-skill", "manifest", "h", now = 1L)
        ledger.record(MarketLedger.KIND_MCP, "kept-mcp", "manual", "h", now = 1L)
        ledger.record(MarketLedger.KIND_CONNECTOR, "orphan-connector", "manual", "h", now = 1L)
        // 不认识的类型：不认识的类型不删
        ledger.record("plugin", "future-kind", "manual", "h", now = 1L)

        val orphans = sync(ports).reconcile()

        assertEquals(
            listOf("connector:orphan-connector", "skill:orphan-skill"),
            orphans.map { it.key }
        )
        assertEquals(
            listOf("mcp:kept-mcp", "plugin:future-kind", "skill:kept-skill"),
            ledger.entries().map { it.key }
        )
    }

    @Test
    fun `reconcile on an empty ledger returns nothing and creates no file`() {
        assertTrue(sync(FakePorts()).reconcile().isEmpty())
        assertTrue(ledger().entries().isEmpty())
        assertFalse(File(tmp.root, "market/market.lock").exists())
    }

    @Test
    fun `reconcile does not touch the file when every entry is still installed`() {
        val ports = FakePorts().apply { skills += "kept-skill" }
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "kept-skill", "manifest", "h", now = 1L)
        val before = File(tmp.root, "market/market.lock").readText()

        assertTrue(sync(ports).reconcile().isEmpty())
        assertEquals(before, File(tmp.root, "market/market.lock").readText())
    }

    // ═══ 已装清单投影：漂移判定 ═══

    @Test
    fun `skill info reports no drift when the content hash is unchanged`() {
        val ledger = ledger()
        val installed = manifest("WebScraper")
        ledger.record(
            MarketLedger.KIND_SKILL, installed.id, "manifest", MarketContentHash.skill(installed),
            version = installed.version, now = 1_000L
        )

        val info = sync(FakePorts()).skillInfos(listOf(installed)).getValue(installed.id)

        assertEquals("skill:WebScraper", info.key)
        assertEquals("manifest", info.source)
        assertEquals(1_000L, info.installedAt)
        assertFalse(info.drift)
    }

    @Test
    fun `skill info flags drift when the content changed after install`() {
        val ledger = ledger()
        ledger.record(
            MarketLedger.KIND_SKILL, "WebScraper", "manifest", MarketContentHash.skill(manifest("WebScraper")),
            now = 1_000L
        )

        val info = sync(FakePorts())
            .skillInfos(listOf(manifest("WebScraper", description = "edited after install")))
            .getValue("WebScraper")

        assertTrue(info.drift)
        assertEquals("来源与安装时刻照常展示", 1_000L, info.installedAt)
    }

    @Test
    fun `installed items without a ledger entry get no badge`() {
        val ledger = ledger()
        ledger.record(MarketLedger.KIND_SKILL, "OtherSkill", "manifest", "h", now = 1L)

        assertTrue(sync(FakePorts()).skillInfos(listOf(manifest("NoLedger"))).isEmpty())
        assertTrue(sync(FakePorts()).mcpInfos(listOf(McpServerConfig(name = "orphan"))).isEmpty())
        assertTrue(
            sync(FakePorts()).connectorInfos(listOf(ConnectorDef(id = "c", name = "c"))).isEmpty()
        )
    }

    @Test
    fun `ledger entries missing from the registry are not displayed`() {
        val ledger = ledger()
        val kept = manifest("Kept")
        ledger.record(MarketLedger.KIND_SKILL, "Kept", "manifest", MarketContentHash.skill(kept), now = 1L)
        ledger.record(MarketLedger.KIND_SKILL, "Ghost", "manifest", "h", now = 1L)

        val infos = sync(FakePorts()).skillInfos(listOf(kept))

        assertEquals(listOf("Kept"), infos.keys.toList())
        assertFalse(infos.getValue("Kept").drift)
    }

    @Test
    fun `legacy scheme skill entries never report drift`() {
        val ledger = ledger()
        val installed = manifest("WebScraper")
        // 初版口径：Skill 指纹取安装原文 —— 注册表侧无法复算
        ledger.record(
            MarketLedger.KIND_SKILL, "WebScraper", "manifest", "raw-install-text-hash",
            now = 1L, hashScheme = MarketLedger.HASH_SCHEME_LEGACY
        )

        val info = sync(FakePorts()).skillInfos(listOf(installed)).getValue("WebScraper")

        assertFalse("不可复算 → 不判漂移（宁可不提示，也不误报）", info.drift)
        assertEquals("manifest", info.source)
    }

    @Test
    fun `mcp info flags drift when the endpoint changed`() {
        val config = McpServerConfig(
            name = "github",
            url = "https://api.github.local",
            transport = McpTransport.HTTP
        )
        val ledger = ledger()
        ledger.record(
            MarketLedger.KIND_MCP, "github", "manual",
            MarketContentHash.mcp(config.name, config.url, config.transport.name),
            now = 1L
        )

        val ledgerSync = sync(FakePorts())
        assertFalse(ledgerSync.mcpInfos(listOf(config)).getValue("github").drift)
        assertTrue(
            ledgerSync.mcpInfos(listOf(config.copy(url = "https://evil.example"))).getValue("github").drift
        )
    }

    @Test
    fun `legacy scheme mcp entries stay verifiable because their rule never changed`() {
        val config = McpServerConfig(name = "github", url = "https://api.github.local")
        val ledger = ledger()
        ledger.record(
            MarketLedger.KIND_MCP, "github", "manual",
            MarketLedger.sha256("github|https://api.github.local|HTTP"),
            now = 1L, hashScheme = MarketLedger.HASH_SCHEME_LEGACY
        )

        val ledgerSync = sync(FakePorts())
        assertFalse(ledgerSync.mcpInfos(listOf(config)).getValue("github").drift)
        assertTrue(ledgerSync.mcpInfos(listOf(config.copy(url = "x"))).getValue("github").drift)
    }

    @Test
    fun `connector info flags drift when the endpoint changed`() {
        val def = ConnectorDef(
            id = "feishu", name = "Feishu", type = "messaging", endpoint = "https://open.feishu.cn/hook"
        )
        val ledger = ledger()
        ledger.record(
            MarketLedger.KIND_CONNECTOR, "feishu", "manual",
            MarketContentHash.connector(def.id, def.type, def.endpoint),
            now = 1L
        )

        val ledgerSync = sync(FakePorts())
        assertFalse(ledgerSync.connectorInfos(listOf(def)).getValue("feishu").drift)
        assertTrue(
            ledgerSync.connectorInfos(listOf(def.copy(endpoint = "https://evil.example"))).getValue("feishu").drift
        )
    }
}
