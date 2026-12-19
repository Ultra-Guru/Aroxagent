package com.arox.agent.cluster.runtime

import com.arox.agent.cluster.tools.ClusterSlotTools
import com.arox.agent.cluster.engine.ClusterStreamJournal
import com.arox.agent.cluster.model.ClusterFailureClass
import com.arox.agent.cluster.model.CognitionPhase

/**
 * 一个槽位回合的输入：目标、上下文行、槽位私有工具面、预算与幂等键。
 * [tools] 是 [com.arox.agent.cluster.tools.ClusterToolCatalog.forSlot] 装配出的私有注册表 +
 * 执行器 —— app 层据此为这个槽位构造独立引擎（ApexAgentEngine），工具调用经执行器
 * 回到运行时的 [ClusterToolHost]。
 * [journal] 是这个集群任务的事件日志：app 层代理把槽位的增量文本发进来（主流 / ticker）。
 */
data class ClusterSlotRequest(
    val taskId: String,
    val slotId: String,
    val roleId: String,
    val phase: CognitionPhase,
    val objective: String,
    /** 执行相位时该槽位承接的子任务 id（提交产物 / 证据都挂在这个 id 下） */
    val subTaskId: String? = null,
    val contextLines: List<String> = emptyList(),
    val tools: ClusterSlotTools,
    val budgetTokens: Long = 0L,
    val idempotencyKey: String = "",
    val journal: ClusterStreamJournal? = null,
    val runId: String = "",
    val correlationId: String = "",
)

/**
 * 一个槽位回合的报告。askingUser 非空 = 这个槽位卡在要用户确认（认知循环转入 ASKING_USER）。
 */
data class ClusterSlotReport(
    val ok: Boolean,
    val finalText: String = "",
    val tokens: Long = 0L,
    val failure: ClusterFailureClass? = null,
    val askingUser: String? = null,
)

/**
 * 槽位代理端口：跑一个 LLM 回合。纯 JVM 侧只定义契约；
 * app 层实现（每槽一个 ApexAgentEngine，BUILD 回合），单测用脚本化假代理。
 */
fun interface ClusterSlotAgent {
    suspend fun runTurn(request: ClusterSlotRequest): ClusterSlotReport
}

/** 本地闸门命令的执行结果（app 侧真跑 shell；退出码 + 输出尾行） */
data class ClusterGateRun(
    val exitCodes: List<Int>,
    val tails: List<String>,
) {
    val allGreen: Boolean get() = exitCodes.isNotEmpty() && exitCodes.all { it == 0 }
}

/** 本地闸门端口：app 注入真实现；返回 null = 宿主未接入（fail-closed，工具层拒绝） */
fun interface ClusterLocalGatePort {
    suspend fun run(commands: List<String>, cwd: String, timeoutMs: Long): ClusterGateRun?
}

/** 远端能力端口：SSH / 浏览器 / 无障碍租约由 app 接入；null = 未接入即拒绝 */
interface ClusterRemotePort {
    suspend fun runRemoteCommand(sshProfileId: String, cmd: String, timeoutMs: Long): ClusterGateRun?

    suspend fun syncArtifact(sshProfileId: String, localUri: String, remotePath: String, direction: String, dryRun: Boolean): String
}

/** 浏览器 / 无障碍租约句柄 */
data class ClusterBrowserLeaseHandle(
    val leaseId: String,
    val profileId: String,
    val role: String,
    val expiresAt: Long,
)

fun interface ClusterBrowserPort {
    suspend fun lease(profileId: String, role: String, ttlMs: Long): ClusterBrowserLeaseHandle?
}
