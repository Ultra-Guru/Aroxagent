package com.arox.agent.core.tools.builtin.phone

/**
 * # 逐应用规则 —— 模型与持久化编解码（不碰 / 每步确认 / 照常）
 *
 * 用户在「设置 → Coding 工位 → 手机操控 → 逐应用规则」里按应用包名设定
 * [PhoneAppRule]，由宿主（app 层的 SharedPreferences 仓储）持久化；工具层
 * **只读**——没有任何工具可以修改规则（模型不能放宽自己的约束），
 * `PhoneSystem {"app_rules": true}` 至多把它汇报给模型。
 *
 * 执行侧的裁决（系统类 > 不碰 > 每步确认 > 既有金融防线 > 照常）在
 * [PhoneActionGate]；持久化格式见 [PhoneAppRuleCodec]（纯函数，JVM 可单测）。
 */

/**
 * 单个应用的操控规则。
 *
 * @param code 持久化值（稳定，大小写不敏感解析见 [fromCode]）。
 */
enum class PhoneAppRule(val code: String) {
    /** 照常（默认）：沿用既有策略（受保护应用 / 金融组开关 / 密码交还）。 */
    NORMAL("NORMAL"),

    /** 每步确认：这个应用里的每一个动作步骤都要用户亲自允许一次。 */
    CONFIRM_EACH("CONFIRM_EACH"),

    /** 不碰：这个应用里从不执行动作（观察工具照常）。 */
    BLOCK("BLOCK");

    companion object {
        /** 持久化值解析（大小写不敏感；未知 / 空值一律折叠为 [NORMAL]——防御式 IO）。 */
        fun fromCode(raw: String?): PhoneAppRule {
            val code = raw?.trim()?.uppercase() ?: return NORMAL
            return entries.firstOrNull { it.code == code } ?: NORMAL
        }
    }
}

/**
 * 规则表 ↔ 一段文本（SharedPreferences 里的一行字符串）。
 *
 * 格式：每行「包名=规则码」，如 `com.tencent.mm=BLOCK`。「照常」不落盘——
 * 删除一条规则即回到照常，所以表里只会出现「不碰 / 每步确认」。解码对任何
 * 形状都不抛：不是整行「包名=规则码」的行、未知规则码一律跳过。
 */
object PhoneAppRuleCodec {

    /** 整行「包名=规则码」（包名只含字母 / 数字 / 下划线 / 点；两端空白容忍）。 */
    private val ENTRY = Regex("^\\s*([A-Za-z0-9_.]+)=([A-Za-z_]+)\\s*\\z")

    /** 编码：按键名排序（同一份规则表字节级稳定，便于比对与测试）；「照常」不落盘。 */
    fun encode(rules: Map<String, PhoneAppRule>): String =
        rules.entries
            .filter { it.value != PhoneAppRule.NORMAL && it.key.isNotBlank() }
            .sortedBy { it.key }
            .joinToString("\n") { "${it.key}=${it.value.code}" }

    /** 解码（防御式 IO）：null / 空串 = 没有规则；坏行 / 未知规则码跳过；照常条目丢弃。 */
    fun decode(raw: String?): Map<String, PhoneAppRule> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, PhoneAppRule>()
        raw.lineSequence().forEach { line ->
            val match = ENTRY.find(line) ?: return@forEach
            val rule = PhoneAppRule.fromCode(match.groupValues[2])
            val pkg = match.groupValues[1]
            if (pkg.isBlank() || rule == PhoneAppRule.NORMAL) return@forEach
            out[pkg] = rule
        }
        return out
    }
}
