package com.apex.agent.ui.screen.cluster

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.apex.agent.R
import com.apex.agent.cluster.ClusterSlotCard
import com.apex.agent.cluster.ClusterUiState
import com.apex.agent.cluster.ClusterViewModel

/**
 * Agent 集群 —— 与 Coding 模式隔离的独立工作面。
 *
 * 隔离边界（与方案的「独立页面」约束一致）：
 *  - 独立导航目的地 `DrawerDestination.Cluster`（抽屉「工作台」分区、Coding 正下方）；
 *  - 自带状态与存储，不注入 `@Named("code")` 引擎、不与 Coding 共享 ViewModel / 流 / 会话；
 *  - 入口只在抽屉（宽屏导航栏清单不变）。
 *
 * 分层（方案 §6.2）：
 *  - 主流只出结论（STREAM 事件：相位答复 / 最终结论）；
 *  - 槽位最小卡 + 底部小字 ticker（TICKER 事件：模型增量尾句、相位切换、槽位起止）；
 *  - 详情面板默认折叠（DETAIL 事件：工具调用）；
 *  - 置顶标签按点击序，testTag：`cluster_slot_<slotId>` / `cluster_pin_<slotId>`。
 *
 * @param onOpenSettings 打开设置页（压栈语义，返回回集群页）
 */
@Composable
fun ClusterScreen(
    viewModel: ClusterViewModel = hiltViewModel(),
    onOpenSettings: () -> Unit = {},
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    var goal by rememberSaveable { mutableStateOf("") }
    var acceptance by rememberSaveable { mutableStateOf("") }
    var detailOpen by rememberSaveable { mutableStateOf(false) }
    var answerText by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.Groups,
                contentDescription = null,
                modifier = Modifier.size(26.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.cluster_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = stringResource(R.string.cluster_open_settings),
                )
            }
        }

        if (!state.hasTask) {
            StartCard(
                goal = goal,
                acceptance = acceptance,
                onGoal = { goal = it },
                onAcceptance = { acceptance = it },
                onStart = { viewModel.start(goal, acceptance.lines()) },
            )
        } else {
            RunHeader(state = state, onTerminate = viewModel::terminate)
            if (state.pinnedTabs.isNotEmpty()) {
                PinnedTabs(pinned = state.pinnedTabs, onUnpin = viewModel::unpin)
            }
            if (state.mainStream.isNotEmpty()) {
                MainStream(lines = state.mainStream)
            }
            if (state.slotCards.isNotEmpty()) {
                SlotCards(cards = state.slotCards, onPin = viewModel::pin)
            }
            TickerBar(lines = state.ticker.takeLast(3))
            if (state.finalAnswer.isNotBlank()) {
                FinalAnswer(text = state.finalAnswer)
            }
            if (detailOpen) {
                DetailPanel(lines = state.detail.takeLast(30))
            }
            TextButton(onClick = { detailOpen = !detailOpen }) {
                Text(
                    text = stringResource(
                        if (detailOpen) R.string.cluster_detail_hide else R.string.cluster_detail_title,
                    ),
                )
            }
            if (state.error != null) {
                Text(
                    text = state.error ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    state.pendingQuestion?.let { pending ->
        AlertDialog(
            onDismissRequest = viewModel::dismissQuestion,
            title = { Text(text = pending.question) },
            text = {
                OutlinedTextField(
                    value = answerText,
                    onValueChange = { answerText = it },
                    placeholder = { Text(text = stringResource(R.string.cluster_answer_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.answer(answerText)
                        answerText = ""
                    },
                ) { Text(text = stringResource(R.string.cluster_send)) }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissQuestion) {
                    Text(text = stringResource(R.string.cluster_dismiss))
                }
            },
        )
    }

    state.pendingConfirm?.let { pending ->
        AlertDialog(
            onDismissRequest = { viewModel.decideConfirm(false) },
            title = { Text(text = stringResource(R.string.cluster_confirm_title)) },
            text = { Text(text = pending.toolId + "\n" + pending.summary) },
            confirmButton = {
                TextButton(onClick = { viewModel.decideConfirm(true) }) {
                    Text(text = stringResource(R.string.cluster_confirm_allow))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.decideConfirm(false) }) {
                    Text(text = stringResource(R.string.cluster_confirm_deny))
                }
            },
        )
    }
}

@Composable
private fun StartCard(
    goal: String,
    acceptance: String,
    onGoal: (String) -> Unit,
    onAcceptance: (String) -> Unit,
    onStart: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.cluster_empty_state),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = goal,
                onValueChange = onGoal,
                label = { Text(text = stringResource(R.string.cluster_goal_label)) },
                placeholder = { Text(text = stringResource(R.string.cluster_goal_hint)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
            )
            OutlinedTextField(
                value = acceptance,
                onValueChange = onAcceptance,
                label = { Text(text = stringResource(R.string.cluster_acceptance_label)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
            )
            Button(onClick = onStart, enabled = goal.isNotBlank()) {
                Text(text = stringResource(R.string.cluster_start_task))
            }
        }
    }
}

@Composable
private fun RunHeader(state: ClusterUiState, onTerminate: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.cluster_phase, state.phase?.name ?: "-"),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${state.tokensUsed}/${state.budgetTokens} tokens",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (state.running) {
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(onClick = onTerminate) {
                Text(text = stringResource(R.string.cluster_terminate))
            }
        }
    }
}

/** 置顶标签：按点击序；testTag = cluster_pin_<slotId> */
@Composable
private fun PinnedTabs(pinned: List<String>, onUnpin: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (slotId in pinned) {
            AssistChip(
                onClick = { onUnpin(slotId) },
                label = { Text(text = slotId) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.PushPin,
                        contentDescription = stringResource(R.string.cluster_unpin),
                        modifier = Modifier.size(14.dp),
                    )
                },
                modifier = Modifier.testTag("cluster_pin_$slotId"),
            )
        }
    }
}

/** 主流：只放结论行（STREAM 事件），不放过程 */
@Composable
private fun MainStream(lines: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.cluster_main_stream),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        for (line in lines) {
            Text(text = line, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** 槽位最小卡：槽位名 + 最近一行小字；点击置顶；testTag = cluster_slot_<slotId> */
@Composable
private fun SlotCards(cards: List<ClusterSlotCard>, onPin: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.cluster_slots_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (card in cards) {
                ElevatedCard(
                    onClick = { onPin(card.slotId) },
                    modifier = Modifier
                        .width(200.dp)
                        .testTag("cluster_slot_${card.slotId}"),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(text = card.slotId, style = MaterialTheme.typography.labelMedium)
                        Text(
                            text = card.lastLine.ifBlank { "…" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                        )
                    }
                }
            }
        }
    }
}

/** 底部小字 ticker：最近三条，等宽字体 */
@Composable
private fun TickerBar(lines: List<String>) {
    if (lines.isEmpty()) return
    Surface(
        tonalElevation = 2.dp,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for (line in lines) {
                Text(
                    text = line,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun FinalAnswer(text: String) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = stringResource(R.string.cluster_final_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(text = text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun DetailPanel(lines: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(R.string.cluster_detail_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        for (line in lines) {
            Text(
                text = line,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
