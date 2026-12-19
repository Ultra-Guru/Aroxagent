package com.arox.agent.core.tools.builtin.phone

/**
 * # Phone Safety Policy —— 手机操控的确定性安全策略
 *
 * 与确认弹窗（权限门）正交：权限门回答「能不能调用这个工具」，本策略回答
 * 「在当前前台应用里允许做什么」。规则是确定性白 / 黑名单，全部可单测：
 *
 * | 区域 | 判定 | 允许 |
 * | --- | --- | --- |
 * | OPEN | 普通应用 | 观察 + 全部动作 |
 * | PROTECTED | 支付 / 银行 / 证券类应用、系统设置与权限页、系统 UI | 仅观察；动作一律交还用户 |
 * | UNKNOWN | 取不到前台（无障碍未就绪等） | 动作需先成功观察一次（[requireObservation]） |
 *
 * 支付类与系统设置默认「不碰」（业界同类的默认口径：支付、密码、验证码、
 * 系统设置由用户亲自操作），用户可在设置里显式放开敏感应用
 * （[PhoneSafetyConfig.allowSensitiveApps]）；密码框另有独立防线（[PhoneType]
 * 拒绝向 password 元素输入）。
 *
 * 逐应用规则（不碰 / 每步确认 / 照常）叠加在本策略之上，裁决在
 * [PhoneActionGate]：系统类与宿主自身永远压过逐应用规则，金融组默认可以被
 * 用户对该应用的显式「每步确认」覆盖。
 */
data class PhoneSafetyConfig(
    /** 显式放开支付 / 银行 / 证券类应用（系统设置与权限页永远保护）。 */
    val allowSensitiveApps: Boolean = false,
    /** 用户追加的「不碰」包名。 */
    val extraBlockedPackages: Set<String> = emptySet(),
    /**
     * 宿主应用自身的包名：自己的界面（设置 / 开关 / 逐应用规则）属于「永远只
     * 观察」的一类——否则 Agent 可以经点按自己的设置页放宽约束；null = 未知。
     */
    val hostPackage: String? = null
) {
    companion object {
        val DEFAULT = PhoneSafetyConfig()

        /** 永远保护的系统组件（设置 / 权限 / 系统 UI / 安装器）。 */
        val SYSTEM_PROTECTED: Set<String> = setOf(
            "com.android.settings",
            "com.android.systemui",
            "com.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.certinstaller",
            "com.android.keychain",
            "com.android.vending.billing.InAppBillingService"
        )

        /** 默认不碰的支付 / 银行 / 证券类应用（放开开关只影响这一组）。 */
        val SENSITIVE_APPS: Set<String> = setOf(
            "com.eg.android.AlipayGphone",
            "com.unionpay",
            "com.icbc",
            "com.chinamworld.main",
            "com.cmbchina.cc",
            "com.bankcomm.Bankcomm",
            "com.android.bankabc",
            "com.cib.cibmb",
            "com.cebbank.mobile.cemb",
            "com.pingan.paces.ccms",
            "com.spdbccc.app",
            "com.citicbank.mobilebank",
            "com.psbc.mobilebank",
            "com.cmbc.mobile.mbank",
            "com.hxb.mobile.client",
            "com.cgbchina.xpt",
            "com.noahfund",
            "com.hexin.plat.android",
            "com.xueqiu.android",
            "com.tdx",
            "com.eastmoney.android.berlin",
            "com.tencent.mm"
        )
    }
}

/** 区域判定结果。 */
enum class PhoneZone {
    /** 普通应用：观察 + 动作。 */
    OPEN,

    /** 受保护应用：只观察，动作交还用户。 */
    PROTECTED,

    /** 取不到前台：动作前必须先有一次成功观察。 */
    UNKNOWN
}

object PhoneSafetyPolicy {

    /** 受保护区域的统一交还文案（动作工具原样回给模型）。 */
    const val PROTECTED_MESSAGE =
        "PROTECTED_APP: 这个应用受保护（支付 / 金融 / 系统设置），按安全策略交还用户亲自操作。" +
            "你可以继续用 PhoneScreen 观察并在旁边给出说明；需要用户完成的步骤请明确告诉用户。"

    /** 宿主自身界面的交还文案：Agent 不在自己的应用里点按（设置与规则只能由用户修改）。 */
    const val HOST_APP_MESSAGE =
        "PROTECTED_APP: 这是 Apex Agent 自己的界面——Agent 不在自己的应用里点按，" +
            "设置、开关与逐应用规则只能由用户亲自修改。你可以用 PhoneScreen 观察并告诉用户该点哪里。"

    /** 未知前台的交还文案。 */
    const val UNKNOWN_MESSAGE =
        "UNKNOWN_FOREGROUND: 取不到当前前台应用（无障碍未就绪或屏幕锁定）。" +
            "先用 PhoneStatus / PhoneScreen 确认就绪状态。"

    /**
     * 永远只观察的一类：系统组件（设置 / 权限 / 系统 UI / 安装器）与宿主自身。
     * 逐应用规则、金融开关都放宽不了这一类（[PhoneActionGate] 的最高优先级）。
     */
    fun isAlwaysProtected(packageName: String, config: PhoneSafetyConfig = PhoneSafetyConfig.DEFAULT): Boolean =
        packageName in PhoneSafetyConfig.SYSTEM_PROTECTED ||
            (config.hostPackage != null && packageName == config.hostPackage)

    /** 受保护区域的交还文案（宿主自身给更具体的指引）。 */
    fun protectedMessage(packageName: String, config: PhoneSafetyConfig = PhoneSafetyConfig.DEFAULT): String =
        if (config.hostPackage != null && packageName == config.hostPackage) HOST_APP_MESSAGE else PROTECTED_MESSAGE

    /** 判定前台应用所在区域。 */
    fun zoneOf(foregroundPackage: String?, config: PhoneSafetyConfig = PhoneSafetyConfig.DEFAULT): PhoneZone {
        val pkg = foregroundPackage?.trim()?.takeIf { it.isNotBlank() } ?: return PhoneZone.UNKNOWN
        if (isAlwaysProtected(pkg, config)) return PhoneZone.PROTECTED
        if (!config.allowSensitiveApps && pkg in PhoneSafetyConfig.SENSITIVE_APPS) return PhoneZone.PROTECTED
        if (pkg in config.extraBlockedPackages) return PhoneZone.PROTECTED
        return PhoneZone.OPEN
    }

    /** 动作是否放行；不放行时给出原因（逐应用规则的裁决见 [PhoneActionGate.adjudicate]）。 */
    fun decideAction(foregroundPackage: String?, config: PhoneSafetyConfig = PhoneSafetyConfig.DEFAULT): PhoneActionResult {
        val pkg = foregroundPackage?.trim()?.takeIf { it.isNotBlank() }
            ?: return PhoneActionResult(false, UNKNOWN_MESSAGE)
        return when (zoneOf(pkg, config)) {
            PhoneZone.OPEN -> PhoneActionResult(true, "allowed")
            PhoneZone.PROTECTED -> PhoneActionResult(false, protectedMessage(pkg, config))
            PhoneZone.UNKNOWN -> PhoneActionResult(false, UNKNOWN_MESSAGE)
        }
    }
}
