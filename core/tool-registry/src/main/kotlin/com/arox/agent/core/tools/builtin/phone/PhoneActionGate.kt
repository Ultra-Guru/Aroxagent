package com.arox.agent.core.tools.builtin.phone

/**
 * # Phone Action Gate —— 动作门的逐应用规则裁决（确定性代码，不靠提示词）
 *
 * 每个动作步骤（点击 / 长按 / 滑动 / 输入，以及批量脚本里的每一步；导航键
 * BACK / HOME / RECENTS / WAKE / NOTIFICATIONS 除外）执行前先解析前台应用，
 * 再按下面的优先级裁决——高优先级压过低优先级，后者永远放宽不了前者：
 *
 * | 优先级 | 规则 | 结果 |
 * | --- | --- | --- |
 * | 1 | 系统类（设置 / 权限 / 系统 UI / 安装器）与宿主自身界面 | 只观察，任何逐应用规则都放宽不了 |
 * | 2 | 逐应用「不碰」 | 拒绝（APP_BLOCKED） |
 * | 3 | 逐应用「每步确认」 | 用户允许这一次才放行（对金融组同样是用户的显式选择） |
 * | 4 | 既有防线：金融组开关 / 追加的不碰名单 / 未知前台 | 按原策略拒绝或放行 |
 * | 5 | 其余 | 照常 |
 *
 * 「每步确认」经 [PhonePort.confirmStep] 走宿主的既有同意通道；超时 / 关闭 /
 * 通道异常都不是同意（沉默≠默许）——[denyMessage] / [timeoutMessage] 给模型
 * 可行动的拒绝原因，PhoneRun 在首个拒绝处停下。
 */

/** 动作门裁决三态。 */
sealed interface PhoneActionVerdict {
    /** 放行。 */
    object Allowed : PhoneActionVerdict

    /** 拒绝；[reason] 原样回给模型。 */
    data class Refused(val reason: String) : PhoneActionVerdict

    /** 需要用户逐步确认（该应用被设为「每步确认」）。 */
    data class ConfirmRequired(val packageName: String, val appLabel: String) : PhoneActionVerdict
}

/** 逐动作确认请求（交给宿主弹窗展示）。 */
data class PhoneStepConfirmRequest(
    val packageName: String,
    val appLabel: String,
    /** 动作描述（如 `tap (540,1200)`、`type "你好"`、`key ENTER`）。 */
    val actionLabel: String,
    /** 等待用户作答的时限（ms）。 */
    val timeoutMs: Long
)

/** 宿主对一次逐动作确认的答复：只有 [GRANTED] 算同意。 */
enum class PhoneConfirmResult {
    GRANTED,
    DENIED,
    TIMED_OUT
}

object PhoneActionGate {

    /** 等待用户确认的时限（ms）：30 秒内未选择 = 未同意（与业界同类一致）。 */
    const val CONFIRM_TIMEOUT_MS = 30_000L

    /**
     * 裁决前台应用里的一次动作（纯函数）。优先级见类注释；[appLabel] 只用于
     * 拒绝 / 确认文案，取不到显示名时传包名。
     */
    fun adjudicate(
        foregroundPackage: String?,
        appLabel: String,
        config: PhoneSafetyConfig,
        appRules: Map<String, PhoneAppRule>
    ): PhoneActionVerdict {
        val pkg = foregroundPackage?.trim()?.takeIf { it.isNotBlank() }
            ?: return PhoneActionVerdict.Refused(PhoneSafetyPolicy.UNKNOWN_MESSAGE)
        // 1. 系统类与宿主自身：永远只观察——规则放宽不了
        if (PhoneSafetyPolicy.isAlwaysProtected(pkg, config)) {
            return PhoneActionVerdict.Refused(PhoneSafetyPolicy.protectedMessage(pkg, config))
        }
        // 2 / 3. 逐应用规则压过金融组默认（用户对该应用的显式选择更具体）
        when (appRules[pkg]) {
            PhoneAppRule.BLOCK ->
                return PhoneActionVerdict.Refused(blockedMessage(pkg, appLabel))
            PhoneAppRule.CONFIRM_EACH ->
                return PhoneActionVerdict.ConfirmRequired(pkg, display(pkg, appLabel))
            PhoneAppRule.NORMAL, null -> Unit
        }
        // 4 / 5. 既有防线原样保留：金融组开关 / 追加的不碰名单
        val legacy = PhoneSafetyPolicy.decideAction(pkg, config)
        return if (legacy.success) {
            PhoneActionVerdict.Allowed
        } else {
            PhoneActionVerdict.Refused(legacy.message)
        }
    }

    /** 「不碰」的统一拒绝文案（动作工具原样回给模型）。 */
    fun blockedMessage(packageName: String, appLabel: String): String {
        val app = display(packageName, appLabel)
        return "APP_BLOCKED: 这个应用被用户设为「不碰」（$app）——按用户的逐应用规则，" +
            "不会在这里执行任何操作。你可以继续用 PhoneScreen 观察并在旁边说明，" +
            "需要完成的步骤请告诉用户；只有用户能在「设置 → Coding 工位 → 手机操控 → " +
            "逐应用规则」里修改或删除这条规则，任何工具都改不了。"
    }

    /** 用户点了拒绝（或关闭了弹窗 / 返回了未知选项）：这一步没有执行。 */
    fun denyMessage(request: PhoneStepConfirmRequest): String =
        "CONFIRM_DENIED: 用户没有允许这一步（${request.actionLabel}；" +
            "应用 ${display(request.packageName, request.appLabel)} 被设为「每步确认」）。这一步没有执行。" +
            "不要自行重复尝试——先问用户想怎么做，或改用其他方案；观察类工具不受影响。"

    /** 等待确认超时：未作答不是同意，这一步没有执行。 */
    fun timeoutMessage(request: PhoneStepConfirmRequest): String =
        "CONFIRM_TIMEOUT: 等待用户确认超时——${request.timeoutMs / 1000} 秒内未作答" +
            "（${request.actionLabel}；应用 ${display(request.packageName, request.appLabel)} 被设为「每步确认」）。" +
            "未作答不算同意，这一步没有执行。请确认用户在场后再试一次，或把这一步交给用户亲自完成。"

    /**
     * 规则汇报（`PhoneSystem {"app_rules": true}`，只读）：给模型看的清单。
     * 只有用户能改规则——没有任何工具可以写入。
     */
    fun report(rules: Map<String, PhoneAppRule>): String {
        val entries = rules.entries
            .filter { it.value != PhoneAppRule.NORMAL }
            .sortedBy { it.key }
        if (entries.isEmpty()) {
            return "App rules: none — every app follows the defaults " +
                "(system settings, permission pages, installers and this app itself are always observe-only; " +
                "payment and finance apps are observe-only unless the user unlocked them)."
        }
        return "App rules (${entries.size} restricted):\n" +
            entries.joinToString("\n") { "  ${it.value.code} — ${it.key}" } +
            "\nBLOCK = the agent never acts inside that app (observation still works); " +
            "CONFIRM_EACH = the user must allow every single step, and no answer within the time limit means not done." +
            "\nOnly the user can change these rules (设置 → Coding 工位 → 手机操控 → 逐应用规则); there is no tool for it."
    }

    private fun display(packageName: String, appLabel: String): String =
        if (appLabel.isBlank() || appLabel == packageName) packageName else "$appLabel ($packageName)"
}
