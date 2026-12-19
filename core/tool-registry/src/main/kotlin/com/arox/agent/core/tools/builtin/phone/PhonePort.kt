package com.arox.agent.core.tools.builtin.phone

/**
 * # PhonePort —— 手机操控的宿主端口
 *
 * 工具族只说「做什么」，端口负责「怎么做」：Android 实现组合无障碍服务
 * （语义点击 / 取树 / ACTION_SET_TEXT）、Root / Shizuku shell（`input`、
 * `cmd`、`settings`、`dumpsys`）与系统服务（包管理 / 电源 / 锁屏）。
 * 测试用 FakePort 驱动全部工具行为。
 *
 * 契约：
 * - [observe] 返回的编号只保证到下一次动作为止（动作后界面变化即失效）；
 * - 文本已脱敏（[SensitiveMasker] 在实现侧或编解码侧任一执行一次即可）；
 * - 所有方法不抛异常（失败折叠为 `success=false` + 可行动的 message）。
 */
interface PhonePort {
    /** 就绪状态。 */
    suspend fun readiness(): PhoneReadiness

    /** 当前前台包名（取不到返回 null）。 */
    suspend fun foregroundPackage(): String?

    /** 观察屏幕：带编号的元素快照。 */
    suspend fun observe(maxElements: Int): PhoneObservation

    /** 打开应用（显示名或包名；模糊匹配失败时给出候选）。 */
    suspend fun openApp(query: String): PhoneOpenResult

    /** 已安装的可启动应用（最多 [limit] 个，按显示名排序）。 */
    suspend fun listApps(limit: Int): List<PhoneAppInfo>

    /** 点击 / 长按坐标。 */
    suspend fun tap(x: Int, y: Int, long: Boolean): PhoneActionResult

    /** 滑动（像素坐标）。 */
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): PhoneActionResult

    /** 向当前聚焦的输入框输入文本（实现优先 ACTION_SET_TEXT，回落 `input text`）。 */
    suspend fun typeText(text: String, replace: Boolean): PhoneActionResult

    /** 按键。 */
    suspend fun pressKey(key: PhoneKey): PhoneActionResult

    /** 读取通知（只读）。 */
    suspend fun listNotifications(limit: Int): List<PhoneNotification>

    /**
     * 切换系统开关 / 调节亮度音量（白名单见 [PhoneToggle]）。
     * [state] = null 表示翻转；返回当前状态或失败原因。
     */
    suspend fun setSystem(toggle: PhoneToggle, state: Boolean?): PhoneActionResult

    /** 调节亮度（0..255）。 */
    suspend fun setBrightness(level: Int): PhoneActionResult

    /** 修复无障碍：经 Root / Shizuku 把本应用的AccessibilityService写回系统设置。 */
    suspend fun repairAccessibility(): PhoneActionResult

    // ── 逐应用规则（不碰 / 每步确认 / 照常）═══════════════════════════════
    // 以下是「只读 + 向用户要同意」两个口：工具层没有任何修改规则的入口，
    // 规则只能由用户在设置里改。裁决在 PhoneActionGate，这里只是宿主能力。

    /**
     * 用户的逐应用规则（包名 → 规则；只含「不碰 / 每步确认」条目，「照常」不落盘）。
     * 宿主实现读用户在设置里定的规则；默认空 = 全部照常。
     */
    suspend fun appRules(): Map<String, PhoneAppRule> = emptyMap()

    /** 宿主应用自身的包名（自己的界面永远只观察）；null = 未知。 */
    fun hostPackage(): String? = null

    /**
     * 逐动作确认（「每步确认」）：只有用户显式选择允许才返回 [PhoneConfirmResult.GRANTED]。
     * 超时 / 关闭弹窗 / 通道异常一律不是同意（沉默≠默许）。默认实现 = 无人可问，
     * 按拒绝收场——宿主没接确认通道时「每步确认」只会更严，不会更松。
     */
    suspend fun confirmStep(request: PhoneStepConfirmRequest): PhoneConfirmResult = PhoneConfirmResult.DENIED
}
