package com.apex.cluster.slash

import com.apex.agent.cluster.model.ArbitrationRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 畸形输入：一律降级为 Unknown、保留原文、不抛异常、不半解析成合法命令。 */
class ClusterSlashMalformedTest {

    private fun unknown(raw: String, reason: String): ClusterSlashCommand.Unknown {
        val command = ClusterSlashParser.parse(raw)
        assertTrue("expected Unknown for <$raw> but got $command", command is ClusterSlashCommand.Unknown)
        val result = command as ClusterSlashCommand.Unknown
        assertEquals(reason, result.reason)
        assertEquals("原文必须原样保留", raw, result.raw)
        return result
    }

    @Test
    fun `只有斜杠或空命令名是畸形`() {
        unknown("/", "malformed")
        unknown("   /   ", "malformed")
    }

    @Test
    fun `cluster 缺目标或拓扑名不认识`() {
        unknown("/cluster", "missing_goal")
        unknown("/cluster    ", "missing_goal")
        unknown("/cluster 修好崩溃 --topology bogus", "unknown_topology")
        unknown("/cluster 修好崩溃 --topology", "unknown_topology")
        unknown("/cluster 修好崩溃 --depth 3", "unknown_flag")
    }

    @Test
    fun `team 缺模板或槽数越界`() {
        unknown("/team", "missing_template")
        unknown("/team android-review 17", "bad_count")
        unknown("/team android-review 0", "bad_count")
        unknown("/team android-review -1", "bad_count")
        unknown("/team android-review --fast", "unknown_flag")
    }

    @Test
    fun `phase 相位名不认识或开关不认识`() {
        unknown("/phase nope", "unknown_phase")
        unknown("/phase verify --wrong", "unknown_flag")
        unknown("/phase --wrong verify", "unknown_flag")
    }

    @Test
    fun `budget 金额不合法、超长或重复`() {
        unknown("/budget abc", "bad_amount")
        unknown("/budget 2g", "bad_amount")
        unknown("/budget 1234567890123m", "bad_amount")
        unknown("/budget 1m 2m", "bad_amount")
        unknown("/budget --only", "unknown_flag")
        unknown("/budget 2m --wallet android", "unknown_flag")
    }

    @Test
    fun `pin unpin 缺槽位或多给参数`() {
        unknown("/pin", "missing_slot")
        unknown("/pin a b", "missing_slot")
        unknown("/unpin", "missing_slot")
        unknown("/pin slot --tab", "missing_slot")
    }

    @Test
    fun `verify 多带位置参数或开关不认识`() {
        unknown("/verify extra", "unexpected_argument")
        unknown("/verify --dry-run", "unknown_flag")
    }

    @Test
    fun `arbitrate 缺规则或规则名不认识`() {
        unknown("/arbitrate", "missing_rule")
        unknown("/arbitrate evidence-first extra", "missing_rule")
        unknown("/arbitrate majority", "unknown_rule")
    }

    @Test
    fun `ticker 模式参数过多或带开关`() {
        unknown("/ticker a b", "bad_mode")
        unknown("/ticker --fast", "bad_mode")
    }

    @Test
    fun `开关名不合法整条命令作废`() {
        unknown("/cluster goal --3bad x", "bad_flag")
        unknown("/phase verify --bad name", "unknown_flag")
        unknown("/budget 1m --9lives", "bad_flag")
    }

    @Test
    fun `合法命令不会被畸形用例连带误伤`() {
        assertEquals(ArbitrationRule.EVIDENCE_FIRST, (ClusterSlashParser.parse("/arbitrate evidence-first") as ClusterSlashCommand.Arbitrate).rule)
    }
}
