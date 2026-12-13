package com.apex.agent.core.tools.skill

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
        val parsed = SkillMdParser.parse(sample, "unused")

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

        val parsed = SkillMdParser.parse(markdown, "KotlinCoroutines")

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

        assertEquals("A", SkillMdParser.parse(markdown, "dir").manifest.id)
    }

    @Test
    fun `quoted values are unquoted`() {
        val markdown = "---\nname: \"q\"\ndescription: 'quoted desc'\n---\n正文"

        val parsed = SkillMdParser.parse(markdown, "dir")

        assertEquals("Q", parsed.manifest.id)
        assertEquals("quoted desc", parsed.manifest.description)
    }

    @Test
    fun `byte order mark and leading blank lines do not break parsing`() {
        val markdown = "\uFEFF\n\n---\nname: bom\ndescription: y\n---\n正文"

        assertEquals("Bom", SkillMdParser.parse(markdown, "dir").manifest.id)
    }

    @Test
    fun `directory name rule accepts kebab-case and rejects others`() {
        assertTrue(SkillMdParser.isStandardDirectoryName("android-development"))
        assertFalse(SkillMdParser.isStandardDirectoryName("Android Dev"))
        assertFalse(SkillMdParser.isStandardDirectoryName("-leading"))
        assertFalse(SkillMdParser.isStandardDirectoryName("含中文"))
    }
}
