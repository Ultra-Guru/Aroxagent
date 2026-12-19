package com.arox.agent.marketplace

import com.arox.agent.core.tools.connector.ConnectorRegistry
import com.arox.agent.core.tools.marketplace.MarketLedgerSync
import com.arox.agent.core.tools.mcp.McpManager
import com.arox.agent.core.tools.skill.SkillRegistry

/**
 * 账本同步端口的注册表接线（[MarketLedgerSync.Ports] 的生产实现）。
 *
 * 三张注册表就是事实源：卸载 / 删除直接透传注册表方法（返回值与异常原样交给漏斗
 * 判定），「是否仍安装」谓词按 id 查注册表现状。本类不含任何业务判断 ——
 * 「注册表成功才删账本条目」的纪律只住在漏斗里。
 */
class MarketRegistryLedgerPorts(
    private val skillRegistry: SkillRegistry,
    private val mcpManager: McpManager,
    private val connectorRegistry: ConnectorRegistry
) : MarketLedgerSync.Ports {

    override fun uninstallSkill(id: String): Boolean = skillRegistry.uninstall(id)

    override suspend fun removeMcpServer(name: String) {
        mcpManager.removeServer(name)
    }

    override fun removeConnector(id: String): Boolean = connectorRegistry.remove(id)

    override fun isSkillInstalled(id: String): Boolean = skillRegistry.get(id) != null

    override fun isMcpInstalled(name: String): Boolean = mcpManager.getConfigs().any { it.name == name }

    override fun isConnectorInstalled(id: String): Boolean = connectorRegistry.get(id) != null
}
