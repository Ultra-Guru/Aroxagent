package com.arox.agent.ui.screen.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.arox.agent.R
import com.arox.agent.core.logging.AppLogger
import com.arox.agent.core.logging.LogCategory
import com.arox.agent.core.tools.builtin.phone.PhoneAppInfo
import com.arox.agent.core.tools.builtin.phone.PhoneAppRule
import com.arox.agent.core.tools.builtin.phone.PhoneSafetyConfig
import com.arox.agent.core.tools.builtin.phone.PhoneSafetyPolicy
import com.arox.agent.phone.AndroidPhonePort
import com.arox.agent.phone.PhoneAppRuleStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * # 手机操控 · 逐应用规则（不碰 / 每步确认 / 照常）—— 设置页
 *
 * 入口挂在 Coding 工位分区的「手机操控」块里（总开关开启才显示），点开是
 * 全屏列表：已设规则可改可删，按名称 / 包名搜已安装应用再加规则。规则经
 * [PhoneAppRuleStore] 落盘（独立 prefs，不进 AgentSettings）；工具层只读——
 * **这是全仓唯一写规则的入口**，Agent 没有任何工具能改。
 *
 * 与裁决口径（[PhoneSafetyPolicy] / core 的 PhoneActionGate）保持一致：
 * - 系统类（设置 / 权限 / 安装器）与宿主自身始终只观察——列表里如实标注，
 *   不允许为它们设规则（设了也不生效）；
 * - 支付 / 金融类默认只观察——选「每步确认」即用户的显式逐步放行，选择器里
 *   写明后果（即使金融类总开关未开）。
 */
@HiltViewModel
class PhoneAppRulesViewModel @Inject constructor(
    private val store: PhoneAppRuleStore,
    private val port: AndroidPhonePort
) : ViewModel() {

    /** 逐应用规则（包名 → 规则；只含「不碰 / 每步确认」条目，其余 = 照常）。 */
    val rules: StateFlow<Map<String, PhoneAppRule>> = store.rules

    private val _apps = MutableStateFlow<List<PhoneAppInfo>>(emptyList())

    /** 已安装的可启动应用（打开列表时加载；加载失败 = 空表，已设规则仍可改 / 删）。 */
    val apps: StateFlow<List<PhoneAppInfo>> = _apps.asStateFlow()

    private var appsLoaded = false

    fun loadApps() {
        if (appsLoaded) return
        appsLoaded = true
        viewModelScope.launch {
            val loaded = try {
                port.listApps(APPS_LIMIT)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 防御式 IO：列表拉不到不拦规则编辑，下次打开再试
                appsLoaded = false
                AppLogger.instance.warn(
                    LogCategory.UI, LOG_TAG,
                    "已安装应用列表加载失败：${e::class.java.simpleName}"
                )
                emptyList()
            }
            _apps.value = loaded
        }
    }

    fun setRule(packageName: String, rule: PhoneAppRule) = store.set(packageName, rule)

    fun removeRule(packageName: String) = store.remove(packageName)

    /** 系统类 / 宿主自身：永远只观察，规则对它不生效（设置页如实说明）。 */
    fun isAlwaysProtected(packageName: String): Boolean =
        PhoneSafetyPolicy.isAlwaysProtected(packageName, PhoneSafetyConfig(hostPackage = port.hostPackage()))

    /** 支付 / 银行 / 证券类：默认只观察，「每步确认」= 用户显式逐步放行。 */
    fun isSensitive(packageName: String): Boolean = packageName in PhoneSafetyConfig.SENSITIVE_APPS

    private companion object {
        const val APPS_LIMIT = 500
        const val LOG_TAG = "PhoneAppRules"
    }
}

/** 手机操控分区里的「逐应用规则」入口行：点开全屏列表（搜索 / 添加 / 修改 / 删除）。 */
@Composable
internal fun PhoneAppRulesEntry(viewModel: PhoneAppRulesViewModel = hiltViewModel()) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    var show by rememberSaveable { mutableStateOf(false) }
    val count = rules.size
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { show = true }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.settings_v3_coding_phone_rules))
                DescriptionText(stringResource(R.string.settings_v3_coding_phone_rules_desc))
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (count == 0) {
                    stringResource(R.string.phone_rules_none)
                } else {
                    stringResource(R.string.phone_rules_count_fmt, count)
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
    if (show) {
        PhoneAppRulesDialog(viewModel, onDismiss = { show = false })
    }
}

/** 规则选择器的一个选项（三态；「照常」= 删除规则）。 */
private data class RuleOption(val rule: PhoneAppRule, val labelRes: Int, val descRes: Int)

private val RULE_OPTIONS = listOf(
    RuleOption(PhoneAppRule.BLOCK, R.string.phone_rules_rule_block, R.string.phone_rules_rule_block_desc),
    RuleOption(PhoneAppRule.CONFIRM_EACH, R.string.phone_rules_rule_confirm, R.string.phone_rules_rule_confirm_desc),
    RuleOption(PhoneAppRule.NORMAL, R.string.phone_rules_rule_normal, R.string.phone_rules_rule_normal_desc)
)

/** 候选应用列表的最多条数（全量列表有数百项；搜索可缩小范围）。 */
private const val MAX_CANDIDATES = 60

/** 全屏规则列表：顶部搜索 + 「已设规则」+「为应用添加规则」。 */
@Composable
private fun PhoneAppRulesDialog(viewModel: PhoneAppRulesViewModel, onDismiss: () -> Unit) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val apps by viewModel.apps.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    // 正在选择规则 / 修改规则的包名（null = 关闭选择器）
    var picking by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { viewModel.loadApps() }

    val labelOf = remember(apps) { apps.associate { it.packageName to it.label } }
    val orderedRules = remember(rules, labelOf) {
        rules.toList().sortedWith(compareBy({ labelOf[it.first] ?: it.first }, { it.first }))
    }
    val candidates = remember(apps, rules, query) {
        val q = query.trim()
        apps.asSequence()
            .filter { it.packageName !in rules }
            .filter {
                q.isEmpty() || it.label.contains(q, ignoreCase = true) ||
                    it.packageName.contains(q, ignoreCase = true)
            }
            .take(MAX_CANDIDATES)
            .toList()
    }
    val pickingPackage = picking

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.settings_close)
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_v3_coding_phone_rules),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.settings_close))
                    }
                }
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Text(
                        text = stringResource(R.string.phone_rules_intro),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(stringResource(R.string.phone_rules_search_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    item(key = "rules-header") {
                        SectionHeader(stringResource(R.string.phone_rules_current_section_fmt, orderedRules.size))
                    }
                    if (orderedRules.isEmpty()) {
                        item(key = "rules-empty") { MutedText(stringResource(R.string.phone_rules_none)) }
                    }
                    items(orderedRules, key = { it.first }) { (packageName, rule) ->
                        RuleRow(
                            appLabel = labelOf[packageName] ?: packageName,
                            packageName = packageName,
                            rule = rule,
                            onChange = { picking = packageName },
                            onRemove = { viewModel.removeRule(packageName) }
                        )
                    }
                    item(key = "add-header") {
                        SectionHeader(stringResource(R.string.phone_rules_add_section))
                    }
                    if (candidates.isEmpty()) {
                        item(key = "add-empty") { MutedText(stringResource(R.string.phone_rules_empty_search)) }
                    }
                    items(candidates, key = { it.packageName }) { app ->
                        CandidateRow(
                            app = app,
                            alwaysProtected = viewModel.isAlwaysProtected(app.packageName),
                            onPick = { picking = app.packageName }
                        )
                    }
                }
            }
        }
    }
    if (pickingPackage != null) {
        RulePickerDialog(
            appLabel = labelOf[pickingPackage] ?: pickingPackage,
            packageName = pickingPackage,
            currentRule = rules[pickingPackage] ?: PhoneAppRule.NORMAL,
            alwaysProtected = viewModel.isAlwaysProtected(pickingPackage),
            sensitive = viewModel.isSensitive(pickingPackage),
            onPick = { rule ->
                if (rule == PhoneAppRule.NORMAL) {
                    viewModel.removeRule(pickingPackage)
                } else {
                    viewModel.setRule(pickingPackage, rule)
                }
                picking = null
            },
            onDismiss = { picking = null }
        )
    }
}

/** 三态选择器：不碰 / 每步确认 / 照常；金融类给显式确认文案，永远只观察的不允许设。 */
@Composable
private fun RulePickerDialog(
    appLabel: String,
    packageName: String,
    currentRule: PhoneAppRule,
    alwaysProtected: Boolean,
    sensitive: Boolean,
    onPick: (PhoneAppRule) -> Unit,
    onDismiss: () -> Unit
) {
    var choice by remember(packageName) { mutableStateOf(currentRule) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.phone_rules_pick_title_fmt, appLabel)) },
        text = {
            Column {
                Text(
                    text = packageName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
                RULE_OPTIONS.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !alwaysProtected) { choice = option.rule }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = choice == option.rule, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(stringResource(option.labelRes))
                            Text(
                                text = stringResource(option.descRes),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
                if (alwaysProtected) {
                    Text(
                        text = stringResource(R.string.phone_rules_always_protected_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (sensitive && choice == PhoneAppRule.CONFIRM_EACH) {
                    Text(
                        text = stringResource(R.string.phone_rules_financial_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !alwaysProtected && choice != currentRule,
                onClick = { onPick(choice) }
            ) { Text(stringResource(R.string.settings_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) }
        }
    )
}

/** 已设规则的一行：显示名 / 包名 + 规则按钮（点击修改）+ 删除。 */
@Composable
private fun RuleRow(
    appLabel: String,
    packageName: String,
    rule: PhoneAppRule,
    onChange: () -> Unit,
    onRemove: () -> Unit
) {
    val removeDesc = stringResource(R.string.phone_rules_remove_fmt, appLabel)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onChange)
        ) {
            Text(appLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = packageName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        TextButton(onClick = onChange) { Text(ruleLabel(rule)) }
        IconButton(
            onClick = onRemove,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = removeDesc,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/** 候选应用的一行：点击即开始设规则；永远只观察的应用不可设。 */
@Composable
private fun CandidateRow(app: PhoneAppInfo, alwaysProtected: Boolean, onPick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = !alwaysProtected, role = Role.Button, onClick = onPick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (alwaysProtected) {
            Text(
                text = stringResource(R.string.phone_rules_always_protected),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }
}

@Composable
private fun ruleLabel(rule: PhoneAppRule): String = when (rule) {
    PhoneAppRule.BLOCK -> stringResource(R.string.phone_rules_rule_block)
    PhoneAppRule.CONFIRM_EACH -> stringResource(R.string.phone_rules_rule_confirm)
    PhoneAppRule.NORMAL -> stringResource(R.string.phone_rules_rule_normal)
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
    )
}

@Composable
private fun MutedText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline
    )
}
