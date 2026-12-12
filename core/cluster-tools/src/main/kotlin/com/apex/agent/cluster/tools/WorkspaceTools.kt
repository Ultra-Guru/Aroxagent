package com.apex.agent.cluster.tools

import com.apex.agent.cluster.model.ClusterRiskLevel
import com.apex.agent.core.tools.ToolMetadata
import com.apex.agent.core.tools.ToolResult
import com.apex.agent.core.tools.builtin.BaseTool
import com.apex.agent.core.tools.toolSchema

private val CR = ClusterRiskLevel.CONFIRM_REQUIRED
private val RO = ClusterRiskLevel.READ_ONLY

/** 租工作树：为槽位租一个 git worktree，返回租约 id */
class ClusterAcquireWorktreeTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterAcquireWorktree",
    name = "ClusterAcquireWorktree",
    description = "Lease a git worktree of repoPath, optionally on a branch, for a slot. Returns the lease id.",
    declaredSchema = toolSchema {
        string("repoPath", required = true, description = "Local repository path")
        string("branch", description = "Branch to check out; defaults to the current branch")
        string("slotId", required = true, description = "Slot that owns the lease")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.WORKSPACE, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 租 tmux 会话：会话名约定 guru-{taskId8}-{slotId8} */
class ClusterAcquireTmuxSessionTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterAcquireTmuxSession",
    name = "ClusterAcquireTmuxSession",
    description = "Lease a tmux session and window for a slot. The host names it guru-{taskId8}-{slotId8}.",
    declaredSchema = toolSchema {
        string("sessionName", description = "Overrides the generated session name")
        string("window", description = "Window name inside the session")
        string("backend", description = "Multiplexer backend", enumValues = listOf("tmux", "screen"))
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.WORKSPACE, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 释放工作区（只读风险）：按租约 id 释放 worktree / tmux / pty / 远端 / 浏览器 */
class ClusterReleaseWorkspaceTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterReleaseWorkspace",
    name = "ClusterReleaseWorkspace",
    description = "Release a workspace lease (worktree, tmux, pty, remote, browser) by lease id.",
    declaredSchema = toolSchema {
        string("leaseId", required = true, description = "Lease returned by an acquire tool")
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.WORKSPACE, RO)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 租 pty（执行相位） */
class ClusterAcquirePtyTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterAcquirePty",
    name = "ClusterAcquirePty",
    description = "Lease a pty of the given size. Returns the session id.",
    declaredSchema = toolSchema {
        string("sessionId", required = true, description = "Session id to reuse or create")
        integer("rows", description = "Rows", minimum = 1.0)
        integer("cols", description = "Columns", minimum = 1.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.WORKSPACE, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 远端同步（终端角色）：上传 / 下载，默认 dryRun */
class ClusterSyncRemoteArtifactTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterSyncRemoteArtifact",
    name = "ClusterSyncRemoteArtifact",
    description = "Upload or download an artifact over an SSH profile. dryRun is the default.",
    declaredSchema = toolSchema {
        string("sshProfileId", required = true, description = "Saved SSH profile id")
        string("localUri", required = true, description = "Local artifact uri")
        string("remotePath", required = true, description = "Remote path")
        string("direction", description = "Transfer direction", enumValues = listOf("upload", "download"))
        boolean("dryRun", description = "Only print what would transfer", defaultValue = true)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.WORKSPACE, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 远端命令（终端角色）：限时执行，返回退出码与输出 */
class ClusterRunRemoteCommandTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterRunRemoteCommand",
    name = "ClusterRunRemoteCommand",
    description = "Run a command over an SSH profile with a timeout. Returns the exit code and output.",
    declaredSchema = toolSchema {
        string("sshProfileId", required = true, description = "Saved SSH profile id")
        string("cmd", required = true, description = "Command to run")
        integer("timeoutMs", description = "Timeout", minimum = 1.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.WORKSPACE, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 浏览器租约（浏览器角色） */
class ClusterBrowserLeaseTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterBrowserLease",
    name = "ClusterBrowserLease",
    description = "Lease a browser profile for a role for a limited time. Returns the lease handle.",
    declaredSchema = toolSchema {
        string("profileId", description = "Browser profile id; defaults to the shared profile")
        string("role", description = "Use of the browser, such as snapshot or click")
        integer("ttlMs", description = "Lease duration", minimum = 1.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.WORKSPACE, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}

/** 无障碍租约（需授权角色） */
class ClusterA11yLeaseTool(private val host: ClusterToolHost) : BaseTool(
    id = "ClusterA11yLease",
    name = "ClusterA11yLease",
    description = "Lease an accessibility scope for a limited time. Requires an authorized role.",
    declaredSchema = toolSchema {
        string("scope", required = true, description = "Accessibility scope")
        integer("ttlMs", description = "Lease duration", minimum = 1.0)
    },
) {
    override fun buildMetadata(): ToolMetadata = ClusterToolMeta.of(id, ClusterToolFamily.WORKSPACE, CR)

    override suspend fun executeStructured(arguments: String): ToolResult = host.invoke(ClusterToolCall(id, arguments))
}
