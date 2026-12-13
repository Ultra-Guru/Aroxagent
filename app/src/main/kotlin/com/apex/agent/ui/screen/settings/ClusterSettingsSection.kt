package com.apex.agent.ui.screen.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.apex.agent.R
import com.apex.agent.cluster.ClusterSettingsStore

/**
 * Agent 集群设置分区（SharedPreferences 即时持久化，非 AgentSettings）：
 * 槽位上限 / 默认后端 / 置顶上限 / ticker 速度 / 回放级别。
 * 不含任何思考档位类键（INV-01）。
 */
@Composable
internal fun ClusterSettingsSection() {
    val context = LocalContext.current
    val store = remember { ClusterSettingsStore(context) }
    var slots by remember { mutableStateOf(store.maxSlots()) }
    var backend by remember { mutableStateOf(store.defaultBackend()) }
    var pinLimit by remember { mutableStateOf(store.pinLimit()) }
    var speed by remember { mutableStateOf(store.tickerSpeed()) }
    var replay by remember { mutableStateOf(store.replayLevel()) }

    SectionCard(
        title = stringResource(R.string.settings_nav_cluster),
        icon = Icons.Outlined.Groups,
        subtitle = stringResource(R.string.settings_summary_cluster),
    ) {
        DropdownRow(
            label = stringResource(R.string.cluster_settings_slots),
            options = (1..8).map { it.toString() to it.toString() },
            selected = slots.toString(),
        ) { value ->
            slots = value.toIntOrNull() ?: slots
            store.setMaxSlots(slots)
        }
        DropdownRow(
            label = stringResource(R.string.cluster_settings_backend),
            options = listOf(
                "native" to stringResource(R.string.cluster_settings_backend_native),
                "proot" to stringResource(R.string.cluster_settings_backend_proot),
            ),
            selected = backend,
        ) { value ->
            backend = value
            store.setDefaultBackend(backend)
        }
        DropdownRow(
            label = stringResource(R.string.cluster_settings_pin_limit),
            options = (1..6).map { it.toString() to it.toString() },
            selected = pinLimit.toString(),
        ) { value ->
            pinLimit = value.toIntOrNull() ?: pinLimit
            store.setPinLimit(pinLimit)
        }
        DropdownRow(
            label = stringResource(R.string.cluster_settings_ticker_speed),
            options = (1..10).map { it.toString() to it.toString() },
            selected = speed.toString(),
        ) { value ->
            speed = value.toIntOrNull() ?: speed
            store.setTickerSpeed(speed)
        }
        DropdownRow(
            label = stringResource(R.string.cluster_settings_replay),
            options = listOf(
                "structure" to stringResource(R.string.cluster_settings_replay_structure),
                "parameters" to stringResource(R.string.cluster_settings_replay_parameters),
            ),
            selected = replay,
        ) { value ->
            replay = value
            store.setReplayLevel(replay)
        }
    }
}
