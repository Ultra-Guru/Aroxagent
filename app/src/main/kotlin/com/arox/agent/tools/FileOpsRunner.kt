package com.arox.agent.tools

import com.arox.agent.core.tools.device.DeviceDiff
import com.arox.agent.core.tools.device.DeviceIntent
import com.arox.agent.core.tools.device.DeviceOpResult
import com.arox.agent.platform.privilege.shizuku.DeviceChannel
import com.arox.agent.platform.privilege.shizuku.DeviceExecRequest
import com.arox.agent.platform.privilege.shizuku.DeviceExecResult

/**
 * ═══ DCP 文件操作执行器（S06）═══
 *
 * file.* 意图的执行面（argv 已由 DeviceOpsExecutor 渲染并过白名单）：
 * - `file.delete`：默认软删（mv 进回收区 + manifest，返回 undo_token）；
 *   `purge=purge` 时渲染 manifest 的 purgeArgv（rm）真删 —— 走同一
 *   token / Ask 流程（不可逆档）；
 * - `file.undo`：由 undo_token 解析回收区 manifest，mv 回原路径；
 * - `file.write`：tee + stdinUtf8（内容不进 argv）；**写前自动备份**
 *   原内容到回收区（设备端 `cp` 直调，字节级一致，与输出预算无关）；
 * - `file.read`：cat 有界输出（超预算 truncated=true，首尾截断）；
 * - 跨挂载点 mv 失败：如实报 MOVE_FAILED 并保持原文件不动，绝不退化成
 *   cp+rm 冒充软删。
 */
class FileOpsRunner(
    private val channel: DeviceChannel,
    private val trash: DeviceTrash,
    private val pathPolicy: DevicePathPolicy,
    private val clock: () -> Long
) {

    /** 渲染后的执行产物（executor 组装 DeviceOpResult 用）。 */
    data class Outcome(
        val exit: DeviceExecResult,
        val undoToken: String? = null,
        val note: String? = null
    )

    /**
     * 执行一条 file.* 意图（argv 已渲染；内部占位符已由 executor 解析进
     * params）。dry_run 永不进本方法（executor 已拦）。
     */
    suspend fun run(
        intent: DeviceIntent,
        params: Map<String, String>,
        argv: List<String>,
        auditId: String,
        diff: DeviceDiff?
    ): Outcome = when (intent.id) {
        "file.delete" -> runDelete(intent, params, argv, auditId)
        "file.write" -> runWrite(intent, params, argv, auditId, diff)
        else -> plainExecute(intent, argv)
    }

    /** 软删（或 purge 硬删）。 */
    private suspend fun runDelete(
        intent: DeviceIntent,
        params: Map<String, String>,
        argv: List<String>,
        auditId: String
    ): Outcome {
        val path = params.getValue("path")
        val purge = params["purge"] == "purge"
        if (purge) {
            // 硬删：manifest purgeArgv 已由 executor 渲染（rm <path>）。
            val exit = channel.execute(
                DeviceExecRequest(argv = argv.toTypedArray(), timeoutMs = EXEC_TIMEOUT_MS)
            )
            return Outcome(exit, note = if (exit.ok) "已永久删除（purge，不可恢复）" else null)
        }
        val basename = pathPolicy.basename(path)
        // 清单与被软删文件同住一个回收区子目录：文件名等于清单保留名时，mv 进去后
        // 紧接着的清单写入（tee）会把用户文件覆盖成清单 JSON，而结果照报 ok +
        // undo_token。保留名冲突 fail-closed：原文件不动，提示改名或走 purge。
        if (basename == DeviceTrash.MANIFEST_NAME) {
            return Outcome(
                DeviceExecResult(
                    ok = false, error = "MOVE_FAILED",
                    hint = "文件名与回收区清单保留名（${DeviceTrash.MANIFEST_NAME}）冲突，无法软删。请先改名，或使用 purge（不可恢复）"
                )
            )
        }
        if (!trash.ensureTrashDir(auditId)) {
            return Outcome(
                DeviceExecResult(ok = false, error = "MOVE_FAILED", hint = "回收区目录创建失败，原文件未动"),
                undoToken = null
            )
        }
        val exit = channel.execute(
            DeviceExecRequest(argv = argv.toTypedArray(), timeoutMs = EXEC_TIMEOUT_MS)
        )
        if (!exit.ok) {
            // 跨挂载点 mv 失败等：如实报错，保持原文件不动。
            return Outcome(
                DeviceExecResult(
                    ok = false, stderr = exit.stderr, stdout = exit.stdout,
                    error = if (exit.timedOut) "TIMEOUT" else "MOVE_FAILED",
                    hint = "移动进回收区失败（原文件未动）。可能跨挂载点，请用 file.move 移动到同分区或改用 purge（不可恢复）"
                )
            )
        }
        val wrote = trash.writeManifest(trash.entryFor(auditId, path, basename, clock()))
        // 清单写不进去就没有可用的 undo_token（旧实现把提示文字拼进 token 串——
        // 那根本不是一个能解析的 token）；文件在哪、怎么手动恢复写进备注。
        return Outcome(
            exit,
            undoToken = if (wrote) auditId else null,
            note = if (wrote) null
                else "清单写入失败：文件已在回收区 ${trash.dirFor(auditId)}，undo_token 不可用；如需恢复请手动移回 $path"
        )
    }

    /** 覆写：写前自动备份原内容到回收区（存在时），tee + stdin。 */
    private suspend fun runWrite(
        intent: DeviceIntent,
        params: Map<String, String>,
        argv: List<String>,
        auditId: String,
        diff: DeviceDiff?
    ): Outcome {
        val content = params["content"] ?: return Outcome(
            DeviceExecResult(ok = false, error = "INVALID_PARAMS", hint = "file.write 需要 content 参数（payload）")
        )
        val path = params.getValue("path")
        // 写前备份：before 里 exists=true 才备份（preflight 的 stat 探针结论）。
        val existed = diff?.before?.get("exists") == "true"
        var backupOk = false
        var backupNote: String? = null
        if (existed) {
            val basename = pathPolicy.basename(path)
            if (basename == DeviceTrash.MANIFEST_NAME) {
                backupNote = "原文件名与回收区清单保留名（${DeviceTrash.MANIFEST_NAME}）冲突，未做写前备份（undo 不可用）"
            } else if (trash.ensureTrashDir(auditId)) {
                // 备份以 argv 直调在设备端 cp：字节级一致，与输出预算无关。旧实现经
                // `cat` 采集再 `tee` 回写——超过输出预算（1 MiB）的文件被首尾截断、
                // 二进制内容经 UTF-8 解码失真，"备份"是损坏副本却照样宣称 undo 可用。
                val copy = channel.execute(
                    DeviceExecRequest(
                        argv = arrayOf("cp", path, "${trash.dirFor(auditId)}/$basename"),
                        timeoutMs = EXEC_TIMEOUT_MS
                    )
                )
                backupOk = copy.ok && trash.writeManifest(trash.entryFor(auditId, path, basename, clock()))
                if (!backupOk) {
                    backupNote = "写前备份失败（${copy.error ?: "exit=${copy.exitCode}"}），undo 不可用；新内容照常写入"
                }
            } else {
                backupNote = "回收区目录创建失败，未做写前备份（undo 不可用）；新内容照常写入"
            }
        }
        val exit = channel.execute(
            DeviceExecRequest(
                argv = argv.toTypedArray(),
                stdinUtf8 = content,
                timeoutMs = EXEC_TIMEOUT_MS
            )
        )
        return if (exit.ok) {
            Outcome(exit, undoToken = if (backupOk) auditId else null, note = backupNote)
        } else {
            Outcome(exit)
        }
    }

    private suspend fun plainExecute(intent: DeviceIntent, argv: List<String>): Outcome {
        val exit = channel.execute(
            DeviceExecRequest(argv = argv.toTypedArray(), timeoutMs = EXEC_TIMEOUT_MS)
        )
        return Outcome(exit)
    }

    private companion object {
        const val EXEC_TIMEOUT_MS = 30_000L
    }
}
