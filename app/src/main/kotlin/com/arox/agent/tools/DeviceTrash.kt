package com.arox.agent.tools

import com.arox.agent.platform.privilege.shizuku.DeviceChannel
import com.arox.agent.platform.privilege.shizuku.DeviceExecRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * ═══ DCP 回收区（S06 I4）═══
 *
 * file.delete 的软删语义落地：`mv` 到 `<TRASH_ROOT>/<auditId>/` 并写一份
 * manifest（原路径 + 审计 id），返回 `undo_token = auditId`；file.undo 用
 * token 读 manifest 还原到原路径。
 *
 * manifest 用**保留名** [MANIFEST_NAME]（以点开头的隐藏名）：清单与被软删的
 * 文件同住一个回收区子目录，旧名 `manifest.json` 会让一个正好叫
 * `manifest.json` 的用户文件被 mv 进回收区后立刻被清单 `tee` 覆盖——结果还
 * 报 ok + undo_token，undo 还原回来的是清单文本。保留名冲突的文件在
 * FileOpsRunner 里 fail-closed（原文件不动）；[resolveToken] 兼容读旧名，
 * 升级前已进回收区的记录仍可撤销。
 *
 * manifest 写入纪律：所有 argv / 路径以 **argv 元素**传递（mv / tee），不经
 * `sh -c`；跨挂载点 mv 失败时**如实报 MOVE_FAILED 并保持原文件不动**，绝不
 * 退化成 cp+rm 冒充软删。
 */
class DeviceTrash(
    private val channel: DeviceChannel
) {

    /** 一条软删记录（清单文件内容）。 */
    data class TrashEntry(
        val auditId: String,
        val originalPath: String,
        val basename: String,
        val trashedAtMillis: Long
    )

    /**
     * 为软删生成回收区内部 argv 参数（{auditId} / {basename} 的真值）。
     * 注意：本方法**不创建目录**（无副作用）—— 目录创建发生在 executeMv
     * 前，由 [ensureTrashDir] 用 mkdir argv 完成。
     */
    fun entryFor(auditId: String, originalPath: String, basename: String, now: Long): TrashEntry =
        TrashEntry(auditId, originalPath, basename, now)

    /** 回收区子目录（内嵌于 argv 的路径前缀）。 */
    fun dirFor(auditId: String): String = "$TRASH_ROOT_DIR/$auditId"

    /** mkdir 回收区子目录（-p 递归；幂等）。 */
    suspend fun ensureTrashDir(auditId: String): Boolean {
        val result = channel.execute(
            DeviceExecRequest(
                argv = arrayOf("mkdir", "-p", dirFor(auditId)),
                timeoutMs = 10_000L
            )
        )
        return result.ok
    }

    /**
     * 把软删 manifest 写进回收区子目录（tee + stdinUtf8 —— 内容不进 argv）。
     * manifest 位置：`<dir>/<保留名>`（与被软删文件同目录，undo 直读）。
     */
    suspend fun writeManifest(entry: TrashEntry): Boolean {
        val json = buildJsonObject {
            put("auditId", entry.auditId)
            put("originalPath", entry.originalPath)
            put("basename", entry.basename)
            put("trashedAtMillis", entry.trashedAtMillis)
        }.toString()
        val result = channel.execute(
            DeviceExecRequest(
                argv = arrayOf("tee", "${dirFor(entry.auditId)}/$MANIFEST_NAME"),
                stdinUtf8 = json,
                timeoutMs = 10_000L
            )
        )
        return result.ok
    }

    /**
     * 按 undo_token 解析软删记录：`cat <dir>/<保留名清单>`；读不到再读旧名
     * `manifest.json`（保留名引入前进回收区的记录）。解析失败（token 伪造 /
     * 回收区被清理）返回 null —— 诚实报错不编造。
     */
    suspend fun resolveToken(token: String): TrashEntry? {
        val trimmed = token.trim()
        if (trimmed.isBlank() || trimmed.contains('/') || trimmed.contains("..")) return null
        suspend fun cat(name: String) = channel.execute(
            DeviceExecRequest(argv = arrayOf("cat", "${dirFor(trimmed)}/$name"), timeoutMs = 10_000L)
        )
        val result = cat(MANIFEST_NAME).let { if (it.ok) it else cat(LEGACY_MANIFEST_NAME) }
        if (!result.ok) return null
        return runCatching {
            val o = Json.parseToJsonElement(result.stdout).let { it as? kotlinx.serialization.json.JsonObject }
                ?: return null
            fun str(key: String) = (o[key] as? kotlinx.serialization.json.JsonPrimitive)?.content
            TrashEntry(
                auditId = str("auditId") ?: return null,
                originalPath = str("originalPath") ?: return null,
                basename = str("basename") ?: return null,
                trashedAtMillis = (o["trashedAtMillis"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content?.toLongOrNull() ?: 0L
            )
        }.getOrNull()
    }

    internal companion object {
        /** 与 DevicePathPolicy.TRASH_ROOT 同源（单一常量，防两处漂移）。 */
        internal const val TRASH_ROOT_DIR = DevicePathPolicy.TRASH_ROOT

        /** 回收区清单的保留名（隐藏名；FileOpsRunner 对同名的待处理文件 fail-closed）。 */
        internal const val MANIFEST_NAME = ".dcp-manifest.json"

        /** 保留名引入前的清单名（只读兼容：升级前已进回收区的记录）。 */
        private const val LEGACY_MANIFEST_NAME = "manifest.json"
    }
}
