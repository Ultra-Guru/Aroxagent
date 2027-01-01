package com.arox.agent.ui.component

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {
    private fun textParagraph(text: String) = MarkdownNode.Paragraph(listOf(InlineSegment.Text(text)))

    @Test
    fun `hash-prefixed non-heading lines terminate and render as text`() {
        // 这些行不满足 H1–H3（#{1,3} 后必须有空白）。旧实现在段落循环遇 # 前缀即退出
        // 且 para 为空、i 不前进 → 死循环；本用例在旧实现上不会返回。
        for (line in listOf("#### Title", "#hashtag and text", "  # indented", "#", "#!/bin/sh -x")) {
            val nodes = parseMarkdown("Intro\n$line\nOutro")
            assertEquals(line, listOf(textParagraph("Intro"), textParagraph(line), textParagraph("Outro")), nodes)
        }
    }

    @Test
    fun `unclosed media line in the middle terminates as text`() {
        // 未闭合的 ![alt](url 不在最后一行：parseMediaLine 不兜底、段落循环遇 ![ 即退出
        val nodes = parseMarkdown("before\n![alt](https://a.example/x\nafter")
        assertEquals(
            listOf(
                textParagraph("before"),
                textParagraph("![alt](https://a.example/x"),
                textParagraph("after")
            ),
            nodes
        )
        // 末行的未闭合媒体仍是占位卡（流式语义不变）
        assertTrue(parseMarkdown("![alt](https://a.example/x").single() is MarkdownNode.PendingMedia)
    }
    @Test
    fun `unfinished fence stays literal without swallowing stable prefix`() {
        val prefix = "Before **bold**\n\n"
        val unfinished = "```kotlin\n# not a heading\n\n**not bold**"
        val expectedPrefix = MarkdownNode.Paragraph(
            listOf(InlineSegment.Text("Before "), InlineSegment.Bold("bold"))
        )

        assertEquals(
            listOf(
                expectedPrefix,
                MarkdownNode.Paragraph(listOf(InlineSegment.Text(unfinished)))
            ),
            parseMarkdown(prefix + unfinished)
        )
    }

    @Test
    fun `closing fence turns literal tail into a code block and keeps following text`() {
        val unfinished = "```kotlin\n# not a heading\n\n**not bold**"
        val prefix = "Before **bold**\n\n"
        val expectedPrefix = MarkdownNode.Paragraph(
            listOf(InlineSegment.Text("Before "), InlineSegment.Bold("bold"))
        )

        assertEquals(
            listOf(
                expectedPrefix,
                MarkdownNode.CodeBlock("kotlin", "# not a heading\n\n**not bold**"),
                MarkdownNode.Paragraph(listOf(InlineSegment.Text("After")))
            ),
            parseMarkdown(prefix + unfinished + "\n```\nAfter")
        )
    }
}
