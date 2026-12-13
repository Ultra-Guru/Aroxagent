package com.apex.agent.cluster.stream

import com.apex.agent.cluster.model.ClusterToolIds
import com.apex.agent.cluster.model.CognitionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ticker 文案纯函数契约（方案附录 D）：单测覆盖全部工具 ID，禁止模型自造状态文案。 */
class ClusterTickerTextMapperTest {

    private val raw = "{\"x\":1}"

    private fun tool(id: String, vararg args: Pair<String, String>) =
        ClusterTickerCue.Tool(id, args.toMap(), rawArguments = raw)

    private fun text(id: String, vararg args: Pair<String, String>) =
        ClusterTickerTextMapper.text(tool(id, *args), TickerLocale.ZH)

    @Test
    fun `全部 62 个工具都有小字文案且专属模板不走兜底`() {
        for (id in ClusterToolIds.ALL) {
            val zh = ClusterTickerTextMapper.text(tool(id, "goal" to "重构鉴权模块"), TickerLocale.ZH)
            val en = ClusterTickerTextMapper.text(tool(id, "goal" to "refactor auth"), TickerLocale.EN)
            assertTrue("空文案: $id", zh.isNotBlank())
            assertTrue("空英文文案: $id", en.isNotBlank())
            val digest = ArgsDigest.digest8(raw)
            assertTrue("中文兜底应含工具 ID 与 8 位摘要: $id -> $zh", !zh.startsWith("调用 ") || zh.contains(id) && zh.endsWith(digest))
            assertTrue("英文兜底应含工具 ID 与 8 位摘要: $id -> $en", !en.startsWith("Calling ") || en.contains(id) && en.endsWith(digest))
            if (id in ClusterTickerTextMapper.templatedTools) {
                assertFalse("模板工具落到了兜底: $id -> $zh", zh.startsWith("调用 "))
            }
        }
    }

    @Test
    fun `专属模板 32 条且全部是集群工具`() {
        assertEquals(32, ClusterTickerTextMapper.templatedTools.size)
        for (id in ClusterTickerTextMapper.templatedTools) {
            assertTrue("模板引用了非集群工具: $id", ClusterToolIds.isClusterTool(id))
        }
    }

    @Test
    fun `模板占位符取自真实参数`() {
        assertEquals("创建集群任务 · 重构鉴权模块并补全单测再…", text(ClusterToolIds.CREATE_TASK, "goal" to "重构鉴权模块并补全单测再补一遍"))
        assertEquals("拆解目标 → 3 个子任务", text(ClusterToolIds.DECOMPOSE, "subTasks.count" to "3"))
        assertEquals("拆解目标 → 3 个子任务", text(ClusterToolIds.DECOMPOSE, "n" to "3"))
        assertEquals(false, text(ClusterToolIds.DECOMPOSE).contains("{n}"))
        assertEquals("下发 st-1 · 已排队 2", text(ClusterToolIds.DISPATCH, "subTaskId" to "st-1", "queued" to "2"))
        assertEquals("派给 Android 专家 · st-1", text(ClusterToolIds.ASSIGN_SLOT, "role" to "android-expert", "subTaskId" to "st-1"))
        assertEquals("物化上下文 · 1200 token", text(ClusterToolIds.MATERIALIZE_CONTEXT, "tokens" to "1200"))
        assertEquals("发布约定块 v2 · 3 条文件归属", text(ClusterToolIds.PUBLISH_CONTRACT, "version" to "2", "contractBlock.fileOwnership.count" to "3"))
        assertEquals("读取黑板 v4 · auth.decision", text(ClusterToolIds.READ_BLACKBOARD, "key" to "auth.decision", "version" to "4"))
        assertEquals("写入事实 auth.decision · v5", text(ClusterToolIds.PUBLISH_FACT, "key" to "auth.decision", "expectedVersion" to "5"))
        assertEquals("提交产物 design.md v2 · abcdef01", text(ClusterToolIds.SUBMIT_ARTIFACT, "path" to "/tmp/out/design.md", "version" to "2", "sha256" to "abcdef0123456789"))
        assertEquals("取产物 a1@latest", text(ClusterToolIds.GET_ARTIFACT, "artifactId" to "a1"))
        assertEquals("发消息给 验证师 · REVIEW_REQUEST", text(ClusterToolIds.SEND_MESSAGE, "toSlot" to "verifier", "kind" to "REVIEW_REQUEST"))
        assertEquals("等待你的输入 · ${TickerTail.head("鉴权失败时应该回退到哪个版本", 10)}", text(ClusterToolIds.ASK_USER, "question" to "鉴权失败时应该回退到哪个版本"))
        assertEquals("仲裁投票 · 3 票 · 异 profile 校验", text(ClusterToolIds.VOTE, "voters.count" to "3"))
        assertEquals("进入相位 验证 · 理由 依赖成环", text(ClusterToolIds.SET_PHASE, "phase" to "VERIFY", "reason" to "依赖成环"))
        assertEquals("运行 ./gradlew jvmTest · 门禁中", text(ClusterToolIds.RUN_LOCAL_GATE))
        assertEquals("验证师 复核 a1 · 异模型", text(ClusterToolIds.VERIFY_ARTIFACT, "artifactId" to "a1", "reviewerRole" to "verifier"))
        assertEquals("检查文件归属冲突 · 2 个 slot", text(ClusterToolIds.DISJOINT_AUDIT, "contractBlocks.count" to "2"))
        assertEquals("占用终端会话 guru-t1-s1", text(ClusterToolIds.ACQUIRE_TMUX_SESSION, "sessionName" to "guru-t1-s1"))
    }

    @Test
    fun `非模板工具走通用兜底且摘要是参数 SHA-256 前 8 位`() {
        assertEquals("ba7816bf", ArgsDigest.digest8("abc"))
        assertEquals(8, ArgsDigest.digest8(raw).length)
        val expected = "调用 ${ClusterToolIds.GET_COST} · ${ArgsDigest.digest8(raw)}"
        assertEquals(expected, text(ClusterToolIds.GET_COST))
        assertEquals(
            "Calling ${ClusterToolIds.GET_CAPACITY} · ${ArgsDigest.digest8(raw)}",
            ClusterTickerTextMapper.text(tool(ClusterToolIds.GET_CAPACITY), TickerLocale.EN),
        )
    }

    @Test
    fun `失败的工具调用带未完成前缀`() {
        val failed = ClusterTickerCue.Tool(ClusterToolIds.RUN_LOCAL_GATE, status = ToolActivityStatus.FAILED)
        assertEquals("未完成 · 运行 ./gradlew jvmTest · 门禁中", ClusterTickerTextMapper.text(failed))
        assertEquals("incomplete · Running ./gradlew jvmTest · gate in progress", ClusterTickerTextMapper.text(failed, TickerLocale.EN))
    }

    @Test
    fun `无工具调用时显示模型输出尾句`() {
        assertEquals("最后一行", ClusterTickerTextMapper.text(ClusterTickerCue.Tail("**加粗** 和 `code`\n- 最后一行")))
        val long = "字".repeat(60)
        assertEquals(41, TickerTail.normalize(long).length)
        assertEquals("", TickerTail.normalize("   \n  "))
    }

    @Test
    fun `非工具信号的文案`() {
        assertEquals("${ClusterTickerTextMapper.phaseLabel(CognitionPhase.VERIFY)} · 整理上下文", ClusterTickerTextMapper.text(ClusterTickerCue.Phase(CognitionPhase.VERIFY)))
        assertEquals("思考中 · 1234 token", ClusterTickerTextMapper.text(ClusterTickerCue.Thinking(1234, CognitionPhase.EXECUTE)))
        assertEquals("等待 验证师 的产物", ClusterTickerTextMapper.text(ClusterTickerCue.WaitingPeer("验证师")))
        assertEquals("等待你的输入 · ${TickerTail.head("要不要继续拆分", 10)}", ClusterTickerTextMapper.text(ClusterTickerCue.WaitingUser("要不要继续拆分")))
        assertEquals("容量不足 · 排队中", ClusterTickerTextMapper.text(ClusterTickerCue.Queued))
        assertEquals("收尾中 · 保存检查点", ClusterTickerTextMapper.text(ClusterTickerCue.Draining))
        assertEquals("预算 82% · 收尾中", ClusterTickerTextMapper.text(ClusterTickerCue.BudgetWarn(82)))
        assertEquals("切换模型 → 7B Q4 · 等待当前回合结束", ClusterTickerTextMapper.text(ClusterTickerCue.ModelSwitch("7B Q4")))
        assertEquals("已完成 · 3 项证据 · 1200 token", ClusterTickerTextMapper.text(ClusterTickerCue.Done(3, 1200)))
    }

    @Test
    fun `英文文案`() {
        assertEquals("Creating cluster task · refactor aut…", ClusterTickerTextMapper.text(tool(ClusterToolIds.CREATE_TASK, "goal" to "refactor auth"), TickerLocale.EN))
        assertEquals("Decomposing goal → 4 subtasks", ClusterTickerTextMapper.text(tool(ClusterToolIds.DECOMPOSE, "subTasks.count" to "4"), TickerLocale.EN))
        assertEquals("At capacity · queued", ClusterTickerTextMapper.text(ClusterTickerCue.Queued, TickerLocale.EN))
        assertEquals("Done · 2 evidence · 800 token", ClusterTickerTextMapper.text(ClusterTickerCue.Done(2, 800), TickerLocale.EN))
        assertEquals("Verify", ClusterTickerTextMapper.phaseLabel(CognitionPhase.VERIFY, TickerLocale.EN))
        assertEquals("综合", ClusterTickerTextMapper.phaseLabel(CognitionPhase.SYNTHESIZE))
        assertEquals("Assigning to Android expert · st-1", ClusterTickerTextMapper.text(tool(ClusterToolIds.ASSIGN_SLOT, "role" to "android-expert", "subTaskId" to "st-1"), TickerLocale.EN))
    }

    @Test
    fun `参数扁平化记录数组条数与点号展开`() {
        val flat = TickerArgs.flatten(
            """{"goal":"g","subTasks":[{"id":"a"},{"id":"b"},{"id":"c"}],
                "contractBlock":{"fileOwnership":["f1"],"acceptance":["ok"]},
                "force":true,"n":null,"nested":[1,2]}""",
        )
        assertEquals("g", flat["goal"])
        assertEquals("3", flat["subTasks.count"])
        assertEquals("1", flat["contractBlock.fileOwnership.count"])
        assertEquals("f1", flat["contractBlock.fileOwnership"])
        assertEquals("2", flat["contractBlock.count"])
        assertEquals("true", flat["force"])
        assertEquals("null", flat["n"])
        assertEquals("2", flat["nested.count"])
        assertEquals("拆解目标 → 3 个子任务", ClusterTickerTextMapper.text(ClusterTickerCue.Tool(ClusterToolIds.DECOMPOSE, flat, rawArguments = raw)))
        assertTrue(TickerArgs.flatten("{bad json").isEmpty())
        assertTrue(TickerArgs.flatten("").isEmpty())
        assertTrue(TickerArgs.flatten(null).isEmpty())
    }
}
