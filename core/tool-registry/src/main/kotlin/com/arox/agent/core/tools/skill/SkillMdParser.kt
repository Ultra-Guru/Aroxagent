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

    /** agentskills.io 规范：`name` 最多 64 个字符。 */
    const val MAX_NAME_LENGTH = 64

    /** agentskills.io 规范：`description` 最多 1024 个字符。 */
    const val MAX_DESCRIPTION_LENGTH = 1024

    /** 规范的 name 形态：小写字母数字，连字符只出现在中间且不连续。 */
    private val RX_STANDARD_NAME = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; prettyPrint = false }

    /**
     * 解析 SKILL.md 文本。
     *
     * @param directoryName 所在目录名（随包释放时传入）：frontmatter 缺 `name` 时用它做
     *   name，有 `name` 时两者必须一致（规范要求）；null = 没有目录上下文，只做格式校验
     * @throws Invalid frontmatter 缺失、`name` 不合规范、`description` 缺失或超长、正文为空
     */
    fun parse(markdown: String, directoryName: String?): Parsed {
        val (frontmatter, body) = split(markdown)
        val declaredName = frontmatter["name"]?.trim().orEmpty()
        val rawName = declaredName.ifBlank {
            directoryName ?: throw Invalid("SKILL.md 缺少 name（且没有目录名可用）")
        }
        validateName(rawName)
        if (declaredName.isNotBlank() && directoryName != null && declaredName != directoryName) {
            throw Invalid("SKILL.md 的 name（$declaredName）必须与所在目录名（$directoryName）一致")
        }
        val id = SkillNaming.canonicalId(rawName)
        if (!SkillNaming.isSafeId(id)) throw Invalid("Skill 名不合法：$rawName（只允许字母数字与连字符）")
        val description = frontmatter["description"]?.trim().orEmpty().ifEmpty {
            throw Invalid("SKILL.md 的 frontmatter 缺少 description")
        }
        if (description.length > MAX_DESCRIPTION_LENGTH) {
            throw Invalid("SKILL.md 的 description 超长（${description.length} 字符，上限 $MAX_DESCRIPTION_LENGTH）")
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

    /** 是否符合标准格式（不抛异常形态；无目录上下文，只做格式校验）。 */
    fun isValid(markdown: String): Boolean = runCatching { parse(markdown, null).manifest.id }.isSuccess

    /**
     * 标准目录名 = 规范里的 name 规则：1–64 个字符，小写字母与数字，连字符只能
     * 出现在中间且不连续（`android-development`）。
     */
    fun isStandardDirectoryName(name: String): Boolean =
        name.length <= MAX_NAME_LENGTH && RX_STANDARD_NAME.matches(name)

    private fun validateName(name: String) {
        if (name.length > MAX_NAME_LENGTH) {
            throw Invalid("Skill 名过长（${name.length} 字符，上限 $MAX_NAME_LENGTH）：$name")
        }
        if (!RX_STANDARD_NAME.matches(name)) {
            throw Invalid("Skill 名不合法：$name（小写字母、数字与单个连字符，如 android-development）")
        }
    }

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
