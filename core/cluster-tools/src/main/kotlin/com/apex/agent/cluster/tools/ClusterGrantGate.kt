package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.cluster.model.ClusterToolGrant
import com.apex.agent.core.tools.AgentTool
import com.apex.agent.core.tools.GateDecision
import com.apex.agent.core.tools.ToolExecutionGate
import kotlinx.coroutines.CancellationException

/** 门禁判定的稳定标识（审计用；[message] 给模型的是可行动的说明） */
object ClusterGrantDecisions {
    const val ALLOW = "ALLOW"
    const val DENY_NOT_FOR_MODEL = "DENY_NOT_FOR_MODEL"
    const val DENY_EXPIRED = "DENY_EXPIRED"
    const val DENY_NOT_GRANTED = "DENY_NOT_GRANTED"
    const val DENY_ROLE = "DENY_ROLE"
    const val DENY_RISK_CEILING = "DENY_RISK_CEILING"
    const val DENY_UNCONFIRMED = "DENY_UNCONFIRMED"
    const val DENY_AUDIT_FAILED = "DENY_AUDIT_FAILED"

    fun message(decision: String, toolId: String): String = when (decision) {
        ALLOW -> ""
        DENY_NOT_FOR_MODEL -> "$toolId 只能由用户或页面触发，不要调用。"
        DENY_EXPIRED -> "$toolId 的集群授权已过期：不要再重试，先用 ClusterEscalate 向 lead 报告。"
        DENY_NOT_GRANTED -> "$toolId 不在本次委派的授权范围内：改用已授权的工具，或用 ClusterSendMessage 向 lead 说明。"
        DENY_ROLE -> "$toolId 不对当前槽位角色开放：交给 lead 或 arbiter 处理。"
        DENY_RISK_CEILING -> "$toolId 的风险超过本次委派的上限：不要绕过，改走 ClusterRequestReview。"
        DENY_UNCONFIRMED -> "$toolId 需要确认而未获批准：先说明意图（ClusterEscalate），不要重复调用。"
        else -> "$toolId 未执行：审计写入失败，集群工具调用已被阻断。"
    }
}

/**
 * 槽位授权闸（挂在槽位私有执行器上）。只管集群工具，通用工具放行。
 * fail-closed：默认不确认（confirm 恒 false）；授权过期、越权、越角色、超风险上限一律拒绝；
 * 审计写失败即阻断该次调用（BLOCKED_AUDIT），不允许静默完成。
 */
class ClusterGrantGate(
    private val roleId: String,
    private val grant: () -> ClusterToolGrant,
    private val clock: () -> Long = System::currentTimeMillis,
    private val confirm: suspend (ClusterToolCall) -> Boolean = { false },
    private val audit: ClusterToolAudit? = null,
) : ToolExecutionGate {

    override suspend fun check(tool: AgentTool, arguments: String): GateDecision {
        val spec = ClusterToolSpecs.of(tool.id) ?: return GateDecision.Allow
        val current = grant()
        val call = ClusterToolCall(tool.id, arguments)
        val decision = decide(spec, current, call)
        if (!record(call, decision, current.nonce)) {
            return GateDecision.Deny(ClusterGrantDecisions.message(ClusterGrantDecisions.DENY_AUDIT_FAILED, tool.id))
        }
        return if (decision == ClusterGrantDecisions.ALLOW) {
            GateDecision.Allow
        } else {
            GateDecision.Deny(ClusterGrantDecisions.message(decision, tool.id))
        }
    }

    private suspend fun decide(spec: ClusterToolSpec, current: ClusterToolGrant, call: ClusterToolCall): String {
        if (spec.audience != ClusterToolAudience.MODEL) return ClusterGrantDecisions.DENY_NOT_FOR_MODEL
        if (clock() >= current.expiresAt) return ClusterGrantDecisions.DENY_EXPIRED
        val explicitlyDenied = spec.id in current.denyTools
        val outsideAllowList = current.allowTools.isNotEmpty() && spec.id !in current.allowTools
        if (explicitlyDenied || outsideAllowList) return ClusterGrantDecisions.DENY_NOT_GRANTED
        if (spec.roles.isNotEmpty() && roleId !in spec.roles) return ClusterGrantDecisions.DENY_ROLE
        if (spec.risk.ordinal > current.riskCeiling.ordinal) return ClusterGrantDecisions.DENY_RISK_CEILING
        if (spec.risk == ClusterRiskLevel.READ_ONLY) return ClusterGrantDecisions.ALLOW
        return if (confirm(call)) ClusterGrantDecisions.ALLOW else ClusterGrantDecisions.DENY_UNCONFIRMED
    }

    /** @return false 表示审计没写成，调用必须阻断 */
    private suspend fun record(call: ClusterToolCall, decision: String, nonce: String): Boolean {
        val sink = audit ?: return true
        return try {
            sink.record(call, decision, nonce)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }
}
