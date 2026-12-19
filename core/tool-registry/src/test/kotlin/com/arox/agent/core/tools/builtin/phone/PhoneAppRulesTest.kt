package com.arox.agent.core.tools.builtin.phone

import com.arox.agent.core.tools.AgentTool
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 逐应用规则（不碰 / 每步确认 / 照常）行为单测（FakePort 驱动，纯 JVM）：
 * 裁决优先级、BLOCK 拒动作但放行观察、「每步确认」的三种收场、导航键豁免、
 * PhoneRun 逐步应用并在首个拒绝处停下、宿主自身界面永远只观察。
 */
class PhoneAppRulesTest {

    private class FakePhonePort : PhonePort {
        var state = PhoneReadiness(accessibilityEnabled = true, screenOn = true, locked = false, privilege = "SHIZUKU")
        var pkg = "com.example.notes"
        var elements = mutableListOf<PhoneElement>()
        var afterAction: (() -> Unit)? = null
        val taps = mutableListOf<String>()
        val swipes = mutableListOf<String>()
        val typed = mutableListOf<String>()
        val keys = mutableListOf<PhoneKey>()
        var rules: Map<String, PhoneAppRule> = emptyMap()
        var host: String? = null

        /** 按序答复逐动作确认；脚本用尽后一律拒绝（沉默≠默许）。 */
        val confirmScript = mutableListOf<PhoneConfirmResult>()
        val confirmRequests = mutableListOf<PhoneStepConfirmRequest>()

        override suspend fun readiness(): PhoneReadiness = state

        override suspend fun foregroundPackage(): String? = pkg

        override suspend fun observe(maxElements: Int): PhoneObservation =
            PhoneObservation(1080, 2400, pkg, "笔记", elements, false, emptyList(), capturedAt = 1_000L)

        override suspend fun openApp(query: String): PhoneOpenResult = PhoneOpenResult.Opened(pkg, "笔记")

        override suspend fun listApps(limit: Int): List<PhoneAppInfo> = emptyList()

        override suspend fun tap(x: Int, y: Int, long: Boolean): PhoneActionResult {
            taps += "$x,$y"
            afterAction?.invoke()
            return PhoneActionResult(true, "ok")
        }

        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): PhoneActionResult {
            swipes += "$x1,$y1->$x2,$y2"
            return PhoneActionResult(true, "ok")
        }

        override suspend fun typeText(text: String, replace: Boolean): PhoneActionResult {
            typed += text
            return PhoneActionResult(true, "ok")
        }

        override suspend fun pressKey(key: PhoneKey): PhoneActionResult {
            keys += key
            return PhoneActionResult(true, "ok")
        }

        override suspend fun listNotifications(limit: Int): List<PhoneNotification> = emptyList()

        override suspend fun setSystem(toggle: PhoneToggle, state: Boolean?): PhoneActionResult =
            PhoneActionResult(true, "1")

        override suspend fun setBrightness(level: Int): PhoneActionResult = PhoneActionResult(true, "$level")

        override suspend fun repairAccessibility(): PhoneActionResult = PhoneActionResult(true, "ok")

        override suspend fun appRules(): Map<String, PhoneAppRule> = rules

        override fun hostPackage(): String? = host

        override suspend fun confirmStep(request: PhoneStepConfirmRequest): PhoneConfirmResult {
            confirmRequests += request
            return if (confirmScript.isEmpty()) PhoneConfirmResult.DENIED else confirmScript.removeAt(0)
        }
    }

    private class Rig(port: FakePhonePort, safety: PhoneSafetyConfig = PhoneSafetyConfig.DEFAULT) {
        val port = port
        val session = PhoneSession(enabled = { true })
        val controller = PhoneController(port, session, safetyConfig = { safety }, settleMs = 0)
        val screen: AgentTool = PhoneScreenTool(controller)
        val status: AgentTool = PhoneStatusTool(controller)
        val tap: AgentTool = PhoneTapTool(controller)
        val swipe: AgentTool = PhoneSwipeTool(controller)
        val type: AgentTool = PhoneTypeTool(controller)
        val key: AgentTool = PhoneKeyTool(controller)
        val run: AgentTool = PhoneRunTool(controller)
        val open: AgentTool = PhoneOpenTool(controller)
        val wait: AgentTool = PhoneWaitTool(controller)
        val system: AgentTool = PhoneSystemTool(controller)
    }

    private fun refused(reason: String): PhoneActionVerdict.Refused = PhoneActionVerdict.Refused(reason)

    // ── 裁决优先级（纯函数）──────────────────────────────────────────────

    @Test
    fun `system class protection beats every per-app rule`() {
        val settings = "com.android.settings"
        // 设成「照常」或「每步确认」都放宽不了系统类
        assertEquals(
            refused(PhoneSafetyPolicy.PROTECTED_MESSAGE),
            PhoneActionGate.adjudicate(settings, "设置", PhoneSafetyConfig(), mapOf(settings to PhoneAppRule.NORMAL))
        )
        val withConfirm = PhoneActionGate.adjudicate(
            settings, "设置", PhoneSafetyConfig(), mapOf(settings to PhoneAppRule.CONFIRM_EACH)
        )
        assertTrue("系统类不走逐动作确认，直接拒绝", withConfirm is PhoneActionVerdict.Refused)
        // 系统类压过「不碰」：报的是受保护而不是逐应用规则
        assertEquals(
            refused(PhoneSafetyPolicy.PROTECTED_MESSAGE),
            PhoneActionGate.adjudicate(settings, "设置", PhoneSafetyConfig(), mapOf(settings to PhoneAppRule.BLOCK))
        )
    }

    @Test
    fun `block beats the finance switch and confirm-each beats the finance default`() {
        val notes = "com.example.notes"
        val bank = "com.eg.android.AlipayGphone"
        val block = mapOf(notes to PhoneAppRule.BLOCK)
        assertEquals(
            refused(PhoneActionGate.blockedMessage(notes, notes)),
            PhoneActionGate.adjudicate(notes, notes, PhoneSafetyConfig(), block)
        )
        // 金融类即便用户已放开总开关，「不碰」仍然拒绝
        val bankBlock = mapOf(bank to PhoneAppRule.BLOCK)
        val blockedBank = PhoneActionGate.adjudicate(bank, "支付宝", PhoneSafetyConfig(allowSensitiveApps = true), bankBlock)
        assertTrue(blockedBank is PhoneActionVerdict.Refused)
        assertTrue((blockedBank as PhoneActionVerdict.Refused).reason.startsWith("APP_BLOCKED"))
        // 金融类默认只观察；显式「每步确认」= 用户的逐步放行（即使总开关未开）
        assertEquals(
            PhoneActionVerdict.ConfirmRequired(bank, "支付宝 ($bank)"),
            PhoneActionGate.adjudicate(bank, "支付宝", PhoneSafetyConfig(), mapOf(bank to PhoneAppRule.CONFIRM_EACH))
        )
        assertEquals(
            refused(PhoneSafetyPolicy.PROTECTED_MESSAGE),
            PhoneActionGate.adjudicate(bank, "支付宝", PhoneSafetyConfig(), emptyMap())
        )
        assertEquals(PhoneActionVerdict.Allowed, PhoneActionGate.adjudicate(bank, "支付宝", PhoneSafetyConfig(allowSensitiveApps = true), emptyMap()))
        // 普通应用默认照常
        assertEquals(PhoneActionVerdict.Allowed, PhoneActionGate.adjudicate(notes, "笔记", PhoneSafetyConfig(), emptyMap()))
    }

    @Test
    fun `existing defenses stay intact below the per-app rules`() {
        // 追加的不碰名单仍然生效
        val extra = PhoneSafetyConfig(extraBlockedPackages = setOf("com.example.secret"))
        assertEquals(
            refused(PhoneSafetyPolicy.PROTECTED_MESSAGE),
            PhoneActionGate.adjudicate("com.example.secret", "secret", extra, emptyMap())
        )
        // 取不到前台：拒绝并指引自检
        assertEquals(
            refused(PhoneSafetyPolicy.UNKNOWN_MESSAGE),
            PhoneActionGate.adjudicate(null, "", PhoneSafetyConfig(), emptyMap())
        )
        assertEquals(
            refused(PhoneSafetyPolicy.UNKNOWN_MESSAGE),
            PhoneActionGate.adjudicate("  ", "", PhoneSafetyConfig(), emptyMap())
        )
        // 显式「照常」的条目与没有条目等价
        assertEquals(
            PhoneActionVerdict.Allowed,
            PhoneActionGate.adjudicate("com.example.notes", "笔记", PhoneSafetyConfig(), mapOf("com.example.notes" to PhoneAppRule.NORMAL))
        )
    }

    // ── 不碰：拒动作、放观察 ──────────────────────────────────────────

    @Test
    fun `block refuses every action but screen and status still work`() = runTest {
        val port = FakePhonePort()
        val rig = Rig(port)
        port.rules = mapOf(port.pkg to PhoneAppRule.BLOCK)
        assertTrue(rig.tap.execute("""{"x":10,"y":20}""").startsWith("APP_BLOCKED"))
        assertTrue(rig.tap.execute("""{"x":10,"y":20,"long":true}""").startsWith("APP_BLOCKED"))
        assertTrue(rig.swipe.execute("""{"direction":"up"}""").startsWith("APP_BLOCKED"))
        val typedOut = rig.type.execute("""{"text":"你好"}""")
        assertTrue(typedOut, typedOut.startsWith("APP_BLOCKED"))
        assertTrue(rig.key.execute("""{"key":"ENTER"}""").startsWith("APP_BLOCKED"))
        assertEquals("拒绝时零动作", 0, port.taps.size + port.swipes.size + port.typed.size + port.keys.size)
        // 「不碰」不是「每步确认」：不向用户发确认请求
        assertEquals(0, port.confirmRequests.size)
        // 观察照常（不碰的应用只读）
        val screen = rig.screen.execute("{}")
        assertTrue(screen, screen.contains("笔记 (com.example.notes)"))
        assertTrue(rig.status.execute("{}").contains("Ready: yes"))
        // 拒绝说明：哪条规则拦的、用户去哪里改
        assertTrue(typedOut, typedOut.contains("「不碰」") && typedOut.contains("逐应用规则"))
    }

    // ── 每步确认：一动作一问 ──────────────────────────────────────────

    @Test
    fun `confirm each asks once per action and proceeds when the user allows`() = runTest {
        val port = FakePhonePort()
        val rig = Rig(port)
        port.rules = mapOf(port.pkg to PhoneAppRule.CONFIRM_EACH)
        port.confirmScript += PhoneConfirmResult.GRANTED
        port.confirmScript += PhoneConfirmResult.GRANTED
        val tapOut = rig.tap.execute("""{"x":10,"y":20}""")
        assertTrue(tapOut, tapOut.contains("tap (10,20) ok"))
        val typeOut = rig.type.execute("""{"text":"你好"}""")
        // 没有聚焦输入框时返回体带提示（note），动作照常执行
        assertTrue(typeOut, typeOut.contains("type 2 chars (no focused input detected) ok"))
        assertEquals("两个动作各问一次", 2, port.confirmRequests.size)
        assertEquals(listOf("10,20"), port.taps)
        assertEquals(listOf("你好"), port.typed)

        val first = port.confirmRequests[0]
        assertEquals("com.example.notes", first.packageName)
        // 第一次点击前还没有观察：显示名回落到包名
        assertEquals("com.example.notes", first.appLabel)
        assertEquals("tap (10,20)", first.actionLabel)
        assertEquals(PhoneActionGate.CONFIRM_TIMEOUT_MS, first.timeoutMs)
        // 输入步骤先观察（密码判定）→ 弹窗里带显示名（显示名 + 包名）；并给出输入预览
        assertEquals("笔记 (com.example.notes)", port.confirmRequests[1].appLabel)
        assertEquals("type \"你好\"", port.confirmRequests[1].actionLabel)
    }

    @Test
    fun `confirm each refuses on deny and on timeout without acting`() = runTest {
        val port = FakePhonePort()
        val rig = Rig(port)
        port.rules = mapOf(port.pkg to PhoneAppRule.CONFIRM_EACH)
        port.confirmScript += PhoneConfirmResult.DENIED
        val denied = rig.tap.execute("""{"x":10,"y":20}""")
        assertTrue(denied, denied.startsWith("CONFIRM_DENIED"))
        assertTrue(denied, denied.contains("tap (10,20)") && denied.contains("com.example.notes"))
        port.confirmScript += PhoneConfirmResult.TIMED_OUT
        val timedOut = rig.tap.execute("""{"x":11,"y":21}""")
        assertTrue(timedOut, timedOut.startsWith("CONFIRM_TIMEOUT"))
        assertTrue(timedOut, timedOut.contains("${PhoneActionGate.CONFIRM_TIMEOUT_MS / 1000} 秒"))
        // 宿主没有答复（脚本用尽）：同样按拒绝，绝不放行
        val unanswered = rig.tap.execute("""{"x":12,"y":22}""")
        assertTrue(unanswered, unanswered.startsWith("CONFIRM_DENIED"))
        assertEquals("三次都没有执行", 0, port.taps.size)
        assertEquals("每个动作各问一次（重试也是新的一次）", 3, port.confirmRequests.size)
    }

    @Test
    fun `confirm each hands password fields to the user before asking`() = runTest {
        val port = FakePhonePort()
        val rig = Rig(port)
        port.rules = mapOf(port.pkg to PhoneAppRule.CONFIRM_EACH)
        port.elements = mutableListOf(
            PhoneElement(
                index = 0, text = "", description = "", resourceId = "com.example.notes:id/pin",
                className = "android.widget.EditText", centerX = 540, centerY = 500, width = 300, height = 90,
                clickable = true, editable = true, scrollable = false, password = true, enabled = true, focused = true
            )
        )
        val out = rig.type.execute("""{"text":"123456"}""")
        assertTrue(out, out.startsWith("PASSWORD_HANDOFF"))
        assertEquals("密码交还优先于逐步确认：既不问也不输入", 0, port.confirmRequests.size + port.typed.size)
    }

    // ── 导航豁免 ──────────────────────────────────────────────────────

    @Test
    fun `navigation keys stay exempt inside a blocked app and never ask`() = runTest {
        val port = FakePhonePort()
        val rig = Rig(port)
        port.rules = mapOf(port.pkg to PhoneAppRule.BLOCK)
        for (name in listOf("BACK", "HOME", "RECENTS", "WAKE", "NOTIFICATIONS")) {
            assertTrue(name, rig.key.execute("""{"key":"$name"}""").contains("key $name ok"))
        }
        assertTrue(rig.key.execute("""{"key":"ENTER"}""").startsWith("APP_BLOCKED"))
        assertTrue(rig.key.execute("""{"key":"VOLUME_UP"}""").startsWith("APP_BLOCKED"))
        assertEquals(
            listOf(PhoneKey.BACK, PhoneKey.HOME, PhoneKey.RECENTS, PhoneKey.WAKE, PhoneKey.NOTIFICATIONS),
            port.keys
        )
        // 「每步确认」同样豁免导航键：不问、直接执行
        port.rules = mapOf(port.pkg to PhoneAppRule.CONFIRM_EACH)
        assertTrue(rig.key.execute("""{"key":"BACK"}""").contains("key BACK ok"))
        assertEquals(0, port.confirmRequests.size)
    }

    // ── 批量脚本 ──────────────────────────────────────────────────────

    @Test
    fun `phone run asks once per step and stops at the first refusal`() = runTest {
        val port = FakePhonePort()
        val rig = Rig(port)
        port.rules = mapOf(port.pkg to PhoneAppRule.CONFIRM_EACH)
        // 第 1 步允许 → 执行；第 2 步拒绝 → 停下；第 3 步不再问也不再执行
        port.confirmScript += PhoneConfirmResult.GRANTED
        port.confirmScript += PhoneConfirmResult.DENIED
        val out = rig.run.execute(
            """{"steps":[{"action":"tap","x":10,"y":20},{"action":"type","text":"你好"},""" +
                """{"action":"tap","x":30,"y":40}]}"""
        )
        assertTrue(out, out.contains("1 tap: tap (10,20) ok"))
        assertTrue(out, out.contains("2 type: STOPPED — CONFIRM_DENIED"))
        assertFalse("拒绝之后的步骤不执行", out.contains("3 tap: tap"))
        assertEquals(listOf("10,20"), port.taps)
        assertEquals(0, port.typed.size)
        assertEquals("每一步各问一次，问到拒绝为止", 2, port.confirmRequests.size)
        assertEquals(listOf("tap (10,20)", "type \"你好\""), port.confirmRequests.map { it.actionLabel })
    }

    @Test
    fun `phone run re-checks the live foreground before every step`() = runTest {
        val port = FakePhonePort()
        val rig = Rig(port)
        // 起始应用照常；第一步之后前台换成一个「不碰」的应用
        val bank = "com.example.bank"
        port.rules = mapOf(bank to PhoneAppRule.BLOCK)
        port.afterAction = { port.pkg = bank }
        val out = rig.run.execute(
            """{"steps":[{"action":"tap","x":10,"y":20},{"action":"tap","x":30,"y":40},""" +
                """{"action":"tap","x":50,"y":60}]}"""
        )
        assertTrue(out, out.contains("1 tap: tap (10,20) ok"))
        assertTrue(out, out.contains("2 tap: STOPPED — APP_BLOCKED"))
        // 会话里还留着第一步之后的「照常」应用观察——裁决按端口的实时前台，不按旧快照
        assertEquals("不碰的应用里零点击", 1, port.taps.size)
        assertEquals(0, port.confirmRequests.size)
    }

    // ── 宿主自身界面 / 非应用内动作 / 只读汇报 ───────────────────────────

    private fun button(text: String) = PhoneElement(
        index = 0, text = text, description = "", resourceId = "com.example.notes:id/send",
        className = "android.widget.Button", centerX = 540, centerY = 300, width = 300, height = 90,
        clickable = true, editable = false, scrollable = false, password = false, enabled = true, focused = false
    )

    @Test
    fun `a stale screen observation never overrides the live foreground app`() = runTest {
        val port = FakePhonePort()
        val rig = Rig(port)
        val bank = "com.example.bank"
        port.elements = mutableListOf(button("发送"))
        // 先在应用 A 里读屏（会话里留下一份仍然新鲜的观察）……
        assertTrue(rig.screen.execute("{}").contains("[1] 发送"))
        // ……然后用户切到一个「不碰」的应用：编号点击必须按实时前台判定，不按旧快照
        port.pkg = bank
        port.rules = mapOf(bank to PhoneAppRule.BLOCK)
        val out = rig.tap.execute("""{"index":1}""")
        assertTrue(out, out.startsWith("APP_BLOCKED"))
        assertTrue(out, out.contains(bank))
        assertEquals("不碰的应用里零点击", 0, port.taps.size)
    }

    @Test
    fun `the host app's own screen is always observe-only`() = runTest {
        val port = FakePhonePort()
        val host = "com.apex.agent"
        port.host = host
        port.pkg = host
        // 即便规则表里有该应用的「照常」条目，宿主自身界面仍然只观察
        port.rules = mapOf(host to PhoneAppRule.NORMAL)
        val rig = Rig(port, safety = PhoneSafetyConfig(hostPackage = port.hostPackage()))
        val out = rig.tap.execute("""{"x":10,"y":20}""")
        assertTrue(out, out.startsWith("PROTECTED_APP"))
        assertTrue(out, out.contains("自己的界面"))
        assertEquals(0, port.taps.size)
        assertEquals(0, port.confirmRequests.size)
        assertTrue(PhoneSafetyPolicy.isAlwaysProtected(host, PhoneSafetyConfig(hostPackage = host)))
        assertEquals(PhoneZone.PROTECTED, PhoneSafetyPolicy.zoneOf(host, PhoneSafetyConfig(hostPackage = host)))
    }

    @Test
    fun `open and wait are not actions inside an app and system only reports rules`() = runTest {
        val port = FakePhonePort()
        val rig = Rig(port)
        port.rules = mapOf(port.pkg to PhoneAppRule.BLOCK)
        // 打开应用 / 等待是「把应用带到前台 / 观察」，不是在应用里操作
        assertTrue(rig.open.execute("""{"app":"笔记"}""").startsWith("Opened"))
        assertTrue(rig.wait.execute("""{"for_app":"notes"}""").startsWith("FOUND"))
        // PhoneSystem 只读汇报
        val report = rig.system.execute("""{"app_rules":true}""")
        assertTrue(report, report.startsWith("App rules (1 restricted)"))
        assertTrue(report, report.contains("BLOCK — com.example.notes"))
        assertTrue(report, report.contains("Only the user can change these rules"))
        // 没有任何写入规则的参数：塞进来的未知字段被忽略
        rig.system.execute("""{"app_rules":true,"rule":"NORMAL","package":"com.example.notes"}""")
        assertEquals(mapOf("com.example.notes" to PhoneAppRule.BLOCK), port.rules)
        assertTrue(rig.system.execute("""{"app_rules":true,"toggle":"nope"}""").startsWith("App rules"))
    }

    @Test
    fun `rule report lists every restricted app and explains empty state`() {
        assertTrue(PhoneActionGate.report(emptyMap()).startsWith("App rules: none"))
        val report = PhoneActionGate.report(
            mapOf(
                "com.tencent.mm" to PhoneAppRule.CONFIRM_EACH,
                "com.example.bank" to PhoneAppRule.BLOCK,
                "com.example.plain" to PhoneAppRule.NORMAL
            )
        )
        assertTrue(report, report.contains("BLOCK — com.example.bank"))
        assertTrue(report, report.contains("CONFIRM_EACH — com.tencent.mm"))
        assertFalse("照常条目不汇报", report.contains("com.example.plain"))
    }
}
