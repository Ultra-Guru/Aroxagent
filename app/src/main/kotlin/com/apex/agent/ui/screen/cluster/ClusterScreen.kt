package com.apex.agent.ui.screen.cluster

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.apex.agent.R

/**
 * Agent 集群 —— 与 Coding 模式隔离的独立工作面（骨架阶段）。
 *
 * 隔离边界（与方案的「独立页面」约束一致）：
 *  - 独立导航目的地 `DrawerDestination.Cluster`（抽屉「工作台」分区、Coding 正下方）；
 *  - 自带状态与存储，不注入 `@Named("code")` 引擎、不与 Coding 共享 ViewModel / 流 / 会话；
 *  - 入口只在抽屉（宽屏导航栏清单不变）。
 *
 * @param onOpenSettings 打开设置页（压栈语义，返回回集群页）
 */
@Composable
fun ClusterScreen(
    onOpenSettings: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(24.dp))
        Icon(
            imageVector = Icons.Default.Groups,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
        )
        Text(
            text = stringResource(R.string.cluster_title),
            style = MaterialTheme.typography.titleMedium
        )
        Text(
            text = stringResource(R.string.cluster_empty_state),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Button(onClick = onOpenSettings) {
            Text(text = stringResource(R.string.cluster_open_settings))
        }
    }
}
