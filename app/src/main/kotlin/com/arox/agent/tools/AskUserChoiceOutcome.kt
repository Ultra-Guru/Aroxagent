package com.arox.agent.tools

import com.arox.agent.core.engine.AgentAnswer
import com.arox.agent.core.engine.AgentQuestion

/**
 * # AskUserChoiceOutcome —— 提问回填文案（纯函数）
 *
 * 「没拿到答案」必须如实回填：超时、跳过、取消都不能被模型读成默许，也不能让
 * 模型替用户选。此前 `skipped`（超时也被折叠进来）回的是一句成功文案
 * 「Choose the safest reasonable default or stop」，模型据此自行挑一个目标继续。
 * 现在三种无答案结局各自成句，并以 `Error: ` 开头（引擎据此判为调用失败），
 * 与 AskUser 的三态收场（#509）对齐。
 *
 * 抽成纯对象是为了可单测：AskUserChoiceTool 只负责解析参数与调用提问通道。
 */
internal object AskUserChoiceOutcome {

    const val TIMED_OUT: String =
        "Error: no answer: the question timed out and was closed unanswered. " +
            "Do not treat silence as consent and do not pick an option on the user's behalf — " +
            "proceed only with the safest option if one is clearly safe, re-ask later, or stop."

    const val SKIPPED: String =
        "Error: no answer: the user skipped the question without choosing. " +
            "Do not treat it as consent and do not pick an option on the user's behalf — " +
            "proceed only with the safest option if one is clearly safe, re-ask later, or stop."

    const val NO_ANSWER: String = "Error: no answer received"

    /** 把用户答复翻译成回填给模型的文案。 */
    fun render(answer: AgentAnswer, question: AgentQuestion): String {
        val custom = answer.customText
        return when {
            answer.timedOut -> TIMED_OUT
            answer.skipped -> SKIPPED
            !custom.isNullOrBlank() -> "User custom answer: ${custom.trim()}"
            else -> {
                val labels = selectedLabels(answer, question)
                if (labels.isEmpty()) NO_ANSWER else "User selected: ${labels.joinToString(", ")}"
            }
        }
    }

    /** 多选走 selectedOptionIds；单选兼容旧字段 selectedOptionId。 */
    private fun selectedLabels(answer: AgentAnswer, question: AgentQuestion): List<String> {
        val selectedIds = answer.selectedOptionIds.ifEmpty { listOfNotNull(answer.selectedOptionId) }
        return selectedIds.mapNotNull { id -> question.options.firstOrNull { it.id == id }?.label }
    }
}
