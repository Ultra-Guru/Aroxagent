package com.apex.agent.cluster.tools

import com.apex.agent.core.tools.ToolArguments
import com.apex.agent.core.tools.ToolErrorCode
import com.apex.agent.core.tools.ToolResult
import com.apex.agent.core.tools.ToolArgumentException

/** 一次集群工具调用：[toolId] 恒为 ClusterToolIds 之一，[arguments] 是模型给出的原始 JSON 串 */
data class ClusterToolCall(
    val toolId: String,
    val arguments: String,
) {
    /**
     * 供 host 实现读取参数：解析失败抛 [ToolArgumentException]，BaseTool 会把它转成
     * 字段级错误（INVALID_JSON），host 不必逐处 try/catch。
     */
    fun args(): ToolArguments =
        when (val parsed = ToolArguments.of(arguments)) {
            is ToolArguments.ParseOutcome.Ok -> parsed.args
            is ToolArguments.ParseOutcome.Bad -> throw ToolArgumentException(
                ToolErrorCode.INVALID_JSON,
                "arguments of $toolId are not a JSON object",
            )
        }
}

/**
 * 集群工具调用的审计钩子：门禁每次判定都要留痕。
 * [decision] 是 [ClusterGrantDecisions] 里的稳定标识；写失败由实现方抛出，门禁随即阻断该次调用。
 */
fun interface ClusterToolAudit {
    suspend fun record(call: ClusterToolCall, decision: String, nonce: String)
}

/**
 * 集群工具宿主端口：62 个工具类只带契约（id / 描述 / 可执行 schema / 风险 / 元数据），
 * 真实作用全在宿主。运行时按「调用来自哪个槽位」绑定 host，工具类本身无状态。
 */
fun interface ClusterToolHost {
    suspend fun invoke(call: ClusterToolCall): ToolResult
}

/** 调用方角色 id（ClusterRoleCatalog 的槽位角色卡另有 architect / android-expert 等常量） */
object ClusterToolRoles {
    const val LEAD = "lead"
    const val ARBITER = "arbiter"
    const val SYNTHESIZER = "synthesizer"
    const val REVIEWER = "reviewer"
    const val USER = "user"
    const val VERIFIER = "verifier"
    const val SECURITY_AUDITOR = "security-auditor"
    const val TERMINAL_ENGINEER = "terminal-engineer"
    const val BROWSER_ENGINEER = "browser-engineer"

    /** lead 之外所有会自己写产物的槽位角色（Takeover / Handoff 等图的改写只开给 lead） */
    val LEAD_ONLY: Set<String> = setOf(LEAD)
}
