package com.arox.agent.tools

import com.arox.agent.core.engine.AgentAnswer
import com.arox.agent.core.engine.AgentQuestion
import com.arox.agent.core.engine.DeviceGateDecision
import com.arox.agent.core.engine.DeviceIntentGate
import com.arox.agent.core.tools.device.CapabilityProbe
import com.arox.agent.core.tools.device.DeviceCapabilitySnapshot
import com.arox.agent.core.tools.device.DeviceOpsPort
import com.arox.agent.core.tools.device.DeviceOpResult
import com.arox.agent.core.tools.device.DevicePrivilege
import com.arox.agent.core.tools.device.IntentCatalog
import com.arox.agent.platform.privilege.shizuku.DeviceChannel
import com.arox.agent.platform.privilege.shizuku.DeviceExecRequest
import com.arox.agent.platform.privilege.shizuku.DeviceExecResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * ═══ S05/S06/S07 执行面编排测试 ═══
 *
 * 手写 fake（通道 / 探针 / 门 / 审计；无 mock 框架）穷举核心流程：
 * DCP_DISABLED / 未知意图 / 档位不足 / dry_run 零副作用 + token /
 * 不可逆无 token 拒绝 / Stale 刷新 / 守卫硬拒 / 越权路径拒绝 / 执行 + verify。
 */
class DeviceOpsExecutorTest {

    private class RecordingChannel : DeviceChannel {
        val argv = mutableListOf<List<String>>()
        /** 状态标志：卸载 argv 执行后置位，后续 pm list 探针返回空（模拟已卸载）。 */
        var uninstalled = false
        var result: (List<String>) -> DeviceExecResult = { DeviceExecResult(ok = true, stdout = "Success", exitCode = 0) }

        override suspend fun execute(req: DeviceExecRequest, isCancelled: () -> Boolean): DeviceExecResult {
            argv += req.argv.toList()
            return result(req.argv.toList())
        }
    }

    private class FixedProbe(private val privilege: DevicePrivilege = DevicePrivilege.SHIZUKU) : CapabilityProbe {
        var snapshotCount = 0
        override fun snapshot(): DeviceCapabilitySnapshot {
            snapshotCount++
            return DeviceCapabilitySnapshot(
                privilege, 2000, true, true, 13, emptySet(), emptyMap(), 0L
            )
        }
    }

    private class RecordingAudit : DeviceAuditSink {
        val events = mutableListOf<ToolAuditLogger.Event>()
        override fun log(event: ToolAuditLogger.Event) {
            events += event
        }
    }

    private class GateScript(
        var rules: List<com.arox.agent.core.engine.DeviceGateRule> = emptyList(),
        var mode: com.arox.agent.core.engine.DeviceGateMode = com.arox.agent.core.engine.DeviceGateMode.BYPASS,
        var answer: String = "allow_once"
    ) {
        var asked = 0
        var lastQuestion: AgentQuestion? = null
        val gate = DeviceIntentGate(
            ask = { q ->
                asked++
                lastQuestion = q
                AgentAnswer(questionId = q.id, selectedOptionId = answer)
            },
            rules = { rules },
            mode = { mode }
        )
    }

    private fun catalog(): IntentCatalog {
        val file = listOf(
            File("app/src/main/assets/device/intents.json"),
            File("../app/src/main/assets/device/intents.json")
        ).firstOrNull { it.isFile } ?: error("intents.json 不存在")
        return IntentCatalog.load(file.readText())
    }

    private fun executor(
        channel: RecordingChannel = RecordingChannel(),
        probe: FixedProbe = FixedProbe(),
        gate: GateScript = GateScript(),
        audit: RecordingAudit = RecordingAudit(),
        enabled: Boolean = true,
        selfPackage: String = "com.apex.self"
    ): DeviceOpsExecutor {
        val cat = catalog()
        val pathPolicy = DevicePathPolicy(extraAllowedRoots = emptyList())
        val trash = DeviceTrash(channel)
        val preflight = DevicePreflight(channel, cat, clock = { 1_000L }, sign = { "sig:$it" }, selfPackage = selfPackage)
        val fileOps = FileOpsRunner(channel, trash, pathPolicy, clock = { 1_000L })
        return DeviceOpsExecutor(
            catalog = cat, channel = channel, preflight = preflight, capability = probe,
            gate = gate.gate, pathPolicy = pathPolicy, trash = trash, fileOps = fileOps,
            audit = audit, selfPackage = selfPackage, enabled = { enabled },
            auditIdGen = { "dcp-fixed01" }, now = { 1_000L }
        )
    }

    @Test
    fun `DCP 关闭时结构化返回 DCP_DISABLED 不静默降级`() = runTest {
        val ex = executor(enabled = false)
        val r = ex.execute("package.list", emptyMap(), dryRun = false, token = null)
        assertEquals(false, r.ok)
        assertEquals("DCP_DISABLED", r.error)
        assertTrue(r.hint!!.contains("未启用"))
    }

    @Test
    fun `未知意图结构化拒绝`() = runTest {
        val ex = executor()
        val r = ex.execute("no.such.intent", emptyMap(), dryRun = false, token = null)
        assertEquals("UNKNOWN_INTENT", r.error)
    }

    @Test
    fun `档位不足结构化拒绝并给开通步骤`() = runTest {
        val ex = executor(probe = FixedProbe(DevicePrivilege.NORMAL_SHELL))
        // package.inspect 要求 SHIZUKU 档（package.list 是 NORMAL_SHELL 档，
        // 不足以触发拒绝路径 —— 选真需要档位提升的意图锁定拒绝语义）。
        val r = ex.execute("package.inspect", mapOf("package" to "com.x"), dryRun = false, token = null)
        assertEquals("DEVICE_PERMISSION_REQUIRED", r.error)
        assertTrue(r.hint!!.contains("Shizuku"))
    }

    @Test
    fun `dry_run 返回 diff 与 confirm_token 且通道只收到只读探针`() = runTest {
        val channel = RecordingChannel().apply {
            result = { argv ->
                when (argv.firstOrNull()) {
                    "pm" -> DeviceExecResult(ok = true, stdout = "package:com.target.app", exitCode = 0)
                    "dumpsys" -> DeviceExecResult(
                        ok = true,
                        stdout = "versionName=1.0\nuserId=10234\npkgFlags=[ SYSTEM ]\nfirstInstallTime=2026-01-01",
                        exitCode = 0
                    )
                    else -> DeviceExecResult(ok = true, stdout = "", exitCode = 0)
                }
            }
        }
        val audit = RecordingAudit()
        val ex = executor(channel = channel, audit = audit)
        val r = ex.execute(
            "package.uninstall", mapOf("package" to "com.target.app"), dryRun = true, token = null
        )
        assertEquals(true, r.ok)
        assertEquals("dry-run", r.channel)
        assertTrue(r.confirmToken!!.startsWith("v1."))
        assertEquals("true", r.diff?.before?.get("installed"))
        assertEquals("true", r.diff?.before?.get("systemApp"))
        // dry_run 零写侧效应：通道全部请求都是只读探针。
        channel.argv.forEach { argv ->
            assertTrue("dry_run 只允许只读探针：$argv", argv.first() in READONLY_PROBES)
        }
        // 审计：dry_run 记一条 preflight 事件（带 intentId / auditId）。
        assertEquals(1, audit.events.size)
        assertEquals("preflight", audit.events[0].decision)
        assertEquals("package.uninstall", audit.events[0].intentId)
        assertEquals("dcp-fixed01", audit.events[0].auditId)
        assertEquals(true, audit.events[0].dryRun)
    }

    @Test
    fun `不可逆意图无 token 拒绝且文案引导 dry_run`() = runTest {
        val channel = uninstallScripts()
        val ex = executor(channel = channel)
        val r = ex.execute("package.uninstall", mapOf("package" to "com.target.app"), dryRun = false, token = null)
        assertEquals("CONFIRM_TOKEN_REQUIRED", r.error)
        assertTrue(r.hint!!.contains("dry_run"))
    }

    @Test
    fun `带 token 的完整执行链 走 argv 直调并 verify 复探`() = runTest {
        val channel = RecordingChannel().apply {
            result = { argv ->
                when {
                    argv.firstOrNull() == "pm" && argv.contains("uninstall") -> {
                        uninstalled = true
                        DeviceExecResult(ok = true, stdout = "Success", exitCode = 0)
                    }
                    argv.firstOrNull() == "pm" && argv.take(3) == listOf("pm", "list", "packages") ->
                        DeviceExecResult(
                            ok = true,
                            stdout = if (uninstalled) "" else "package:com.target.app",
                            exitCode = 0
                        )
                    argv.firstOrNull() == "pm" ->
                        DeviceExecResult(ok = true, stdout = "", exitCode = 1)
                    argv.firstOrNull() == "dumpsys" ->
                        DeviceExecResult(
                            ok = true,
                            stdout = "versionName=1.0\nuserId=10234\npkgFlags=[ SYSTEM ]",
                            exitCode = 0
                        )
                    argv.firstOrNull() == "stat" -> DeviceExecResult(ok = false, stdout = "", exitCode = 1)
                    else -> DeviceExecResult(ok = true, stdout = "", exitCode = 0)
                }
            }
        }
        val gate = GateScript()
        val audit = RecordingAudit()
        val ex = executor(channel = channel, gate = gate, audit = audit)
        // 1) dry_run 拿 token。
        val dry = ex.execute("package.uninstall", mapOf("package" to "com.target.app"), dryRun = true, token = null)
        val token = dry.confirmToken!!
        // 2) 带 token 执行。
        val r = ex.execute("package.uninstall", mapOf("package" to "com.target.app"), dryRun = false, token = token)
        assertEquals(true, r.ok)
        // verify 复探：卸载后 pm list packages 不再含目标包 → installed=false
        // （与 afterPredicted 一致 — ok 联合判定通过的前提）。
        assertEquals("false", r.verify["installed"])
        // 通道看到写 argv：pm uninstall com.target.app（不经 sh -c；last()
        // 是 verify 探针，从全部 argv 里筛出 uninstall 写命令）。
        val execArgv = channel.argv.first { it.firstOrNull() == "pm" && it.contains("uninstall") }
        assertEquals(listOf("pm", "uninstall", "com.target.app"), execArgv)
        // 审计链：preflight（dry_run 时）→ approved → executed 三条同 auditId。
        assertEquals(3, audit.events.size)
        assertEquals("preflight", audit.events[0].decision)
        assertEquals("approved", audit.events[1].decision)
        assertEquals("executed", audit.events[2].decision)
        assertTrue(audit.events.all { it.auditId == "dcp-fixed01" })
    }

    @Test
    fun `Stale token 返回刷新 diff 与新 token 不执行写 argv`() = runTest {
        val channel = uninstallScripts()
        val ex = executor(channel = channel)
        val dry = ex.execute("package.uninstall", mapOf("package" to "com.target.app"), dryRun = true, token = null)
        val token = dry.confirmToken!!
        // 状态变化：目标包已不存在 → fresh diff 与签发时不一致。
        channel.result = { argv ->
            when (argv.firstOrNull()) {
                "pm" -> DeviceExecResult(ok = true, stdout = "", exitCode = 0)
                "stat" -> DeviceExecResult(ok = false, stdout = "", exitCode = 1)
                else -> DeviceExecResult(ok = true, stdout = "", exitCode = 0)
            }
        }
        val writesBefore = channel.argv.count { it.firstOrNull() == "pm" && it.contains("uninstall") && !it.contains("list") }
        val r = ex.execute("package.uninstall", mapOf("package" to "com.target.app"), dryRun = false, token = token)
        assertEquals("STALE_CONFIRM_TOKEN", r.error)
        assertEquals(true, r.dryRun)
        assertTrue(r.confirmToken != null && r.confirmToken != token)
        val writesAfter = channel.argv.count { it.firstOrNull() == "pm" && it.contains("uninstall") && !it.contains("list") }
        assertEquals("Stale 时绝不执行写 argv", writesBefore, writesAfter)
    }

    @Test
    fun `守卫硬拒 SYSTEM_APP 自身不可 BYPASS`() = runTest {
        val channel = uninstallScripts()
        val ex = executor(channel = channel)
        val r = ex.execute("package.uninstall", mapOf("package" to "com.apex.self"), dryRun = true, token = null)
        assertEquals("GUARD_REJECTED", r.error)
        assertTrue(r.hint!!.contains("IS_SELF"))
    }

    @Test
    fun `文件路径越权拒绝`() = runTest {
        val ex = executor()
        val r = ex.execute(
            "file.write",
            mapOf("path" to "/data/data/com.other/x", "content" to "hi"),
            dryRun = true, token = null
        )
        assertEquals("PATH_DENIED", r.error)
        assertTrue(r.hint!!.contains("data"))
    }

    @Test
    fun `软删除与撤销经回收区且返回 undo_token`() = runTest {
        val channel = RecordingChannel().apply {
            result = { argv ->
                when (argv.firstOrNull()) {
                    // 软删后 stat 探针失败 = exists=false（verify 语义）。
                    "stat" -> DeviceExecResult(ok = false, stdout = "", exitCode = 1)
                    "mv" -> DeviceExecResult(ok = true, stdout = "", exitCode = 0)
                    "tee" -> DeviceExecResult(ok = true, stdout = "", exitCode = 0)
                    "cat" -> DeviceExecResult(ok = true, stdout = "{}", exitCode = 0)
                    "ls" -> DeviceExecResult(ok = true, stdout = "a.txt", exitCode = 0)
                    else -> DeviceExecResult(ok = true, stdout = "", exitCode = 0)
                }
            }
        }
        val ex = executor(channel = channel)
        val r = ex.execute(
            "file.delete", mapOf("path" to "/sdcard/a.txt"), dryRun = false, token = null
        )
        assertEquals(true, r.ok)
        assertEquals("dcp-fixed01", r.undoToken)
        // 软删 argv：mv 到回收区（不经 sh -c）。
        assertTrue(channel.argv.any { it.firstOrNull() == "mv" && it.contains("/data/local/tmp/.dcp-trash/dcp-fixed01/a.txt") })
    }

    /** 按 argv[0] 应答的通道 fake（answer 返回 null 的命令一律成功、空输出）。 */
    private fun scriptedChannel(answer: (List<String>) -> DeviceExecResult?) =
        RecordingChannel().apply {
            result = { argv -> answer(argv) ?: DeviceExecResult(ok = true, stdout = "", exitCode = 0) }
        }

    /** stat 成功 = 文件存在（file.write 写前备份只对已存在的文件做）。 */
    private fun statExists(path: String): DeviceExecResult =
        DeviceExecResult(ok = true, stdout = "$path|100|1700000000", exitCode = 0)

    @Test
    fun `软删与清单保留名同名的文件 failclosed 且普通文件名不再被清单占用`() = runTest {
        // stat 探针失败 = exists=false（软删 verify 语义）；其余命令成功。
        val channel = scriptedChannel { argv ->
            when (argv.firstOrNull()) {
                "stat" -> DeviceExecResult(ok = false, stdout = "", exitCode = 1)
                else -> null
            }
        }
        val ex = executor(channel = channel)
        // ① 与清单保留名同名的文件：旧实现 mv 进回收区后 tee 清单（manifest.json）会把它
        // 覆盖掉——结果仍报 ok + undo_token，undo 还原回来的是清单文本。现在 fail-closed。
        val clash = ex.execute(
            "file.delete", mapOf("path" to "/sdcard/.dcp-manifest.json"), dryRun = false, token = null
        )
        assertEquals(false, clash.ok)
        assertEquals("MOVE_FAILED", clash.error)
        assertTrue("冲突文件不得被 mv", channel.argv.none { it.firstOrNull() == "mv" })
        // ② 叫 manifest.json 的普通文件（旧清单名）：软删正常，清单写保留名、不再占用它。
        channel.argv.clear()
        val r = ex.execute("file.delete", mapOf("path" to "/sdcard/manifest.json"), dryRun = false, token = null)
        assertEquals(true, r.ok)
        assertEquals("dcp-fixed01", r.undoToken)
        assertTrue(
            "用户文件照常 mv 进回收区",
            channel.argv.any { it.firstOrNull() == "mv" && it.last().endsWith("/manifest.json") }
        )
        val tee = channel.argv.single { it.firstOrNull() == "tee" }
        assertEquals("/data/local/tmp/.dcp-trash/dcp-fixed01/.dcp-manifest.json", tee[1])
    }

    @Test
    fun `filewrite 写前备份走设备端 cp 且成功时返回 undotoken`() = runTest {
        val channel = scriptedChannel { argv ->
            when (argv.firstOrNull()) {
                "stat" -> statExists(argv.last())
                else -> null
            }
        }
        val ex = executor(channel = channel)
        val r = ex.execute(
            "file.write", mapOf("path" to "/sdcard/a.txt", "content" to "new"), dryRun = false, token = null
        )
        assertEquals(true, r.ok)
        // 旧实现：备份经 cat 采集（>1 MiB 首尾截断、二进制失真）再 tee；undoToken 与备份成败无关。
        val copy = channel.argv.single { it.firstOrNull() == "cp" }
        assertEquals(listOf("/sdcard/a.txt", "/data/local/tmp/.dcp-trash/dcp-fixed01/a.txt"), copy.drop(1))
        assertTrue("备份不得再经有界文本采集通道", channel.argv.none { it.firstOrNull() == "cat" })
        assertEquals("dcp-fixed01", r.undoToken)
    }

    @Test
    fun `filewrite 备份失败时如实标注且不宣称 undo 可用`() = runTest {
        val channel = scriptedChannel { argv ->
            when (argv.firstOrNull()) {
                "stat" -> statExists(argv.last())
                "cp" -> DeviceExecResult(ok = false, error = "EXEC_FAILED", exitCode = 1)
                else -> null
            }
        }
        val ex = executor(channel = channel)
        val r = ex.execute(
            "file.write", mapOf("path" to "/sdcard/a.txt", "content" to "new"), dryRun = false, token = null
        )
        assertEquals("写入本身照常进行", true, r.ok)
        assertNull("备份失败不得宣称 undo 可用", r.undoToken)
        assertTrue("备份失败必须可见：${r.suggestion}", r.suggestion.orEmpty().contains("备份失败"))
    }

    @Test
    fun `fileundo 成功后不再把已消费的 undotoken 再报一次`() = runTest {
        val channel = scriptedChannel { argv ->
            when (argv.firstOrNull()) {
                "cat" -> DeviceExecResult(
                    ok = true, exitCode = 0,
                    stdout = """{"auditId":"dcp-fixed01","originalPath":"/sdcard/a.txt","basename":"a.txt","trashedAtMillis":1}"""
                )
                "stat" -> statExists(argv.last())
                else -> null
            }
        }
        val ex = executor(channel = channel)
        val r = ex.execute("file.undo", mapOf("undo_token" to "dcp-fixed01"), dryRun = false, token = null)
        assertEquals(true, r.ok)
        assertTrue(
            channel.argv.any { it.firstOrNull() == "mv" && it.contains("/data/local/tmp/.dcp-trash/dcp-fixed01/a.txt") }
        )
        // 旧实现：resolved["auditId"] 只要 exit.ok 就当 undo_token 再报一次（已消费的令牌）。
        assertNull("已消费的 undo_token 不得再报一次", r.undoToken)
    }

    @Test
    fun `旧清单名的回收区记录仍可撤销`() = runTest {
        // 保留名引入前已进回收区的记录：cat 保留名失败 → 回退读 manifest.json。
        val channel = scriptedChannel { argv ->
            when {
                argv.firstOrNull() == "cat" && argv[1].endsWith("/.dcp-manifest.json") ->
                    DeviceExecResult(ok = false, stdout = "", exitCode = 1)
                argv.firstOrNull() == "cat" -> DeviceExecResult(
                    ok = true, exitCode = 0,
                    stdout = """{"auditId":"dcp-fixed01","originalPath":"/sdcard/old.txt","basename":"old.txt","trashedAtMillis":1}"""
                )
                else -> null
            }
        }
        val trash = DeviceTrash(channel)
        val entry = trash.resolveToken("dcp-fixed01")
        assertEquals("/sdcard/old.txt", entry?.originalPath)
        assertEquals(
            "先读保留名、失败再读旧名",
            listOf("/data/local/tmp/.dcp-trash/dcp-fixed01/.dcp-manifest.json", "/data/local/tmp/.dcp-trash/dcp-fixed01/manifest.json"),
            channel.argv.filter { it.firstOrNull() == "cat" }.map { it[1] }
        )
    }

    @Test
    fun `gate 拒绝时 DENIED_BY_USER 且不执行写 argv`() = runTest {
        val channel = uninstallScripts()
        val gate = GateScript(
            rules = listOf(com.arox.agent.core.engine.DeviceGateRule("file.move", com.arox.agent.core.engine.DeviceGateEffect.DENY))
        )
        val audit = RecordingAudit()
        val ex = executor(channel = channel, gate = gate, audit = audit)
        val r = ex.execute(
            "package.uninstall", mapOf("package" to "com.target.app"), dryRun = true, token = null
        )
        assertEquals(true, r.ok)
        // 可逆意图（file.move）走 gate 拒绝分支（DENY 规则优先，BYPASS 不豁免）。
        val r2 = ex.execute(
            "file.move", mapOf("path" to "/sdcard/a", "dest" to "/sdcard/b"), dryRun = false, token = null
        )
        assertEquals("DENIED_BY_USER", r2.error)
        assertEquals(1, audit.events.count { it.decision == "denied_by_user" })
        // 拒绝路径不执行写 argv。
        assertTrue(channel.argv.none { it.firstOrNull() == "mv" })
    }

    private fun uninstallScripts(): RecordingChannel = RecordingChannel().apply {
        result = { argv ->
            when {
                argv.firstOrNull() == "pm" && argv.take(3) == listOf("pm", "list", "packages") ->
                    DeviceExecResult(ok = true, stdout = "package:com.target.app", exitCode = 0)
                argv.firstOrNull() == "dumpsys" ->
                    DeviceExecResult(ok = true, stdout = "versionName=1.0\nuserId=10234\npkgFlags=[ SYSTEM ]", exitCode = 0)
                argv.firstOrNull() == "pm" -> DeviceExecResult(ok = true, stdout = "Success", exitCode = 0)
                argv.firstOrNull() == "stat" -> DeviceExecResult(ok = false, stdout = "", exitCode = 1)
                else -> DeviceExecResult(ok = true, stdout = "", exitCode = 0)
            }
        }
    }

    private companion object {
        private val READONLY_PROBES = setOf(
            "pm", "dumpsys", "cmd", "stat", "ls", "cat", "settings", "getprop", "pidof", "id", "df", "getenforce", "md5sum"
        )
    }
}
