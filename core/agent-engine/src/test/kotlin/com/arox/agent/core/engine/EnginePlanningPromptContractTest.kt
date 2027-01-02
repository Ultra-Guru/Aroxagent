package com.arox.agent.core.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 规划期提示词契约：规划请求不带 tools、只产出计划 JSON。
 * 旧实现同一请求里既有「You MUST use tools」又有「Do NOT execute any tools」。
 */
class EnginePlanningPromptContractTest {

    private fun prompt(planning: Boolean): String = EnginePrompts.buildSystemPrompt(
        config = AgentConfig(),
        privilegeLevel = "NORMAL",
        visibleTools = emptyList(),
        toolsUnavailable = false,
        planningPhase = planning
    )

    @Test
    fun `planning phase prompt carries no operational tool mandates`() {
        val p = prompt(planning = true)
        assertTrue(p.contains("## Planning Phase (READ-ONLY)"))
        assertFalse("must-use-tools contradicts the read-only planning phase", p.contains("## Tool-Use Policy"))
        assertFalse(p.contains("## Terminal-Use Policy"))
        assertFalse(p.contains("## Capability Expansion Playbook"))
        assertTrue("identity is kept", p.contains("a CODING agent"))
    }

    @Test
    fun `execution phase keeps operational sections and actionable catalog wording`() {
        val p = prompt(planning = false)
        assertTrue(p.contains("## Tool-Use Policy (MANDATORY)"))
        assertTrue(p.contains("## Terminal-Use Policy (MANDATORY)"))
        assertTrue(p.contains("## Capability Expansion Playbook"))
        // 目录工具不在预载 CORE 集里：提示词必须说清 ToolSearch → ToolOpen 两跳
        assertFalse("unactionable FIRST wording", p.contains("call TerminalUbuntuEnsure FIRST"))
        assertTrue(p.contains("ToolSearch('TerminalUbuntuEnsure')"))
        // Skill Catalog 段只在装有技能时渲染（见 EngineSkillPromptResolver 相关测试）
    }
}
