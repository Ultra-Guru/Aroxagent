package com.arox.agent.platform.terminal.tools.v2

/**
 * E6（代码强制）的对外门面：宿主侧的一次性执行通道（app 层 ShellExecute 的接线）与
 * [TerminalExecTool] 共用同一个交互式命令判定 —— 规则只在 [AgentGuidance] 一处。
 *
 * [AgentGuidance] 是本模块内部对象，宿主模块经这里取判定结果：
 * 命中返回给模型的拒绝文案（以固定前缀开头，可直接回给模型）；否则返回 null 照常执行。
 */
object InteractiveLaunchGate {

    /** 交互式命令的拒绝文案；正常命令返回 null。 */
    fun rejection(command: String): String? = AgentGuidance.interactiveLaunchRejection(command)
}
