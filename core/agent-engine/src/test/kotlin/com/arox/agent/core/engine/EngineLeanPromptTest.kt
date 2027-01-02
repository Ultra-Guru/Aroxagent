package com.arox.agent.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 委派代理的精简提示档（AgentConfig.leanSystemPrompt）契约。
 *
 * 隔离子代理 / 集群槽位的工具面被收窄，此前却拿到与主代理相同的完整 system
 * prompt：Memory 沉淀（它调不到 Memory* 工具）、终端策略、方言地图、权限阶梯、
 * 能力扩展攻略、设备 / 服务快照、工具 / 技能目录，以及「你是 Android 上的编码
 * agent」的身份——与「看不到主对话历史、只完成委派任务」的设定自相矛盾。
 */
class EngineLeanPromptTest {

    private val operationalSections = listOf(
        "## Memory: Learn & Remember",
        "## Terminal-Use Policy",
        "## Shell Dialect Map",
        "## Capability Expansion Playbook",
        "## Device Privilege Level",
        "## Live Environment",
        "## Connected Services",
        "## Active Extensions (this turn)",
        "## File Operation Strategy",
        "## Output Management",
        "## Rules"
    )

    private fun prompt(lean: Boolean): String = EnginePrompts.buildSystemPrompt(
        config = AgentConfig(leanSystemPrompt = lean, additionalSystemContext = "## role prompt of the delegator"),
        privilegeLevel = "ROOT",
        visibleTools = emptyList(),
        environmentSummary = "environment: network=on",
        connectedServices = "GitHub: CONNECTED",
        activeExtensions = listOf("Skills: android-development"),
        toolsUnavailable = false
    )

    @Test
    fun `lean profile drops main-agent operational sections and keeps what a delegated agent needs`() {
        val p = prompt(lean = true)
        operationalSections.forEach { section ->
            assertFalse("lean prompt must not carry '$section':\n$p", p.contains(section))
        }
        assertFalse("no coding-agent identity for a delegated agent", p.contains("a CODING agent"))
        assertFalse("no 'climb the playbook' route for a narrowed tool surface", p.contains("Capability Expansion Playbook (below)"))
        assertTrue(p.contains("an AI assistant completing a delegated task with tools"))
        assertTrue(p.contains("## Tool-Use Policy (MANDATORY)"))
        assertTrue("delegator role prompt (additionalSystemContext) must stay", p.contains("## Session Context"))
        assertTrue(p.contains("role prompt of the delegator"))
        assertTrue(p.contains("## Output Handling"))
        assertTrue("tool list stays", p.contains("## Available Tools (0)"))
    }

    @Test
    fun `default profile is byte-identical in shape to the pre-existing full prompt`() {
        val p = prompt(lean = false)
        listOf(
            "## Memory: Learn & Remember", "## Terminal-Use Policy", "## Shell Dialect Map",
            "## Capability Expansion Playbook", "## Device Privilege Level", "## Live Environment",
            "## Connected Services", "## Active Extensions (this turn)", "## File Operation Strategy",
            "## Output Management", "## Rules", "a CODING agent working in a real project workspace"
        ).forEach { section -> assertTrue("full prompt keeps '$section'", p.contains(section)) }
        assertFalse(p.contains("## Output Handling"))
    }

    @Test
    fun `lean prompt is markedly smaller than the full prompt`() {
        val lean = prompt(lean = true)
        val full = prompt(lean = false)
        // 主代理的静态段（Memory 1.1K + 终端 1.2K + 方言 0.8K + 攻略 1.7K + 输出 2K + 处方 / 规则 1.2K…）
        // 在精简档里整体缺席：至少省掉一半。
        assertTrue("lean=${lean.length} full=${full.length}", lean.length * 2 < full.length)
        assertEquals(1, lean.split("## Session Context").size - 1)
    }
}
