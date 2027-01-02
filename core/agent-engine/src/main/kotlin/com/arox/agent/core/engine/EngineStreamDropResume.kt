package com.arox.agent.core.engine

import com.arox.agent.core.llm.LlmMessage

/**
 * ═══ 断流续写（流在正文中途失败时的任务内恢复）═══
 *
 * 流式输出在正文中途因瞬时错误（网络抖动 / 网关断流 / 超时）失败时，旧实现一律
 * `throw`：已生成的半截回答既不进历史也不收口气泡，任务报废，用户只能从头再来
 * （ReAct 与 CodeAct 共用 [ApexAgentEngine]，两条链路同病）。
 *
 * 这里改为对话形态的「断点续传」：已生成的正文先入历史并给 UI 发
 * [AgentEvent.ResponseComplete] 收口，再追加一条续写提示，下一轮由同一重试阶梯
 * 退避后从断点接着写。重试预算 / 退避阶梯与零输出重跑共用同一份（[EngineResilienceGuard]）。
 *
 * 只处理正文；工具调用分片与纯思考由调用方分别处理（见 [ApexAgentEngine]
 * 的 LLM 瞬时失败分支）。非瞬时失败不走这里（照旧交给外层报错）。
 */
internal const val STREAM_DROP_RESUME_NOTE =
    "[系统] 上一条回复因网络中断在输出中途被打断。请从中断处直接继续输出剩余内容：" +
        "不要重复已输出的部分，不要重新开头，不要道歉或解释。"

internal suspend fun ApexAgentEngine.resumeAfterStreamDrop(partial: String, emit: suspend (AgentEvent) -> Unit) {
    addMessage(LlmMessage.Assistant(partial))
    // #820 流契约：已发过 ResponseChunk 的一轮必须有 ResponseComplete 收尾，否则气泡
    // 悬挂、续写文本粘进旧气泡。
    emit(AgentEvent.ResponseComplete(partial))
    addMessage(LlmMessage.User(STREAM_DROP_RESUME_NOTE))
}
