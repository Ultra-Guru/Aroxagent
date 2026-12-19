package com.arox.agent.core.engine

/**
 * # EditVerifyTracker —— 「改完要验证再收尾」的代码强制
 *
 * 提示词写着「Do not claim success you have not verified」「改完代码必须验证」，
 * 此前没有任何代码去看这件事：模型改完文件直接宣布完成是常见收场。
 * 本跟踪器记一个最小可判定的事实：
 *
 * - 本任务里最近一次成功的调用是不是「改文件」（[EDIT_TOOL_IDS]）；
 * - 改文件之后只要又有任何一次其它工具调用成功（回读、诊断、跑测试 / 构建、
 *   任何命令），就算「改动之后做过事情」，标记清零。
 *
 * 标记仍然挂着时模型想以纯文本收尾 → 主循环催促一次（见
 * [com.arox.agent.core.engine.EngineVerifyBeforeSuccessKt]），每任务至多一次；
 * 催促后仍然收尾 = 合法收尾。只跟踪工作区改写工具（CodeEdit / CodeWrite），
 * Agent 模式把「写文件」本身当交付物的任务不受影响。
 */
internal class EditVerifyTracker {

    private var pending = false

    /** 本任务是否已经催促过（每任务至多一次，防无限循环）。 */
    private var nudged = false

    /** 当前是否挂着「改动后没有任何其它成功调用」的标记。 */
    val hasUnverifiedEdits: Boolean
        get() = pending

    /** 每个已执行的工具调用结算一次。 */
    fun onToolCallOutcome(toolId: String, success: Boolean) {
        if (toolId in EDIT_TOOL_IDS) {
            if (success) pending = true
            return
        }
        if (success) pending = false
    }

    /**
     * 是否应当催促。返回 true 的同时记为已催促 —— 同一任务不会再返回 true。
     * 只在标记挂着时成立。
     */
    fun consumeNudge(): Boolean {
        if (!pending || nudged) return false
        nudged = true
        return true
    }

    /** 新任务开始：清空标记与催促记号。 */
    fun reset() {
        pending = false
        nudged = false
    }

    companion object {
        /** 会改动工作区文件的工具 id（改写与新建都算）。 */
        val EDIT_TOOL_IDS: Set<String> = setOf("CodeEdit", "CodeWrite")
    }
}
