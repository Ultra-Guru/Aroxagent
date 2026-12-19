package com.arox.agent.core.codetools.io

import java.io.File

/**
 * # FileReadLedger —— 「先读后改」的代码强制
 *
 * 提示词里反复写着「编辑前先读过目标文件」，此前却没有任何代码兑现
 * （[com.arox.agent.core.codetools.tools.CodeEditTool] 的描述甚至声称
 * 「运行时强制」）。本账本把这条纪律落到代码里：
 *
 * - 登记：[com.arox.agent.core.codetools.tools.CodeReadTool] 成功读取某个文件、[com.arox.agent.core.codetools.tools.CodeWriteTool] 与 [com.arox.agent.core.codetools.tools.CodeEditTool]
 *   成功写入某个文件后，记下该文件此刻的「修改时间 + 长度」戳；
 * - 查账：[com.arox.agent.core.codetools.tools.CodeEditTool] 改写既有文件、[com.arox.agent.core.codetools.tools.CodeWriteTool] 以 overwrite 覆盖既有
 *   文件之前查账——没有登记，或登记的戳与文件当前状态不一致（被 shell / Git /
 *   编辑器等其它途径改动过），一律拒绝并要求先 [com.arox.agent.core.codetools.tools.CodeRead]。
 *
 * 口径是「登记仍然新鲜」而不是「本会话读过」：进程级 LRU，上限 [MAX_ENTRIES]，
 * 不需要会话生命周期管理；文件被任何其它途径改动后登记自然失效。
 *
 * 时间戳粒度取决于文件系统（外部存储常见 2 秒粒度），所以戳里同时带长度：
 * 同一粒度窗口内长度变化的改动也能被识别。戳只用于判「是否变过」，不保证
 * 任何安全属性——它是防盲改的工程护栏，不是访问控制。
 */
object FileReadLedger {

    /** 进程内最多追踪的文件数（超出后淘汰最久未触碰的条目）。 */
    const val MAX_ENTRIES = 512

    private class Stamp(val modified: Long, val length: Long) {
        override fun equals(other: Any?): Boolean =
            other is Stamp && other.modified == modified && other.length == length

        override fun hashCode(): Int = (modified * 31 + length).toInt()

        override fun toString(): String = "$modified/$length"
    }

    private val lock = Any()

    /** 插入序即触碰序：命中时重新插入到末尾，队首即最久未触碰。 */
    private val entries = LinkedHashMap<String, Stamp>()

    /** 登记一次成功读取或写入（以文件当前状态为准）。 */
    fun mark(file: File) {
        synchronized(lock) {
            touch(file.canonicalPath, stampOf(file))
        }
    }

    /**
     * 该文件的登记是否仍然新鲜：读过（或经工具写过），且此后没有被改动。
     * 过期条目顺手清除。
     */
    fun isFresh(file: File): Boolean {
        synchronized(lock) {
            val key = file.canonicalPath
            val known = entries[key] ?: return false
            val current = stampOf(file)
            if (known != current) {
                entries.remove(key)
                return false
            }
            touch(key, known)
            return true
        }
    }

    /** 清空账本（测试与工作区切换用）。 */
    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    /** 当前登记条数（测试与诊断用）。 */
    fun size(): Int = synchronized(lock) { entries.size }

    private fun touch(key: String, stamp: Stamp) {
        entries.remove(key)
        entries[key] = stamp
        while (entries.size > MAX_ENTRIES) {
            val eldest = entries.keys.firstOrNull() ?: break
            entries.remove(eldest)
        }
    }

    private fun stampOf(file: File): Stamp = Stamp(file.lastModified(), file.length())
}
