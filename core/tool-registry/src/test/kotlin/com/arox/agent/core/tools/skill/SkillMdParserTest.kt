package com.arox.agent.core.tools.skill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SkillMdParser] —— Agent Skills 开放标准的 SKILL.md → apex-skill-v1 清单。JUnit4，无 mock。
 */
class SkillMdParserTest {

    private val sample = """
        ---
        name: android-development
        description: Android 开发纪律：Gradle、Compose、adb 与 PRoot 环境约束。
        license: Apache-2.0
        version: 1.2.0
        ---
        # Android 开发

        先跑 ./gradlew testDebugUnitTest。
    """.trimIndent()

    @Test
    fun `parses frontmatter and body into a manifest`() {
        val parsed = SkillMdParser.parse(sample, "android-development")

        val m = parsed.manifest
        assertEquals("apex-skill-v1", m.schema)
        assertEquals("AndroidDevelopment", m.id)
        assertEquals("android-development", m.name)
        assertEquals("1.2.0", m.version)
        assertEquals("Apache-2.0", m.license)
        assertEquals("Android 开发纪律：Gradle、Compose、adb 与 PRoot 环境约束。", m.description)
        assertEquals("# Android 开发\n\n先跑 ./gradlew testDebugUnitTest。", m.promptInjection)
        assertNotNull(parsed.manifestJson)
        assertTrue(parsed.manifestJson.contains("AndroidDevelopment"))
    }

    @Test
    fun `missing name falls back to the directory name`() {
        val markdown = "---\ndescription: 只写描述。\n---\n正文。"

        val parsed = SkillMdParser.parse(markdown, "kotlin-coroutines")

        assertEquals("KotlinCoroutines", parsed.manifest.id)
    }

    @Test
    fun `frontmatter-less text is rejected`() {
        val failure = runCatching { SkillMdParser.parse("# 只有正文", "x") }.exceptionOrNull()

        assertTrue(failure is SkillMdParser.Invalid)
        assertTrue(failure!!.message!!.contains("frontmatter"))
        assertFalse(SkillMdParser.isValid("# 只有正文"))
    }

    @Test
    fun `unclosed frontmatter is rejected`() {
        val failure = runCatching { SkillMdParser.parse("---\nname: x\ndescription: y\n正文没有第二个分隔线", "x") }.exceptionOrNull()

        assertTrue(failure is SkillMdParser.Invalid)
        assertTrue(failure!!.message!!.contains("未闭合"))
    }

    @Test
    fun `missing description is rejected even with a name`() {
        val failure = runCatching { SkillMdParser.parse("---\nname: x\n---\n正文", "x") }.exceptionOrNull()

        assertTrue(failure is SkillMdParser.Invalid)
        assertTrue(failure!!.message!!.contains("description"))
    }

    @Test
    fun `blank body is rejected`() {
        val failure = runCatching { SkillMdParser.parse("---\nname: x\ndescription: y\n---\n   \n", "x") }.exceptionOrNull()

        assertTrue(failure is SkillMdParser.Invalid)
        assertTrue(failure!!.message!!.contains("正文为空"))
    }

    @Test
    fun `unsafe name is rejected`() {
        val failure = runCatching { SkillMdParser.parse("---\nname: ***\ndescription: y\n---\n正文", "***") }.exceptionOrNull()

        assertTrue(failure is SkillMdParser.Invalid)
        assertTrue(failure!!.message!!.contains("不合法"))
    }

    @Test
    fun `unknown frontmatter keys are ignored`() {
        val markdown = "---\nname: a\ndescription: y\nallowed-tools: Bash, Read\ncompatibility: git\nmetadata: x\n---\n正文"

        assertEquals("A", SkillMdParser.parse(markdown, "a").manifest.id)
    }

    @Test
    fun `quoted values are unquoted`() {
        val markdown = "---\nname: \"q\"\ndescription: 'quoted desc'\n---\n正文"

        val parsed = SkillMdParser.parse(markdown, "q")

        assertEquals("Q", parsed.manifest.id)
        assertEquals("quoted desc", parsed.manifest.description)
    }

    @Test
    fun `byte order mark and leading blank lines do not break parsing`() {
        val markdown = "\uFEFF\n\n---\nname: bom\ndescription: y\n---\n正文"

        assertEquals("Bom", SkillMdParser.parse(markdown, "bom").manifest.id)
    }

    @Test
    fun `directory name rule accepts kebab-case and rejects others`() {
        assertTrue(SkillMdParser.isStandardDirectoryName("android-development"))
        assertTrue(SkillMdParser.isStandardDirectoryName("a"))
        assertTrue(SkillMdParser.isStandardDirectoryName("skill2"))
        assertFalse(SkillMdParser.isStandardDirectoryName("Android Dev"))
        assertFalse(SkillMdParser.isStandardDirectoryName("-leading"))
        assertFalse(SkillMdParser.isStandardDirectoryName("trailing-"))
        assertFalse(SkillMdParser.isStandardDirectoryName("double--hyphen"))
        assertFalse(SkillMdParser.isStandardDirectoryName("Upper"))
        assertFalse(SkillMdParser.isStandardDirectoryName("含中文"))
        assertFalse(SkillMdParser.isStandardDirectoryName(""))
    }

    // ═══ agentskills.io 规范校验（2026-12）══════════════════════════

    private fun md(name: String, description: String = "描述", body: String = "正文") =
        "---\nname: $name\ndescription: $description\n---\n$body"

    private fun failureOf(block: () -> Unit): SkillMdParser.Invalid =
        runCatching(block).exceptionOrNull() as SkillMdParser.Invalid

    @Test
    fun `name length boundary is 64`() {
        val max = "a".repeat(SkillMdParser.MAX_NAME_LENGTH)
        assertEquals(SkillMdParser.MAX_NAME_LENGTH, max.length)
        assertNotNull(SkillMdParser.parse(md(max), max).manifest)
        val tooLong = max + "b"
        assertTrue(failureOf { SkillMdParser.parse(md(tooLong), tooLong) }.message!!.contains("过长"))
        assertFalse(SkillMdParser.isStandardDirectoryName(tooLong))
    }

    @Test
    fun `name must be lowercase kebab-case without leading trailing or doubled hyphens`() {
        listOf("Android", "-x", "x-", "a--b", "a b", "a_b", "a.b", "").forEach { bad ->
            assertTrue("'$bad' must be rejected", failureOf { SkillMdParser.parse(md(bad), bad) }.message!!.contains("不合法"))
        }
        assertNotNull(SkillMdParser.parse(md("a-b-c9"), "a-b-c9").manifest)
    }

    @Test
    fun `declared name must match the directory`() {
        val failure = failureOf { SkillMdParser.parse(md("android-development"), "other-dir") }

        assertTrue(failure.message!!, failure.message!!.contains("必须与所在目录名"))
        assertTrue(failure.message!!, failure.message!!.contains("一致"))
        assertTrue(failure.message!!, failure.message!!.contains("other-dir"))
        // 没有目录上下文时只做格式校验
        assertNotNull(SkillMdParser.parse(md("android-development"), null).manifest.id)
        assertTrue(SkillMdParser.isValid(md("android-development")))
    }

    @Test
    fun `description length boundary is 1024`() {
        val max = "描".repeat(SkillMdParser.MAX_DESCRIPTION_LENGTH)
        assertNotNull(SkillMdParser.parse(md("ok-name", description = max), "ok-name").manifest)
        val failure = failureOf { SkillMdParser.parse(md("ok-name", description = max + "x"), "ok-name") }
        assertTrue(failure.message!!.contains("超长"))
    }

    @Test
    fun `missing name without a directory is rejected`() {
        val failure = failureOf { SkillMdParser.parse("---\ndescription: d\n---\n正文", null) }

        assertTrue(failure.message!!.contains("缺少 name"))
        // 有目录名时回退到目录名（目录名也要合规）
        assertEquals("KotlinCoroutines", SkillMdParser.parse("---\ndescription: d\n---\n正文", "kotlin-coroutines").manifest.id)
        assertTrue(failureOf { SkillMdParser.parse("---\ndescription: d\n---\n正文", "Bad_Dir") }.message!!.contains("不合法"))
    }
}
