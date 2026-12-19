package com.arox.agent.tools

import com.arox.agent.core.engine.AgentAnswer
import com.arox.agent.core.engine.AgentQuestion
import com.arox.agent.core.engine.AgentQuestionOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AskUserChoiceOutcome]：三种「无答案」结局如实回填并以 Error 开头（沉默不等于默许）；
 * 真实选择与自定义回答原样回填。
 */
class AskUserChoiceOutcomeTest {

    private val question = AgentQuestion(
        title = "Which browser?",
        options = listOf(
            AgentQuestionOption(id = "option_0", label = "Chrome"),
            AgentQuestionOption(id = "option_1", label = "Firefox")
        )
    )

    private fun answer(
        selected: String? = null,
        selectedIds: List<String> = emptyList(),
        custom: String? = null,
        skipped: Boolean = false,
        timedOut: Boolean = false
    ) = AgentAnswer(
        questionId = question.id,
        selectedOptionId = selected,
        selectedOptionIds = selectedIds,
        customText = custom,
        skipped = skipped,
        timedOut = timedOut
    )

    @Test
    fun `timeout is reported as no answer and not as consent`() {
        val text = AskUserChoiceOutcome.render(answer(skipped = true, timedOut = true), question)

        assertEquals(AskUserChoiceOutcome.TIMED_OUT, text)
        assertTrue(text, text.startsWith("Error: "))
        assertTrue(text, text.contains("Do not treat silence as consent"))
    }

    @Test
    fun `skip is reported as no answer`() {
        val text = AskUserChoiceOutcome.render(answer(skipped = true), question)

        assertEquals(AskUserChoiceOutcome.SKIPPED, text)
        assertTrue(text, text.startsWith("Error: "))
    }

    @Test
    fun `single selection returns the label`() {
        val text = AskUserChoiceOutcome.render(answer(selected = "option_1"), question)

        assertEquals("User selected: Firefox", text)
    }

    @Test
    fun `multi selection returns labels in selection order`() {
        val text = AskUserChoiceOutcome.render(
            answer(selectedIds = listOf("option_1", "option_0")),
            question
        )

        assertEquals("User selected: Firefox, Chrome", text)
    }

    @Test
    fun `custom answer wins over option ids and is trimmed`() {
        val text = AskUserChoiceOutcome.render(answer(selected = "option_0", custom = "  Brave Beta "), question)

        assertEquals("User custom answer: Brave Beta", text)
    }

    @Test
    fun `blank custom answer with no selection is an error`() {
        val text = AskUserChoiceOutcome.render(answer(custom = "   "), question)

        assertEquals(AskUserChoiceOutcome.NO_ANSWER, text)
    }

    @Test
    fun `unknown option id yields no answer instead of a guess`() {
        val text = AskUserChoiceOutcome.render(answer(selected = "option_9"), question)

        assertEquals(AskUserChoiceOutcome.NO_ANSWER, text)
    }
}
