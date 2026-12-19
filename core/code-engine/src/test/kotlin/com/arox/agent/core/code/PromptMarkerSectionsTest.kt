package com.arox.agent.core.code

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PromptMarkerSections]：从共享的 additionalSystemContext 里取回外部所有者的
 * 成对标记段（Coding 层整段重写时靠它不把 Fusion 目录等段落抹掉）。
 */
class PromptMarkerSectionsTest {

    @Test
    fun `single marked section is extracted verbatim`() {
        val text = "coding context\n\n<!-- FUSION_CATALOG -->\n## Fusion Catalog (2 packs installed)\n- a\n<!-- /FUSION_CATALOG -->\n"

        val sections = PromptMarkerSections.extract(text)

        assertEquals(1, sections.size)
        assertEquals(
            "<!-- FUSION_CATALOG -->\n## Fusion Catalog (2 packs installed)\n- a\n<!-- /FUSION_CATALOG -->",
            sections[0]
        )
    }

    @Test
    fun `multiple sections keep document order`() {
        val text = "<!-- A_ONE -->\nx\n<!-- /A_ONE -->\nmid\n<!-- B_TWO -->\ny\n<!-- /B_TWO -->"

        assertEquals(listOf("<!-- A_ONE -->\nx\n<!-- /A_ONE -->", "<!-- B_TWO -->\ny\n<!-- /B_TWO -->"), PromptMarkerSections.extract(text))
    }

    @Test
    fun `unclosed or mismatched markers are ignored`() {
        assertTrue(PromptMarkerSections.extract("<!-- OPEN -->\nnever closed").isEmpty())
        assertTrue(PromptMarkerSections.extract("<!-- A -->\n<!-- /B -->").isEmpty())
        assertTrue(PromptMarkerSections.extract("plain text without markers").isEmpty())
    }

    @Test
    fun `lowercase or non marker comments are not treated as sections`() {
        assertTrue(PromptMarkerSections.extract("<!-- fusion_catalog -->\nx\n<!-- /fusion_catalog -->").isEmpty())
        assertTrue(PromptMarkerSections.extract("<!-- just a comment -->").isEmpty())
    }

    @Test
    fun `round trip survives a full rewrite of the surrounding text`() {
        val original = "OLD coding context\n\n<!-- FUSION_CATALOG -->\ncatalog\n<!-- /FUSION_CATALOG -->"
        val preserved = PromptMarkerSections.extract(original)
        val rewritten = "NEW coding context" + preserved.joinToString("") { "\n\n$it" }

        assertTrue(rewritten.startsWith("NEW coding context"))
        assertEquals(preserved, PromptMarkerSections.extract(rewritten))
    }
}
