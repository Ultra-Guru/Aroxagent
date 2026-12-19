package com.arox.agent.core.tools.skill

import kotlinx.serialization.json.Json

/**
 * # SkillMdParser —— Agent Skills 开放标准的 SKILL.md → 本仓技能清单
 *
 * 业界标准（agentskills.io 规范 / Anthropic Agent Skills / Google Android CLI 的
 * `android skills`）：一个 Skill 是**一个目录**，里面有 `SKILL.md`；文件以 YAML
 * frontmatter 开头，必填 `name` 与 `description`，正文是给 agent 的操作说明；
 * `license`、`allowed-tools`、`compatibility`、`metadata` 可选，未知键忽略。
 *
 * 本仓的技能清单是 `apex-skill-v1` JSON。本解析器把标准 SKILL.md 转成本仓清单，
 * 让随包与市场的技能直接采用开放格式：同一个文件既能在本仓加载，也能被
 * 其它 agent 读取。
 *
 * ## 渐进披露（规范的核心，不再全文注入）
 *
 * `description` 是启动时的摘要：只有 `name` 与 `description` 进系统提示词；正文在
 * 激活后由 `SkillActivate` 按需读取。内置技能同样遵守这条：随包释放时不自动激活。
 */
object SkillMdParser {

    /** 解析结果：[SkillManifest] 与其 JSON 文本（`installBundled` 的入参形态）。 */
    data class Parsed(val manifest: SkillManifest, val manifestJson: String)

    /** 结构不合规范（消息可直接展示给用户）。 */
    class Invalid(message: String) : Exception(message)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; prettyPrint = false }

    /**
     * 解析 SKILL.md 文本。
     *
     * @param directoryName 标准目录名；frontmatter 缺 `name` 时用它做 id
     * @throws Invalid frontmatter 缺失、`name` 不安全、`description` 缺失、正文为空
     */
    fun parse(markdown: String, directoryName: String): Parsed {
        val (frontmatter, body) = split(markdown)
        val rawName = frontmatter["name"]?.trim().orEmpty().ifBlank { directoryName }
        val id = SkillNaming.canonicalId(rawName)
        if (!SkillNaming.isSafeId(id)) throw Invalid("Skill 名不合法：$rawName（只允许字母数字与连字符）")
        val description = frontmatter["description"]?.trim().orEmpty().ifEmpty {
            throw Invalid("SKILL.md 的 frontmatter 缺少 description")
        }
        if (body.isBlank()) throw Invalid("SKILL.md 正文为空")
        val manifest = SkillManifest(
            id = id,
            // 展示名保留标准目录名的原样小写（与 frontmatter / 目录名一致）；
            // 只有清单 id 走 PascalCase 规范化（本仓 id 规则）。
            name = rawName,
            version = frontmatter["version"]?.trim().orEmpty().ifBlank { "1.0.0" },
            description = description,
            author = frontmatter["author"]?.trim().orEmpty(),
            license = frontmatter["license"]?.trim().orEmpty().ifBlank { "MIT" },
            promptInjection = body.trim()
        )
        return Parsed(manifest, json.encodeToString(SkillManifest.serializer(), manifest))
    }

    /** 是否符合标准格式（不抛异常形态）。 */
    fun isValid(markdown: String): Boolean = runCatching { parse(markdown, "unnamed").manifest.id }.isSuccess

    /** 标准目录名：小写字母数字与连字符。 */
    fun isStandardDirectoryName(name: String): Boolean = Regex("^[a-z0-9][a-z0-9-]*$").matches(name)

    // ── 内部 ─────────────────────────────────────────────────────────

    private fun split(markdown: String): Pair<Map<String, String>, String> {
        val text = markdown.removePrefix("\uFEFF").trimStart()
        if (!text.startsWith("---")) throw Invalid("SKILL.md 缺少 YAML frontmatter（文件须以 --- 开头）")
        val end = text.indexOf("\n---", 3)
        if (end < 0) throw Invalid("SKILL.md 的 frontmatter 未闭合（缺少第二个 ---）")
        val header = text.substring(3, end)
        val body = text.substring(end + 4)
        val map = LinkedHashMap<String, String>()
        header.lineSequence().forEach { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) return@forEach
            map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim().trim('"', '\'')
        }
        return map to body
    }
}
