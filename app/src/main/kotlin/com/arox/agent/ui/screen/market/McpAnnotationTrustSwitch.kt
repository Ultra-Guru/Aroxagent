package com.arox.agent.ui.screen.market

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.arox.agent.R

/**
 * MCP 添加 / 编辑对话框的「信任此服务器自报的只读声明」开关（安全硬化）。
 *
 * MCP 规范明言工具注解是未受信任的提示：服务器可以给任何工具标
 * readOnlyHint=true。默认关闭时该服务器的全部工具按未知远端能力处理
 * （进确认面，一颗授权后同服务器本会话静默）；用户显式打开后，其自报
 * 只读的工具才免确认执行并可幂等重试。开关只影响询问确认的频率，不改变
 * 服务器本身能做什么 —— 所以只该对信任的服务器开启。
 *
 * 状态由 [McpConfigFormDialog] 持有并随表单草稿落盘；这里只负责呈现。
 */
@Composable
internal fun McpAnnotationTrustSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.market_mcp_trust_annotations_label),
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                stringResource(R.string.market_mcp_trust_annotations_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}
