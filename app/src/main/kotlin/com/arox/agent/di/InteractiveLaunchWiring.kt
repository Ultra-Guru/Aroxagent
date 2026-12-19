package com.arox.agent.di

import com.arox.agent.platform.terminal.tools.v2.InteractiveLaunchGate

/**
 * E6（代码强制）：ShellExecute 的一次性执行与 TerminalExec 同受「交互式程序不走
 * 一次性执行」的约束。此前只有提示词在说；裸 REPL / 全屏程序在宿主 shell 通道里
 * 同样空等到超时才被杀。
 *
 * 包在 ShellExecute 的执行通道外层：命中即以 `Error: ` 开头回给模型（引擎据此判为
 * 失败），执行器不会被调用；正常命令原样、原超时透传。
 */
internal fun gateInteractiveShell(
    delegate: suspend (command: String, timeoutSec: Int) -> String
): suspend (command: String, timeoutSec: Int) -> String = { command, timeoutSec ->
    InteractiveLaunchGate.rejection(command)?.let { "Error: $it" } ?: delegate(command, timeoutSec)
}
