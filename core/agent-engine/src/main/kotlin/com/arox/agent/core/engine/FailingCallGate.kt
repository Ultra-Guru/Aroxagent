package com.arox.agent.core.engine

/**
 * # FailingCallGate —— 「同一条失败调用不再重放」的代码强制
 *
 * 提示词写着「不要原样重试失败的命令」，此前只有事后注入一段换路提示的文字，
 * 被点名的调用照样每次都执行——失败的命令、带破坏性的重放都真真切切跑了一遍。
 * 本闸门在执行**之前**判定：
 *
 * - 自上一次任何工具调用成功以来，同一条调用（工具 id + 实参完全相同）已失败
 *   [maxIdenticalFailures] 次 → 再来时不执行，直接回一条结构化失败；
 * - 任何一次成功都会清空连败计数（环境可能已经变了，允许重试）；
 * - 只读 / 幂等工具不经此门（轮询、等待类的重复调用是合法的），由调用方按
 *   [com.arox.agent.core.tools.ToolAnnotations.retrySafe] 决定是否送入本门。
 *
 * 纯状态机：不依赖工具注册表，也不做 I/O。线程安全（并行工具批下 screen 与
 * record 来自不同协程）。
 */
internal class FailingCallGate {

    private val lock = Any()

    private var maxIdenticalFailures: Int = DEFAULT_MAX_IDENTICAL_FAILURES

    /** 连败窗口：调用签名 → 失败次数。任何一次成功清空整个窗口。 */
    private val failures = LinkedHashMap<String, Int>()

    /** 本任务被闸门拦下的调用次数（诊断用）。 */
    var blockedCount: Int = 0
        private set

    /**
     * 放行判定。返回 null = 放行；否则返回写给模型的拦截文案（调用方不再执行
     * 该调用，直接把文案当作失败结果交给收尾流程）。
     */
    fun screen(toolId: String, arguments: String): String? = synchronized(lock) {
        val count = failures[keyOf(toolId, arguments)] ?: return null
        if (count < maxIdenticalFailures) return null
        blockedCount++
        blockMessage(toolId, count)
    }

    /** 每个已执行（或已被拦下）的逻辑调用结算一次。 */
    fun record(toolId: String, arguments: String, success: Boolean) {
        synchronized(lock) {
            if (success) {
                failures.clear()
                return
            }
            val key = keyOf(toolId, arguments)
            failures[key] = (failures[key] ?: 0) + 1
            // 连败窗口内最多记 [MAX_TRACKED] 个不同签名（超出丢弃最旧的），防止无界增长。
            while (failures.size > MAX_TRACKED) {
                val eldest = failures.keys.firstOrNull() ?: break
                failures.remove(eldest)
            }
        }
    }

    /** 新任务开始：清空连败窗口并取用新的阈值。 */
    fun reset(maxIdenticalFailures: Int) {
        synchronized(lock) {
            this.maxIdenticalFailures = maxIdenticalFailures
            failures.clear()
            blockedCount = 0
        }
    }

    /** 当前连败窗口里的签名数（诊断与测试用）。 */
    fun trackedCount(): Int = synchronized(lock) { failures.size }

    private fun keyOf(toolId: String, arguments: String): String = "$toolId\u0000${arguments.trim()}"

    private fun blockMessage(toolId: String, count: Int): String =
        "Error: repeated failure: this exact call to $toolId (identical arguments) already failed " +
            "$count times since anything last succeeded, so it was NOT executed again. " +
            "Do not retry it unchanged: read the error output above, fix the cause " +
            "(path / arguments / permission / missing prerequisite), use a different tool or " +
            "different arguments, or report the blocker to the user."

    companion object {
        /** 默认阈值：同一条调用失败两次后，第三次不再执行。 */
        const val DEFAULT_MAX_IDENTICAL_FAILURES = 2
        private const val MAX_TRACKED = 64
    }
}
