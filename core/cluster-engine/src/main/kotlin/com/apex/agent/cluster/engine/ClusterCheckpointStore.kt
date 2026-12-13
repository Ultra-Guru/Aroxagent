package com.apex.agent.cluster.engine

import com.apex.agent.cluster.model.ClusterCheckpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.IOException

/**
 * 原子文件写入：先写 `.tmp` 再 renameTo 目标（方案 §9「原子写 = tmp + renameTo」）。
 * 任何一步失败都清理临时文件并返回 false，目标文件要么是旧的完整内容要么是新的完整内容。
 */
object ClusterAtomicFile {

    fun write(target: File, text: String): Boolean {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File(target.parentFile, target.name + TMP_SUFFIX)
        return try {
            tmp.writeText(text, Charsets.UTF_8)
            if (target.exists() && !target.delete()) {
                tmp.delete()
                return false
            }
            val renamed = tmp.renameTo(target)
            if (!renamed) tmp.delete()
            renamed
        } catch (e: IOException) {
            tmp.delete()
            false
        }
    }

    /** 读不到（不存在 / 读异常）返回 null；空文件返回空串 */
    fun read(target: File): String? = try {
        if (target.isFile) target.readText(Charsets.UTF_8) else null
    } catch (e: IOException) {
        null
    }

    suspend fun writeAsync(target: File, text: String): Boolean =
        withContext(Dispatchers.IO) { write(target, text) }

    suspend fun readAsync(target: File): String? = withContext(Dispatchers.IO) { read(target) }

    /** 文件名安全化：只保留字母数字与 _ . -，其余替换为 _，避免路径穿越 */
    fun safe(raw: String): String {
        val cleaned = raw.map { ch -> if (ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == '.') ch else '_' }
            .joinToString("")
        return cleaned.ifEmpty { "_" }
    }

    const val TMP_SUFFIX: String = ".tmp"
}

/**
 * 检查点存储（方案 §9：每相出口、每产物提交、每 30 s 三种时机写）。
 * 损坏的检查点读不出来就当没有（fail-closed），不半解析。
 */
class ClusterCheckpointStore(private val dir: File) {

    init {
        if (!dir.exists()) dir.mkdirs()
    }

    suspend fun save(checkpoint: ClusterCheckpoint): Boolean =
        ClusterAtomicFile.writeAsync(file(checkpoint.taskId, checkpoint.id), encode(checkpoint))

    /** 最新检查点（按 createdAt 取最大）；没有可读的即 null */
    suspend fun latest(taskId: String): ClusterCheckpoint? =
        withContext(Dispatchers.IO) { list(taskId).maxByOrNull { it.createdAt } }

    fun list(taskId: String): List<ClusterCheckpoint> {
        val prefix = ClusterAtomicFile.safe(taskId) + "-"
        val out = ArrayList<ClusterCheckpoint>()
        val files = dir.listFiles() ?: return out
        for (candidate in files.sortedBy { it.name }) {
            val name = candidate.name
            if (!name.startsWith(prefix) || !name.endsWith(SUFFIX)) continue
            val text = ClusterAtomicFile.read(candidate) ?: continue
            val decoded = runCatching { decode(text) }.getOrNull() ?: continue
            if (decoded.taskId == taskId) out += decoded
        }
        return out
    }

    fun file(taskId: String, checkpointId: String): File =
        File(dir, ClusterAtomicFile.safe(taskId) + "-" + ClusterAtomicFile.safe(checkpointId) + SUFFIX)

    private fun encode(checkpoint: ClusterCheckpoint): String =
        ClusterJson.json.encodeToString(ClusterCheckpoint.serializer(), checkpoint)

    private fun decode(text: String): ClusterCheckpoint =
        ClusterJson.json.decodeFromString(ClusterCheckpoint.serializer(), text)

    companion object {
        const val SUFFIX: String = ".json"
    }
}
