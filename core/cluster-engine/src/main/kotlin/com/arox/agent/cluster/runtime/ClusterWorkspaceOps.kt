package com.arox.agent.cluster.runtime

import com.arox.agent.cluster.engine.LeaseOutcome
import com.arox.agent.cluster.engine.WorkspaceBackend
import com.arox.agent.cluster.model.ClusterToolIds
import com.arox.agent.cluster.tools.ClusterToolCall
import com.arox.agent.core.tools.ToolErrorCode
import com.arox.agent.core.tools.ToolResult

/**
 * WORKSPACE 族落点：本地工作区（worktree / tmux / pty）用租约登记处实锁；
 * 远端（SSH / 浏览器 / 无障碍）是宿主端口，未接入即拒绝（fail-closed）。
 */
internal object ClusterWorkspaceOps {

    suspend fun handle(
        s: ClusterTaskSession,
        call: ClusterToolCall,
        slotId: String,
        runtime: ClusterRuntime,
    ): ToolResult {
        val args = call.args()
        return when (call.toolId) {
            ClusterToolIds.ACQUIRE_WORKTREE -> acquire(s, args, slotId, WorkspaceBackend.GIT_WORKTREE, "worktree")
            ClusterToolIds.ACQUIRE_TMUX_SESSION -> acquireTmux(s, args, slotId)
            ClusterToolIds.ACQUIRE_PTY -> acquirePty(s, args, slotId)
            ClusterToolIds.RELEASE_WORKSPACE -> release(s, args)
            ClusterToolIds.SYNC_REMOTE_ARTIFACT -> syncRemote(s, args, runtime)
            ClusterToolIds.RUN_REMOTE_COMMAND -> runRemote(s, args, runtime)
            ClusterToolIds.BROWSER_LEASE -> browserLease(s, args, runtime)
            ClusterToolIds.A11Y_LEASE -> a11yLease(s, args, runtime)
            else -> ToolResult.fail(ToolErrorCode.NOT_FOUND, "unhandled:${call.toolId}")
        }
    }

    private fun pathOf(args: com.arox.agent.core.tools.ToolArguments, fallback: String): String =
        args.optionalString("repoPath") ?: args.optionalString("sessionName") ?: args.optionalString("sessionId") ?: fallback

    private suspend fun acquire(
        s: ClusterTaskSession,
        args: com.arox.agent.core.tools.ToolArguments,
        slotId: String,
        backend: WorkspaceBackend,
        label: String,
    ): ToolResult {
        val repoPath = args.optionalString("repoPath") ?: return ToolResult.missing("repoPath")
        return acquireLease(s, slotId, path = repoPath, backend, label)
    }

    private suspend fun acquireLease(
        s: ClusterTaskSession,
        slotId: String,
        path: String,
        backend: WorkspaceBackend,
        label: String,
    ): ToolResult = when (val outcome = s.leases.acquire(slotId = slotId, taskId = s.taskId, path = path, backend = backend)) {
        is LeaseOutcome.Granted ->
            ToolResult.ok("$label lease=${outcome.lease.leaseId} expires=${outcome.lease.expiresAt}")
        is LeaseOutcome.Rejected ->
            ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "租约被拒（${outcome.reason}）${outcome.holderSlotId?.let { "：被 $it 持有" } ?: ""}")
    }

    private suspend fun acquireTmux(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val sessionName = args.optionalString("sessionName") ?: "guru-${s.taskId.take(8)}-$slotId"
        val backend = if (args.stringWithDefault("backend", "tmux") == "screen") {
            WorkspaceBackend.PROOT_UBUNTU
        } else {
            WorkspaceBackend.MANAGED_PRIVATE_DIR
        }
        return acquireLease(s, slotId, path = "tmux:$sessionName", backend, "tmux")
    }

    private suspend fun acquirePty(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, slotId: String): ToolResult {
        val sessionId = args.requireString("sessionId")
        return acquireLease(s, slotId, path = "pty:$sessionId", WorkspaceBackend.MANAGED_PRIVATE_DIR, "pty")
    }

    private suspend fun release(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments): ToolResult {
        val leaseId = args.requireString("leaseId")
        val active = s.leases.active(s.taskId).any { it.leaseId == leaseId }
        if (!active) return ToolResult.invalid("leaseId", "未知或已释放的租约 $leaseId")
        s.leases.release(leaseId)
        return ToolResult.ok("released:$leaseId")
    }

    private suspend fun syncRemote(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, runtime: ClusterRuntime): ToolResult {
        val port = runtime.options.remote
            ?: return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "集群远端能力未接入宿主（remote_unavailable）。")
        val profileId = args.requireString("sshProfileId")
        val localUri = args.requireString("localUri")
        val remotePath = args.requireString("remotePath")
        val direction = args.stringWithDefault("direction", "upload")
        val dryRun = args.booleanWithDefault("dryRun", true)
        val summary = port.syncArtifact(profileId, localUri, remotePath, direction, dryRun)
        return ToolResult.ok(summary)
    }

    private suspend fun runRemote(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, runtime: ClusterRuntime): ToolResult {
        val port = runtime.options.remote
            ?: return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "集群远端能力未接入宿主（remote_unavailable）。")
        val profileId = args.requireString("sshProfileId")
        val cmd = args.requireString("cmd")
        val timeoutMs = args.optionalInt("timeoutMs")?.toLong() ?: 120_000L
        val run = port.runRemoteCommand(profileId, cmd, timeoutMs)
            ?: return ToolResult.fail(ToolErrorCode.EXECUTION_FAILED, "远端命令执行失败（remote_null）。")
        return if (run.allGreen) {
            ToolResult.ok("exit=0\n${run.tails.joinToString("\n").take(2000)}")
        } else {
            ToolResult.fail(ToolErrorCode.EXECUTION_FAILED, "exit=${run.exitCodes}\n${run.tails.joinToString("\n").take(2000)}")
        }
    }

    private suspend fun browserLease(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, runtime: ClusterRuntime): ToolResult {
        val port = runtime.options.browser
            ?: return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "浏览器租约未接入宿主（browser_unavailable）。")
        val profileId = args.optionalString("profileId") ?: "shared"
        val role = args.optionalString("role") ?: "snapshot"
        val ttlMs = args.optionalInt("ttlMs")?.toLong() ?: 60_000L
        val handle = port.lease(profileId, role, ttlMs)
            ?: return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "浏览器 profile $profileId 不可用。")
        return ToolResult.ok("browser lease=${handle.leaseId} profile=${handle.profileId} expires=${handle.expiresAt}")
    }

    private suspend fun a11yLease(s: ClusterTaskSession, args: com.arox.agent.core.tools.ToolArguments, runtime: ClusterRuntime): ToolResult {
        val port = runtime.options.browser
            ?: return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "无障碍租约未接入宿主（a11y_unavailable）。")
        val scope = args.requireString("scope")
        val ttlMs = args.optionalInt("ttlMs")?.toLong() ?: 60_000L
        val handle = port.lease("a11y", scope, ttlMs)
            ?: return ToolResult.fail(ToolErrorCode.PERMISSION_DENIED, "无障碍作用域 $scope 不可用。")
        return ToolResult.ok("a11y lease=${handle.leaseId} scope=$scope expires=${handle.expiresAt}")
    }
}
