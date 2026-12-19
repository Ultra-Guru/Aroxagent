package com.arox.agent.ui.screen.market

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.arox.agent.R
import com.arox.agent.core.tools.marketplace.MarketLedger
import com.arox.agent.core.tools.marketplace.MarketLedgerSync

/**
 * ═══ 已装卡片下的安装账本行（market.lock 投影）═══
 *
 * 「来源 · 安装时刻」紧凑一行；账本指纹与当前内容不一致时追加「内容已改动」徽标。
 * 已装管理四个页签（Skills / MCP / 连接器 / 集成）共用，样式只在这里定义。
 * 没有账本条目的已装制品（内置、Agent 工具装的、首批账本之前装的）不显示本行。
 */

/** 账本来源的本地化标签；未登记的来源值原样显示（不吞不猜）。 */
@Composable
internal fun ledgerSourceLabel(source: String): String = when (source) {
    "builtin" -> stringResource(R.string.market_ledger_source_builtin)
    "manifest" -> stringResource(R.string.market_ledger_source_manifest)
    "zip" -> stringResource(R.string.market_ledger_source_zip)
    MarketLedger.SOURCE_MANUAL -> stringResource(R.string.market_ledger_source_manual)
    MarketLedger.SOURCE_IMPORT -> stringResource(R.string.market_ledger_source_import)
    MarketLedger.SOURCE_CATALOG -> stringResource(R.string.market_ledger_source_catalog)
    MarketLedger.SOURCE_HUB -> stringResource(R.string.market_ledger_source_hub)
    MarketLedger.SOURCE_MCPSO -> stringResource(R.string.market_ledger_source_mcpso)
    MarketLedger.SOURCE_OPERIT -> stringResource(R.string.market_ledger_source_operit)
    MarketLedger.SOURCE_REGISTRY -> stringResource(R.string.market_ledger_source_registry)
    MarketLedger.SOURCE_GITHUB -> stringResource(R.string.market_ledger_source_github)
    else -> source
}

/** 安装时刻的紧凑本地化格式（随 App 语言：如「12月20日 01:02」/「Dec 20, 1:02 AM」）。 */
@Composable
internal fun formatInstalledAt(timestampMs: Long): String {
    val context = LocalContext.current
    return DateUtils.formatDateTime(
        context,
        timestampMs,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
    )
}

/** 漂移徽标：入账之后内容被改过（重装未入账 / 手改 manifest / 编辑 MCP 配置）。 */
@Composable
internal fun MarketLedgerDriftBadge() {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(modifier = Modifier.width(2.dp))
            Text(
                stringResource(R.string.market_ledger_drift_badge),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/** 账本行：`来源 · 安装时刻`（+ 漂移时「内容已改动」徽标）。 */
@Composable
internal fun MarketLedgerFootnote(info: MarketLedgerSync.InstallInfo) {
    Row(
        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            stringResource(
                R.string.market_ledger_source_time,
                ledgerSourceLabel(info.source),
                formatInstalledAt(info.installedAt)
            ),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (info.drift) {
            MarketLedgerDriftBadge()
        }
    }
}
