package com.apex.agent.cluster.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 集群工具 ID 表与角色卡模板库的契约（方案 §11.3 与附录 C）。 */
class ClusterToolIdsTest {
    private val pascalCase = Regex("^Cluster[A-Z][A-Za-z0-9]*$")

    @Test
    fun `逐行枚举共 62 个且全部唯一`() {
        assertEquals(62, ClusterToolIds.COUNT)
        assertEquals(ClusterToolIds.COUNT, ClusterToolIds.ALL.size)
        assertEquals(ClusterToolIds.ALL.size, ClusterToolIds.ALL.toSet().size)
        assertEquals(12, ClusterToolIds.TASK_GRAPH.size)
        assertEquals(10, ClusterToolIds.CONTEXT.size)
        assertEquals(8, ClusterToolIds.COMMS.size)
        assertEquals(7, ClusterToolIds.COGNITION.size)
        assertEquals(7, ClusterToolIds.VERIFY.size)
        assertEquals(8, ClusterToolIds.WORKSPACE.size)
        assertEquals(10, ClusterToolIds.OBSERVE.size)
    }

    @Test
    fun `全部工具 ID 为 Cluster 前缀的 PascalCase`() {
        for (id in ClusterToolIds.ALL) {
            assertTrue("非法 ID: $id", pascalCase.matches(id))
        }
        assertTrue(ClusterToolIds.isClusterTool("ClusterA11yLease"))
        assertFalse(ClusterToolIds.isClusterTool("BrowserNavigate"))
        assertFalse(ClusterToolIds.isClusterTool("cluster.create_task"))
    }

    @Test
    fun `常驻入口与 UI 内部命令都是全集子集`() {
        assertEquals(6, ClusterToolIds.NAVIGATION_ENTRY.size)
        assertTrue(ClusterToolIds.ALL.containsAll(ClusterToolIds.NAVIGATION_ENTRY))
        assertTrue(ClusterToolIds.ALL.containsAll(ClusterToolIds.UI_INTERNAL))
    }

    @Test
    fun `角色卡共 10 张且策略引用全部已登记`() {
        assertEquals(10, ClusterRoleCatalog.ALL.size)
        assertEquals(10, ClusterRoleCatalog.ALL.map { it.roleId }.toSet().size)
        assertEquals(ClusterPolicyIds.ALL.size, ClusterPolicyIds.ALL.toSet().size)
        for (card in ClusterRoleCatalog.ALL) {
            assertTrue("未登记的策略: ${card.policyId}", card.policyId in ClusterPolicyIds.ALL)
            assertTrue("禁写路径/工具不能为空: ${card.roleId}", card.allowedTools.isNotEmpty() || card.duties.isNotEmpty())
            assertEquals(card.roleId, ClusterRoleCatalog.find(card.roleId)?.roleId)
        }
        assertEquals("Android expert", ClusterRoleCatalog.roleName(ClusterRoleCatalog.ANDROID_EXPERT, english = true))
        assertEquals("Android 专家", ClusterRoleCatalog.roleName(ClusterRoleCatalog.ANDROID_EXPERT))
        assertEquals("unknown-role", ClusterRoleCatalog.roleName("unknown-role"))
    }

    @Test
    fun `角色卡引用的集群工具全部存在且读源码角色不持有写工具`() {
        val writers = setOf("Write", "Edit")
        for (card in ClusterRoleCatalog.ALL) {
            for (tool in card.allowedTools) {
                if (tool.startsWith("Cluster")) {
                    assertTrue("角色 ${card.roleId} 引用了不存在的集群工具 $tool", ClusterToolIds.isClusterTool(tool))
                }
            }
            if (card.roleId in setOf(ClusterRoleCatalog.VERIFIER, ClusterRoleCatalog.SECURITY_AUDITOR, ClusterRoleCatalog.PERFORMANCE_ANALYST, ClusterRoleCatalog.REVERSE_ENGINEER, ClusterRoleCatalog.ARCHITECT)) {
                assertFalse("只读角色 ${card.roleId} 不应持有写工具", card.allowedTools.any { it in writers })
            }
        }
    }
}
