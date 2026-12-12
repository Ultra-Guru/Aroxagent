package com.apex.agent.cluster.tools

import com.apex.agent.core.tools.ToolAnnotations
import com.apex.agent.core.tools.ToolMetadata
import com.apex.agent.core.tools.ToolRisk
import com.apex.agent.cluster.model.ClusterRiskLevel

/**
 * 统一的集群工具元数据。来源保持宿主默认（ToolSource 只有 CORE / MCP / PLUGIN / SKILL 四值，
 * 没有 CATALOG 成员）；「不进 CORE 常驻集」由单测对照 ToolTierPolicy.CORE_TOOL_IDS 保证。
 * 只读工具标 LOW + readOnly，其余一律 HIGH + mutating。
 */
object ClusterToolMeta {
    fun of(id: String, family: ClusterToolFamily, risk: ClusterRiskLevel): ToolMetadata =
        ToolMetadata.meta(id) {
            category(family.category)
            risk(if (risk == ClusterRiskLevel.READ_ONLY) ToolRisk.LOW else ToolRisk.HIGH)
            tag("cluster")
            annotations(
                if (risk == ClusterRiskLevel.READ_ONLY) ToolAnnotations.readOnly() else ToolAnnotations.mutating(),
            )
        }
}
