package com.apex.cluster.slash

import com.apex.agent.cluster.model.ArbitrationRule
import com.apex.agent.cluster.model.ClusterTopology
import com.apex.agent.cluster.model.CognitionPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 集群斜杠命令表（方案 V3 §5.9 表 11）：九条命令的参数解析与原文保留。 */
class ClusterSlashParserTest {

    @Test
    fun `不以斜杠开头的输入是普通消息`() {
        assertTrue(ClusterSlashParser.parse("修好登录崩溃") is ClusterSlashCommand.Plain)
        assertTrue(ClusterSlashParser.parse("") is ClusterSlashCommand.Plain)
        assertTrue(ClusterSlashParser.parse("   ") is ClusterSlashCommand.Plain)
        assertEquals("  原样保留  ", ClusterSlashParser.parse("  原样保留  ").raw)
        assertEquals("c:\\path\\file", ClusterSlashParser.parse("c:\\path\\file").raw)
    }

    @Test
    fun `cluster：带拓扑参数创建任务并保留原文`() {
        val raw = "/cluster 修好登录崩溃 --topology fanout"
        val command = ClusterSlashParser.parse(raw)
        assertTrue(command is ClusterSlashCommand.Cluster)
        command as ClusterSlashCommand.Cluster
        assertEquals(raw, command.raw)
        assertEquals("修好登录崩溃", command.goal)
        assertEquals(ClusterTopology.PARALLEL_FAN_OUT, command.topology)
        val bare = ClusterSlashParser.parse("/cluster 写一份发布说明") as ClusterSlashCommand.Cluster
        assertEquals("写一份发布说明", bare.goal)
        assertNull(bare.topology)
    }

    @Test
    fun `拓扑名大小写与连字符不敏感，五种拓扑都可识别`() {
        assertEquals(ClusterTopology.STAR, ClusterSlashParser.parse("/cluster g --topology star").let { (it as ClusterSlashCommand.Cluster).topology })
        assertEquals(ClusterTopology.PIPELINE, ClusterSlashParser.parse("/cluster g --topology PIPELINE").let { (it as ClusterSlashCommand.Cluster).topology })
        assertEquals(ClusterTopology.DEBATE, ClusterSlashParser.parse("/cluster g --topology Debate").let { (it as ClusterSlashCommand.Cluster).topology })
        assertEquals(ClusterTopology.PARALLEL_FAN_OUT, ClusterSlashParser.parse("/cluster g --topology parallel-fan-out").let { (it as ClusterSlashCommand.Cluster).topology })
        assertEquals(ClusterTopology.HIERARCHICAL, ClusterSlashParser.parse("/cluster g --topology hierarchical").let { (it as ClusterSlashCommand.Cluster).topology })
        assertEquals(ClusterTopology.HIERARCHICAL, ClusterSlashParser.parse("/cluster g --topology hierarchy").let { (it as ClusterSlashCommand.Cluster).topology })
    }

    @Test
    fun `team：装载角色模板并指定槽数，缺省槽数为 0 表示只查看`() {
        val team = ClusterSlashParser.parse("/team android-review 4") as ClusterSlashCommand.Team
        assertEquals("android-review", team.template)
        assertEquals(4, team.count)
        val view = ClusterSlashParser.parse("/team core") as ClusterSlashCommand.Team
        assertEquals(0, view.count)
        val upper = ClusterSlashParser.parse("/TEAM android-review 16") as ClusterSlashCommand.Team
        assertEquals(16, upper.count)
        assertEquals(16, ClusterSlashParser.MAX_TEAM_SLOTS)
    }

    @Test
    fun `phase：无参查看，指定相位推进，force 走显式开关`() {
        val view = ClusterSlashParser.parse("/phase") as ClusterSlashCommand.Phase
        assertNull(view.target)
        assertEquals(false, view.force)
        val target = ClusterSlashParser.parse("/phase verify") as ClusterSlashCommand.Phase
        assertEquals(CognitionPhase.VERIFY, target.target)
        assertEquals(false, target.force)
        val forced = ClusterSlashParser.parse("/phase ARBITRATE --force") as ClusterSlashCommand.Phase
        assertEquals(CognitionPhase.ARBITRATE, forced.target)
        assertTrue(forced.force)
    }

    @Test
    fun `budget：查看、调整、按槽位调整，支持 k 与 m 后缀`() {
        val view = ClusterSlashParser.parse("/budget") as ClusterSlashCommand.Budget
        assertNull(view.amount)
        assertNull(view.slotId)
        assertEquals(2_000_000L, (ClusterSlashParser.parse("/budget 2m") as ClusterSlashCommand.Budget).amount)
        assertEquals(2_000_000L, (ClusterSlashParser.parse("/budget 2M") as ClusterSlashCommand.Budget).amount)
        assertEquals(500_000L, (ClusterSlashParser.parse("/budget 500k") as ClusterSlashCommand.Budget).amount)
        assertEquals(1_000L, (ClusterSlashParser.parse("/budget 1000") as ClusterSlashCommand.Budget).amount)
        val perSlot = ClusterSlashParser.parse("/budget 2m --slot android") as ClusterSlashCommand.Budget
        assertEquals(2_000_000L, perSlot.amount)
        assertEquals("android", perSlot.slotId)
    }

    @Test
    fun `pin 与 unpin：带槽位标识`() {
        val pin = ClusterSlashParser.parse("/pin slot-1") as ClusterSlashCommand.Pin
        assertEquals("slot-1", pin.slotId)
        assertEquals("/pin slot-1", pin.raw)
        val unpin = ClusterSlashParser.parse("/unpin slot-1") as ClusterSlashCommand.Unpin
        assertEquals("slot-1", unpin.slotId)
    }

    @Test
    fun `verify 与 arbitrate：门禁名与仲裁规则`() {
        val bare = ClusterSlashParser.parse("/verify") as ClusterSlashCommand.Verify
        assertNull(bare.gate)
        assertEquals("jvmTest", (ClusterSlashParser.parse("/verify --gate jvmTest") as ClusterSlashCommand.Verify).gate)
        assertEquals(
            ArbitrationRule.EVIDENCE_FIRST,
            (ClusterSlashParser.parse("/arbitrate evidence-first") as ClusterSlashCommand.Arbitrate).rule,
        )
        assertEquals(
            ArbitrationRule.CONTRACT_FIRST,
            (ClusterSlashParser.parse("/arbitrate contract_first") as ClusterSlashCommand.Arbitrate).rule,
        )
        assertEquals(
            ArbitrationRule.HUMAN,
            (ClusterSlashParser.parse("/arbitrate Human") as ClusterSlashCommand.Arbitrate).rule,
        )
    }

    @Test
    fun `ticker：无参切换，off 关闭，其余指定模式`() {
        val toggle = ClusterSlashParser.parse("/ticker") as ClusterSlashCommand.Ticker
        assertTrue(toggle.enabled)
        assertNull(toggle.mode)
        val off = ClusterSlashParser.parse("/ticker off") as ClusterSlashCommand.Ticker
        assertEquals(false, off.enabled)
        assertNull(off.mode)
        assertEquals(false, (ClusterSlashParser.parse("/ticker OFF") as ClusterSlashCommand.Ticker).enabled)
        val mode = ClusterSlashParser.parse("/ticker compact") as ClusterSlashCommand.Ticker
        assertTrue(mode.enabled)
        assertEquals("compact", mode.mode)
    }

    @Test
    fun `引号内的空白算一个参数，首尾空白被容忍`() {
        val quoted = ClusterSlashParser.parse("/cluster \"修复 登录 崩溃\" --topology star") as ClusterSlashCommand.Cluster
        assertEquals("修复 登录 崩溃", quoted.goal)
        assertEquals(ClusterTopology.STAR, quoted.topology)
        val single = ClusterSlashParser.parse("/pin 'my slot'") as ClusterSlashCommand.Pin
        assertEquals("my slot", single.slotId)
        val padded = ClusterSlashParser.parse("  /phase verify  ") as ClusterSlashCommand.Phase
        assertEquals(CognitionPhase.VERIFY, padded.target)
        val joined = ClusterSlashParser.parse("/cluster 多个  位置 参数") as ClusterSlashCommand.Cluster
        assertEquals("多个 位置 参数", joined.goal)
    }

    @Test
    fun `命令表恰好是九条集群命令`() {
        assertEquals(
            listOf("cluster", "team", "phase", "budget", "pin", "unpin", "verify", "arbitrate", "ticker"),
            ClusterSlashParser.COMMANDS,
        )
    }
}
