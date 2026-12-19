package com.arox.agent.core.tools.marketplace

import com.arox.agent.core.tools.skill.SkillManifest
import kotlinx.serialization.json.Json

/**
 * # MarketContentHash —— 制品内容指纹的唯一口径
 *
 * 市场账本（[MarketLedger]）的「装完之后内容有没有被改过」依赖两处算同一个摘要：
 * 安装入账（app 层 MarketInstallManager）与已装清单校验（[MarketLedgerSync]）。
 * 两处都只许调用本对象 —— 口径写在别处，两侧迟早各算各的，账本随之满屏误报
 * 「内容已改动」。
 *
 * ## 口径
 * - **Skill**：注册表内 manifest 的规范编码文本。不用安装原文 —— 注册表落盘的是
 *   解码后重新编码的结果（id 归一、prettyPrint），安装原文在注册表侧取不回来，
 *   拿原文做指纹必然条条漂移；规范文本从注册表现状即可复算，重启重载后依然一致。
 * - **MCP**：`name|url|transport` 稳定字段。
 * - **连接器**：`id|type|endpoint` 稳定字段。
 *
 * 摘要只用于比对，不验证来源可信度。
 */
object MarketContentHash {

    /** 与 SkillRegistry 落盘同款的规范编码（prettyPrint）。 */
    private val json = Json { prettyPrint = true }

    /** Skill：注册表内 manifest 的规范文本摘要。 */
    fun skill(manifest: SkillManifest): String =
        MarketLedger.sha256(json.encodeToString(SkillManifest.serializer(), manifest))

    /** MCP：`name|url|transport`。 */
    fun mcp(name: String, url: String, transport: String): String =
        MarketLedger.sha256("$name|$url|$transport")

    /** 连接器：`id|type|endpoint`。 */
    fun connector(id: String, type: String, endpoint: String): String =
        MarketLedger.sha256("$id|$type|$endpoint")
}
