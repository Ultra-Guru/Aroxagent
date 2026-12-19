package com.arox.agent.core.tools.marketplace

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * # Market Ledger —— 市场安装账本（`market.lock`）
 *
 * 评审结论：市场此前不是一条供应链，而是一个下载入口。制品模型、来源、内容指纹、
 * 撤销都缺。本账本是这条供应链的第一块地基。
 *
 * ## 定位
 *
 * 一个追加式账本文件。每次市场安装成功后记一条：装了什么、从哪来、内容指纹是多少。
 * 它回答三个此前无法回答的问题：
 * - 现在装了哪些东西（跨 Skill / MCP / 连接器三种注册表）；
 * - 装完之后内容有没有被改动（指纹比对）；
 * - 重装时覆盖的是哪一版。
 *
 * ## 不做的事
 *
 * 不参与安装流程，不做依赖解析，不替代各注册表。注册表仍是各自的事实源；
 * 账本只是它们的共同索引。写入失败不阻断安装。
 *
 * ## 指纹
 *
 * [sha256] 对安装内容求摘要。口径集中在 [MarketContentHash]：安装入账与已装清单
 * 校验调用同一个函数，两侧不会各算各的。摘要只用于比对，不验证来源可信度。
 *
 * ## 文件纪律
 *
 * 原子写入：先写 `.tmp` 再改名；改名失败则直接写目标文件。坏档隔离：解析失败时
 * 把坏文件改成 `.corrupt` 后缀并从空账本起步，不让一个坏文件卡死整个市场。
 *
 * 线程模型：[synchronized] 串行化读写；调用方在 IO 线程上调用。
 */
class MarketLedger(private val file: File) {

    /** 一条安装记录。 */
    @Serializable
    data class Entry(
        /** 账本内唯一键：`类型:id`。 */
        val key: String,
        /** 制品类型：`skill` / `mcp` / `connector`。 */
        val kind: String,
        /** 制品 id：Skill 的 manifest id；MCP 与连接器各自配置的 name / id。 */
        val id: String,
        /** 来源：内置模板 / 魔搭 / ClawHub / GitHub / URL / 本地导入等。 */
        val source: String,
        /** 来源坐标：仓库、URL 或文件名；内置模板留空。 */
        val origin: String = "",
        /** 安装时的版本号（未知时留空）。 */
        val version: String = "",
        /** 安装内容的 SHA-256。 */
        val contentHash: String,
        /** 首次安装时刻（epoch ms）。 */
        val installedAt: Long,
        /** 最近一次安装或覆盖的时刻（epoch ms）。 */
        val updatedAt: Long,
        /** 同一来源同一内容被重复安装的次数（不含首次）。 */
        val reinstallCount: Int = 0,
        /**
         * 内容指纹口径：0 = 初版（Skill 取安装原文，注册表侧无法复算，不参与漂移判定）；
         * 1 = 统一口径（[MarketContentHash]）。旧文件缺此字段按 0 读入，重装后自动升级。
         */
        val hashScheme: Int = 0
    )

    /** 校验发现的一条漂移。 */
    data class Drift(val key: String, val expectedHash: String, val actualHash: String)

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }

    private val lock = Any()

    /** 读取全部条目（文件缺失或损坏时为空）。 */
    fun entries(): List<Entry> = synchronized(lock) { readUnlocked() }

    /** 按 `类型:id` 取条目。 */
    fun find(kind: String, id: String): Entry? = entries().firstOrNull { it.key == keyOf(kind, id) }

    /**
     * 记录一次成功安装。同一键重复记录时覆盖旧条目并累加重装次数。
     *
     * @return 写入后的条目；账本写盘失败时仍返回条目（内容已在内存中合并）。
     */
    fun record(
        kind: String,
        id: String,
        source: String,
        contentHash: String,
        origin: String = "",
        version: String = "",
        now: Long = System.currentTimeMillis(),
        hashScheme: Int = HASH_SCHEME_UNIFIED
    ): Entry = synchronized(lock) {
        val list = readUnlocked().toMutableList()
        val key = keyOf(kind, id)
        val previous = list.indexOfFirst { it.key == key }
        val old = if (previous >= 0) list[previous] else null
        val entry = Entry(
            key = key,
            kind = kind,
            id = id,
            source = source,
            origin = origin,
            version = version,
            contentHash = contentHash,
            installedAt = old?.installedAt ?: now,
            updatedAt = now,
            reinstallCount = if (old != null) old.reinstallCount + 1 else 0,
            hashScheme = hashScheme
        )
        if (previous >= 0) list[previous] = entry else list += entry
        list.sortBy { it.key }
        writeUnlocked(list)
        entry
    }

    /** 移除一条记录（卸载时调用，须经 [MarketLedgerSync] 漏斗：注册表移除成功才轮到这里）。 */
    fun remove(kind: String, id: String): Entry? = synchronized(lock) {
        val list = readUnlocked()
        val index = list.indexOfFirst { it.key == keyOf(kind, id) }
        if (index < 0) return null
        val removed = list[index]
        writeUnlocked(list.filterIndexed { i, _ -> i != index })
        removed
    }

    /**
     * 对账安全网：移除注册表里已经不存在的孤儿条目。
     *
     * 卸载走了市场之外的路径（扩展 / 插件管理器、Agent 工具、文件被直接删掉）时
     * 账本不会同步，本方法按 [isInstalled] 把这类条目清出去。谓词先判完全部条目
     * 再落盘：任一谓词抛异常则整次对账作废（不写盘、不删条目）。
     *
     * @param isInstalled `类型, id` 是否仍在注册表；调用方对不认识的类型应返回 true
     *   （不懂的类型不删）。
     * @return 被移除的孤儿条目（无孤儿时为空表，且不写盘）。
     */
    fun reconcile(isInstalled: (kind: String, id: String) -> Boolean): List<Entry> = synchronized(lock) {
        val list = readUnlocked()
        val (kept, orphans) = list.partition { isInstalled(it.kind, it.id) }
        if (orphans.isEmpty()) return@synchronized emptyList()
        writeUnlocked(kept)
        orphans
    }

    /**
     * 校验一组制品的当前内容指纹是否与账本一致。
     *
     * @param actual `类型:id` 到当前指纹的映射；不在其中的账本条目视为「未提供」，
     *   不参与比对（卸载检测属于注册表职责）。
     */
    fun verify(actual: Map<String, String>): List<Drift> = entries().mapNotNull { entry ->
        val current = actual[entry.key] ?: return@mapNotNull null
        if (matches(entry, current)) null
        else Drift(entry.key, entry.contentHash, current)
    }

    /** 账本条目数。 */
    fun size(): Int = entries().size

    // ── 内部 ─────────────────────────────────────────────────────────

    private fun keyOf(kind: String, id: String): String = "$kind:$id"

    private fun readUnlocked(): List<Entry> {
        if (!file.isFile) return emptyList()
        return runCatching { json.decodeFromString(LedgerFile.serializer(), file.readText()) }
            .getOrNull()?.entries
            ?: run {
                quarantine()
                emptyList()
            }
    }

    private fun writeUnlocked(entries: List<Entry>) {
        runCatching {
            file.parentFile?.mkdirs()
            // LedgerFile 的首参 schema 带默认值：跳过它必须具名传参（位置参数不能越过带
            // 默认值的首参），否则 entries 会被当成 schema 传入而编译失败。
            val body = json.encodeToString(LedgerFile.serializer(), LedgerFile(entries = entries))
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(body)
            if (!tmp.renameTo(file)) {
                file.writeText(body)
                tmp.delete()
            }
        }
    }

    private fun quarantine() {
        runCatching {
            file.renameTo(File(file.parentFile, file.name + ".corrupt"))
        }
    }

    @Serializable
    private data class LedgerFile(
        val schema: String = SCHEMA,
        val entries: List<Entry> = emptyList()
    )

    companion object {
        const val SCHEMA = "apex-market-lock-v1"

        const val KIND_SKILL = "skill"
        const val KIND_MCP = "mcp"
        const val KIND_CONNECTOR = "connector"

        // ── 来源（source 字段的闭合词表：MCP / 连接器入账与界面标签共用；
        // Skill 来源沿用首批字面量 manifest / zip）──

        /** 手动添加（MCP 添加对话框 / 连接器表单）。 */
        const val SOURCE_MANUAL = "manual"

        /** 社区通用 MCP 配置导入（粘贴 JSON / 本地 .json）。 */
        const val SOURCE_IMPORT = "import"

        /** App 随包精选 MCP 目录。 */
        const val SOURCE_CATALOG = "catalog"

        /** 官方 MCP 仓库（apex-mcp-hub）。 */
        const val SOURCE_HUB = "hub"

        /** mcp.so 社区目录。 */
        const val SOURCE_MCPSO = "mcpso"

        /** Operit 社区插件（GitHub 聚合）。 */
        const val SOURCE_OPERIT = "operit"

        /** MCP Registry 目录（官方 Registry / PulseMCP）。 */
        const val SOURCE_REGISTRY = "registry"

        /** GitHub 仓库探测（根 server.json / .mcp.json / src monorepo）。 */
        const val SOURCE_GITHUB = "github"

        /** 指纹口径：初版（Skill 取安装原文，注册表侧无法复算）。 */
        const val HASH_SCHEME_LEGACY = 0

        /** 指纹口径：统一口径（[MarketContentHash]，安装与校验同一函数）。 */
        const val HASH_SCHEME_UNIFIED = 1

        /** 指纹比对（[verify] 与已装清单投影共用口径）：忽略大小写。 */
        fun matches(entry: Entry, currentHash: String): Boolean =
            currentHash.equals(entry.contentHash, ignoreCase = true)

        /** SHA-256 十六进制摘要（小写）；输入为空时返回空串。 */
        fun sha256(content: String): String {
            if (content.isEmpty()) return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
