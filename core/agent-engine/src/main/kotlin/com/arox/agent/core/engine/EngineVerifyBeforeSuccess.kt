package com.arox.agent.core.engine

import com.arox.agent.core.llm.LlmMessage
import com.arox.agent.core.logging.AppLogger
import com.arox.agent.core.logging.LogCategory

/**
 * E3（代码强制）：改完文件没有任何后续动作就想以纯文本收尾 → 催促一次。
 *
 * 与「承诺未执行催促」（PromiseDetector）同款形态：本轮回答先按原样收口
 *（Assistant 落盘 + ResponseComplete，UI 不拼泡），再追加一条 System 催促并
 * 进入下一轮。每任务至多一次；最后一轮不催（否则收不了尾）。只在 BUILD 模式
 * 生效 —— GOAL 模式有它自己的快速模型验收。
 *
 * 返回 true = 已催促并 continue；false = 照常收尾。
 */
internal suspend fun ApexAgentEngine.nudgeUnverifiedEdits(
    finalText: String,
    iteration: Int,
    emit: suspend (AgentEvent) -> Unit
): Boolean {
    if (config.mode != AgentMode.BUILD) return false
    if (iteration >= thinkingController.effectiveMaxIterations(config.maxIterations) - 1) return false
    if (!resilience.editVerifyTracker.consumeNudge()) return false

    AppLogger.instance.info(
        LogCategory.ENGINE, "ApexAgentEngine",
        "改动后无任何验证性调用即收尾 —— 催促一次（iteration=$iteration）"
    )
    addMessage(LlmMessage.Assistant(finalText))
    // #820：本轮已发 ResponseChunk，continue 前必须 Complete 收口。
    emit(AgentEvent.ResponseComplete(finalText))
    addMessage(LlmMessage.System(VERIFY_NUDGE))
    return true
}

/** 催促文案（系统消息）：说清要做什么，以及做不到时怎么如实交代。 */
internal const val VERIFY_NUDGE: String =
    "[VERIFY BEFORE FINISHING]\n" +
        "You just changed workspace files (CodeEdit / CodeWrite) and nothing has been run or read back " +
        "since that change. Before reporting completion: re-read the changed region (CodeRead), or run " +
        "the relevant check / build / test, then report what you verified and anything you could not " +
        "verify. If verification is impossible here, say so explicitly instead of claiming success."
