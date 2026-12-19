package com.arox.agent.core.tools.marketplace

import com.arox.agent.core.tools.connector.ConnectorDef
import com.arox.agent.core.tools.mcp.McpServerConfig
import com.arox.agent.core.tools.skill.SkillManifest
import kotlinx.coroutines.CancellationException

/**
 * # MarketLedgerSync —— 账本同步漏斗（每种制品一条）
 *
 * 注册表是事实源，账本（[MarketLedger]）只是共同索引；本类是两者之间唯一的接线口，
 * 市场页的安装入账 / 删除出账 / 对账 / 已装清单都走它，账本调用不散落到调用点：
 *
 * - **安装入账**（[installMcp] / [reinstallMcp] / [installConnector] / [recordSkillInstall]）：
 *   注册表写入成功才记账；注册表返回 failure 或抛异常时账本绝不多出条目。
 * - **卸载同步**：先调注册表移除，成功之后才删账本条目。注册表移除失败（返回
 *   false 或抛异常）时条目保留 —— 账本里「有」而注册表里「没有」只是暂时的，
 *   交给对账收尾；反过来「注册表里有、账本里没有」才是真的丢单。
 * - **对账安全网**：[reconcile] 按三张注册表的现状清掉孤儿条目（卸载走了市场之外
 *   的路径 —— 扩展 / 插件管理器、Agent 工具、文件被直接删掉）。
 * - **已装清单投影**：以注册表为准逐个查账本，算出来源 / 安装时刻 / 是否漂移；
 *   账本里多出来的条目（注册表已无）不会出现在投影里。
 *
 * 注册表依赖经 [Ports] 注入：宿主接真注册表，测试手写 fake（仓库无 mock 框架）。
 * 纯 JVM：不碰 Android，日志经 [log] 回调外送，入账时刻经 [now] 注入（测试用假钟）。
 */
class MarketLedgerSync(
    private val ledger: MarketLedger,
    private val ports: Ports,
    /** 留痕出口（异常折叠为消息，不向上抛）；缺省静默。 */
    private val log: (String) -> Unit = {},
    /** 入账时刻（epoch ms）；测试注入假钟，不依赖墙钟。 */
    private val now: () -> Long = System::currentTimeMillis
) {

    /** 三张注册表的端口（SkillRegistry / McpManager / ConnectorRegistry 的最小切面）。 */
    interface Ports {
        /** 注册表卸载；false 或抛异常 = 未移除。 */
        fun uninstallSkill(id: String): Boolean

        /** 注册表删除；无返回值，正常返回即视为移除成功。 */
        suspend fun removeMcpServer(name: String)

        fun removeConnector(id: String): Boolean

        fun isSkillInstalled(id: String): Boolean

        fun isMcpInstalled(name: String): Boolean

        fun isConnectorInstalled(id: String): Boolean
    }

    /**
     * 一条已装制品的账本投影。
     *
     * @param drift 当前指纹与入账指纹不一致。初版口径（Skill 取安装原文）的条目
     *   无法从注册表复算，恒为 false。
     */
    data class InstallInfo(
        val key: String,
        val source: String,
        val installedAt: Long,
        val drift: Boolean
    )

    // ═══ 安装入账漏斗：注册表写入成功才入账 ═══

    /**
     * MCP 安装漏斗：[add] 写注册表，**成功才入账**（来源 / 坐标 / 版本 / 内容指纹）。
     * 注册表返回 failure 或抛异常（含取消）时账本绝不多出条目 —— 入账只发生在
     * [add] 的成功分支里。结果原样透传，成功文案由调用方拼。
     *
     * @param source 来源（[MarketLedger] 的 SOURCE_ 词表）；[origin] 来源坐标（目录条目 / 仓库）。
     */
    suspend fun <T> installMcp(
        config: McpServerConfig,
        source: String,
        origin: String = "",
        version: String = "",
        add: suspend () -> Result<T>
    ): Result<T> = add().onSuccess {
        ledger.record(
            kind = MarketLedger.KIND_MCP,
            id = config.name,
            source = source,
            contentHash = MarketContentHash.mcp(config.name, config.url, config.transport.name),
            origin = origin,
            version = version,
            now = now()
        )
    }

    /**
     * MCP 覆盖安装（市场内「编辑」保存）：用户在市场里自己改的配置同样入账，否则
     * 漂移徽标会把自己刚保存的编辑误报成「内容已改动」。沿用既有条目的来源 /
     * 坐标 / 版本 —— 编辑不是新来源；没有账本条目（非市场装的）按 [fallbackSource] 入账。
     */
    suspend fun <T> reinstallMcp(
        config: McpServerConfig,
        fallbackSource: String = MarketLedger.SOURCE_MANUAL,
        add: suspend () -> Result<T>
    ): Result<T> {
        val previous = ledger.find(MarketLedger.KIND_MCP, config.name)
        return installMcp(
            config,
            source = previous?.source ?: fallbackSource,
            origin = previous?.origin.orEmpty(),
            version = previous?.version.orEmpty(),
            add = add
        )
    }

    /** 连接器安装漏斗：同 [installMcp]（注册表非挂起）；写入成功才入账，失败绝不多出条目。 */
    fun <T> installConnector(
        def: ConnectorDef,
        source: String,
        add: () -> Result<T>
    ): Result<T> = add().onSuccess {
        ledger.record(
            kind = MarketLedger.KIND_CONNECTOR,
            id = def.id,
            source = source,
            contentHash = MarketContentHash.connector(def.id, def.type, def.endpoint),
            now = now()
        )
    }

    /**
     * Skill 安装入账：注册表安装成功、拿到注册表内的 manifest 之后才调用（安装失败
     * 拿不到 manifest，走不到这里）。指纹 = manifest 规范文本。
     */
    fun recordSkillInstall(manifest: SkillManifest, source: String) {
        ledger.record(
            kind = MarketLedger.KIND_SKILL,
            id = manifest.id,
            source = source,
            contentHash = MarketContentHash.skill(manifest),
            version = manifest.version,
            now = now()
        )
    }

    // ═══ 卸载同步漏斗 ═══

    /** Skill 卸载：注册表移除成功才删账本条目；返回注册表是否移除。 */
    fun uninstallSkill(id: String): Boolean =
        syncRemoval(MarketLedger.KIND_SKILL, id, "技能") { ports.uninstallSkill(id) }

    /** 连接器删除：注册表移除成功才删账本条目；返回注册表是否移除。 */
    fun removeConnector(id: String): Boolean =
        syncRemoval(MarketLedger.KIND_CONNECTOR, id, "连接器") { ports.removeConnector(id) }

    /** MCP 删除：注册表移除成功才删账本条目。 */
    suspend fun removeMcpServer(name: String) {
        suspendRemoval(MarketLedger.KIND_MCP, name, "MCP") { ports.removeMcpServer(name) }
    }

    /** 同步注册表的删除漏斗：注册表移除成功才删账本条目。 */
    private fun syncRemoval(kind: String, id: String, label: String, remove: () -> Boolean): Boolean {
        val removed = try {
            remove()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("$label 移除失败，账本条目保留：$id（${e.message}）")
            false
        }
        if (removed) ledger.remove(kind, id)
        return removed
    }

    /** 挂起注册表的删除漏斗：取消照常上抛（不吞取消），其余异常折叠后保留条目。 */
    private suspend fun suspendRemoval(
        kind: String,
        id: String,
        label: String,
        remove: suspend () -> Unit
    ) {
        try {
            remove()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("$label 移除失败，账本条目保留：$id（${e.message}）")
            return
        }
        ledger.remove(kind, id)
    }

    // ═══ 对账安全网 ═══

    /**
     * 对账：移除三张注册表里都已不存在的账本条目。谓词抛异常时整次对账作废
     * （[MarketLedger.reconcile] 不写盘）；调用方自行兜异常并留痕。
     *
     * @return 被移除的孤儿条目。
     */
    fun reconcile(): List<MarketLedger.Entry> = ledger.reconcile { kind, id ->
        when (kind) {
            MarketLedger.KIND_SKILL -> ports.isSkillInstalled(id)
            MarketLedger.KIND_MCP -> ports.isMcpInstalled(id)
            MarketLedger.KIND_CONNECTOR -> ports.isConnectorInstalled(id)
            // 不认识的类型一律保留 —— 不懂的类型不删
            else -> true
        }
    }

    // ═══ 已装清单投影（来源 / 安装时刻 / 漂移）═══

    /** 已装技能：`id → 账本投影`；没有账本条目的技能不出现在结果里。 */
    fun skillInfos(installed: List<SkillManifest>): Map<String, InstallInfo> = project(
        MarketLedger.KIND_SKILL, installed, { manifest: SkillManifest -> manifest.id },
        { manifest: SkillManifest -> MarketContentHash.skill(manifest) }
    )

    /** 已配置 MCP：`name → 账本投影`；没有账本条目的服务器不出现在结果里。 */
    fun mcpInfos(configs: List<McpServerConfig>): Map<String, InstallInfo> = project(
        MarketLedger.KIND_MCP, configs, { config: McpServerConfig -> config.name },
        { config: McpServerConfig -> MarketContentHash.mcp(config.name, config.url, config.transport.name) }
    )

    /** 已有连接器：`id → 账本投影`；没有账本条目的连接器不出现在结果里。 */
    fun connectorInfos(defs: List<ConnectorDef>): Map<String, InstallInfo> = project(
        MarketLedger.KIND_CONNECTOR, defs, { def: ConnectorDef -> def.id },
        { def: ConnectorDef -> MarketContentHash.connector(def.id, def.type, def.endpoint) }
    )

    /**
     * 以注册表清单为准逐个查账本：指纹只在有条目时才现算（[hashOf] 惰性调用）。
     * 注册表里没有的账本条目不进投影 —— 已装清单绝不被账本「凭空多出一行」。
     */
    private fun <T> project(
        kind: String,
        items: List<T>,
        idOf: (T) -> String,
        hashOf: (T) -> String
    ): Map<String, InstallInfo> {
        val prefix = "$kind:"
        val entries = ledger.entries().associateBy { it.key }
        val out = LinkedHashMap<String, InstallInfo>()
        for (item in items) {
            val id = idOf(item)
            val entry = entries["$prefix$id"] ?: continue
            out[id] = InstallInfo(
                key = entry.key,
                source = entry.source,
                installedAt = entry.installedAt,
                drift = verifiable(entry) && !MarketLedger.matches(entry, hashOf(item))
            )
        }
        return out
    }

    /** 能否从注册表现状复算指纹：Skill 初版口径取安装原文，注册表侧取不回来；MCP / 连接器口径未变。 */
    private fun verifiable(entry: MarketLedger.Entry): Boolean =
        entry.kind != MarketLedger.KIND_SKILL ||
            entry.hashScheme >= MarketLedger.HASH_SCHEME_UNIFIED
}
