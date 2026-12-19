package com.arox.agent.ui.screen.market

import androidx.lifecycle.viewModelScope
import com.arox.agent.core.logging.AppLogger
import com.arox.agent.core.logging.LogCategory
import com.arox.agent.core.tools.connector.ConnectorDef
import com.arox.agent.core.tools.marketplace.MarketLedgerSync
import com.arox.agent.core.tools.mcp.McpServerConfig
import com.arox.agent.core.tools.skill.SkillRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

// ─────────────────────────────────────────────────────────────────────────────
// 安装账本（market.lock）在 VM 侧的接线 —— MarketViewModel 的扩展
// （God-file 预算拆分，模式同 MarketViewModelSkills.kt：依赖成员已在 VM 开放 internal）。
//
// 职责：
//  - reconcileLedger：对账安全网（「我的成员」视图加载时触发，IO 线程
//    fire-and-forget，失败吞掉留痕，绝不阻塞 UI）；
//  - skillLedger / mcpLedger / connectorLedger：快照用的账本投影（来源 /
//    安装时刻 / 漂移），防御式 —— 任何失败退化为空投影，列表照常展示。
//
// 卸载出账不在这里：VM 的三处删除入口直接调 MarketLedgerSync 漏斗
// （uninstallSkill / removeMcpServer / removeConnector）。
// ─────────────────────────────────────────────────────────────────────────────

private const val LEDGER_LOG_SOURCE = "MarketLedger"

/**
 * 对账安全网：清掉「账本有、注册表已无」的孤儿条目（卸载走了扩展 / 插件管理器、
 * Agent 工具、文件被直接删等市场之外的路径）。谓词读三张注册表现状；谓词抛异常时
 * 整次对账作废（不写盘）。失败只留痕，不向 UI 递话。
 */
internal fun MarketViewModel.reconcileLedger() {
    viewModelScope.launch(Dispatchers.IO) {
        runCatching { ledgerSync.reconcile() }
            .onSuccess { orphans ->
                if (orphans.isNotEmpty()) {
                    val keys = orphans.joinToString(",") { it.key }
                    AppLogger.instance.info(
                        LogCategory.PLUGIN,
                        LEDGER_LOG_SOURCE,
                        "账本对账：移除 ${orphans.size} 条孤儿（$keys）"
                    )
                }
            }
            .onFailure {
                AppLogger.instance.warn(
                    LogCategory.PLUGIN,
                    LEDGER_LOG_SOURCE,
                    "账本对账失败（已忽略，账本未改动）：${it.message}"
                )
            }
    }
}

/** 已装技能的账本投影（防御式 IO：失败 → 空投影，卡片不带来源 / 漂移）。 */
internal fun MarketViewModel.skillLedger(
    installed: List<SkillRegistry.InstalledSkill>
): Map<String, MarketLedgerSync.InstallInfo> = runCatching {
    ledgerSync.skillInfos(installed.map { it.manifest })
}.getOrDefault(emptyMap())

/** 已配置 MCP 的账本投影（防御式 IO：失败 → 空投影）。 */
internal fun MarketViewModel.mcpLedger(
    configs: List<McpServerConfig>
): Map<String, MarketLedgerSync.InstallInfo> = runCatching {
    ledgerSync.mcpInfos(configs)
}.getOrDefault(emptyMap())

/** 已有连接器的账本投影（防御式 IO：失败 → 空投影）。 */
internal fun MarketViewModel.connectorLedger(
    defs: List<ConnectorDef>
): Map<String, MarketLedgerSync.InstallInfo> = runCatching {
    ledgerSync.connectorInfos(defs)
}.getOrDefault(emptyMap())
