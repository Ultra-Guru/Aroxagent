package com.arox.agent.phone

import android.content.Context
import com.arox.agent.core.logging.AppLogger
import com.arox.agent.core.logging.LogCategory
import com.arox.agent.core.tools.builtin.phone.PhoneAppRule
import com.arox.agent.core.tools.builtin.phone.PhoneAppRuleCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * # 逐应用规则仓储（不碰 / 每步确认 / 照常）
 *
 * 用户在「设置 → Coding 工位 → 手机操控 → 逐应用规则」里编辑，持久化在独立的
 * SharedPreferences 文件里——**刻意不进 AgentSettings JSON**：AgentSettingSet 这类
 * 自改工具够不着，规则只有用户能改（模型不能放宽自己的约束）。工具层经
 * [AndroidPhonePort.appRules] 只读消费，每次动作前现取（改设置即生效，无需重启）。
 *
 * 「照常」是默认态、不落盘：删除一条规则即回到照常，表里只会出现「不碰 /
 * 每步确认」。编解码是 core 的纯函数 [PhoneAppRuleCodec]；[Store] 抽象让语义
 * 可 JVM 单测（生产经 Context 构造，测试注入假实现——与 CommandPolicyStore 同款）。
 *
 * 写盘走 SharedPreferences.apply（内存态即时、落盘异步）：主线程绝不等磁盘。
 */
class PhoneAppRuleStore(private val store: Store) {

    /** 存储抽象：读写一整段文本（格式见 [PhoneAppRuleCodec]）。 */
    interface Store {
        fun load(): String?
        fun save(value: String)
    }

    /** 生产入口：独立 SharedPreferences 文件 `phone_app_rules`。 */
    constructor(context: Context) : this(PrefsStore(context))

    private class PrefsStore(context: Context) : Store {
        private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        override fun load(): String? = prefs.getString(KEY_RULES, null)
        override fun save(value: String) {
            prefs.edit().putString(KEY_RULES, value).apply()
        }
    }

    private val _rules = MutableStateFlow(decodeSafely(loadSafely()))

    /** 当前规则表（只含「不碰 / 每步确认」条目）；设置页与工具层共享同一份内存态。 */
    val rules: StateFlow<Map<String, PhoneAppRule>> = _rules.asStateFlow()

    /** 某个应用的规则（没有条目 = 照常）。 */
    fun ruleOf(packageName: String): PhoneAppRule =
        _rules.value[packageName.trim()] ?: PhoneAppRule.NORMAL

    /** 设定规则；「照常」= 删除该条（默认态不落盘）。空包名忽略。 */
    fun set(packageName: String, rule: PhoneAppRule) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return
        if (rule == PhoneAppRule.NORMAL) remove(pkg) else edit { put(pkg, rule) }
    }

    /** 删除规则 = 回到「照常」。 */
    fun remove(packageName: String) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return
        edit { remove(pkg) }
    }

    /**
     * 以最新快照为底做一次增量：先写盘成功，再发布内存态（写盘失败则内存态
     * 不变——设置页不会显示一条没落盘的规则）。
     */
    @Synchronized
    private fun edit(mutate: MutableMap<String, PhoneAppRule>.() -> Unit) {
        val next = _rules.value.toMutableMap().apply(mutate)
        if (next == _rules.value) return
        val saved = runCatching { store.save(PhoneAppRuleCodec.encode(next)) }
        if (saved.isFailure) {
            noteFailure("写盘", saved.exceptionOrNull())
            return
        }
        _rules.value = next
    }

    // ── 防御式 IO：读盘 / 解码的任何异常都折叠为「无规则」并留痕，不向上抛 ──

    private fun loadSafely(): String? =
        runCatching { store.load() }.getOrElse {
            noteFailure("读取", it)
            null
        }

    private fun decodeSafely(raw: String?): Map<String, PhoneAppRule> =
        runCatching { PhoneAppRuleCodec.decode(raw) }.getOrElse {
            noteFailure("解析", it)
            emptyMap()
        }

    private fun noteFailure(stage: String, error: Throwable?) {
        AppLogger.instance.warn(
            LogCategory.TOOL, LOG_TAG,
            "逐应用规则${stage}失败（${error?.let { it::class.java.simpleName } ?: "未知异常"}），" +
                "不向调用方抛出"
        )
    }

    companion object {
        internal const val PREFS_NAME = "phone_app_rules"
        internal const val KEY_RULES = "rules"
        private const val LOG_TAG = "PhoneAppRuleStore"
    }
}
