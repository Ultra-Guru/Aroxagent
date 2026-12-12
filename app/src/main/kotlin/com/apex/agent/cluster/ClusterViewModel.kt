package com.apex.agent.cluster

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.apex.agent.cluster.cognition.CognitionEscalationOutcome
import com.apex.agent.cluster.cognition.CognitionEscalationRequest
import com.apex.agent.cluster.cognition.CognitionEscalationStatus
import com.apex.agent.cluster.cognition.CognitionPhaseTransition
import com.apex.agent.cluster.cognition.CognitionTraceEvent
import com.apex.agent.cluster.cognition.CognitionTraceSink
import com.apex.agent.cluster.model.AcceptanceCriterion
import com.apex.agent.cluster.model.ClusterBudget
import com.apex.agent.cluster.model.ClusterEvidenceKind
import com.apex.agent.cluster.model.ClusterRunState
import com.apex.agent.cluster.stream.ClusterStreamEvent
import com.apex.agent.cluster.model.ClusterTask
import com.apex.agent.cluster.model.ClusterToolIds
import com.apex.agent.cluster.model.CognitionPhase
import com.apex.agent.cluster.model.GoalContract
import com.apex.agent.cluster.model.StreamVisibility
import com.apex.agent.cluster.runtime.ClusterRuntime
import com.apex.agent.cluster.runtime.ClusterRuntimeOptions
import com.apex.agent.cluster.runtime.ClusterUiSnapshot
import com.apex.agent.cluster.tools.ClusterToolCall
import com.apex.agent.core.tools.ToolExecutor
import com.apex.agent.core.tools.ToolRegistry
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

/** 槽位最小卡：槽位 + 最近一行 ticker */
data class ClusterSlotCard(
    val slotId: String,
    val lastLine: String,
)

/** 等用户答复的问题（AskUser / Escalate / 目标不可验证） */
data class ClusterPendingQuestion(
    val question: String,
    val options: List<String>,
)

/** 等用户批准的确认（ClusterGrantGate 的 confirm 钩） */
data class ClusterPendingConfirm(
    val toolId: String,
    val summary: String,
)

/** 集群页面状态：主流只出结论；ticker / 槽位卡 / 置顶 / 详情分层 */
data class ClusterUiState(
    val running: Boolean = false,
    val phase: CognitionPhase? = null,
    val state: ClusterRunState? = null,
    val mainStream: List<String> = emptyList(),
    val ticker: List<String> = emptyList(),
    val slotCards: List<ClusterSlotCard> = emptyList(),
    val pinnedTabs: List<String> = emptyList(),
    val detail: List<String> = emptyList(),
    val finalAnswer: String = "",
    val tokensUsed: Long = 0L,
    val budgetTokens: Long = 0L,
    val pendingQuestion: ClusterPendingQuestion? = null,
    val pendingConfirm: ClusterPendingConfirm? = null,
    val error: String? = null,
) {
    val hasTask: Boolean get() = running || finalAnswer.isNotBlank() || error != null
}

/**
 * Agent 集群页面 ViewModel —— 与 Coding 模式完全隔离的独立状态面：
 * 不注入 `@Named("code")` 引擎、不共享 Coding 的会话 / 流 / 存储；
 * 唯一复用的是主工具注册表（角色卡通用工具按 id 委托执行，注册仍是槽位私有的）。
 */
@HiltViewModel
class ClusterViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val slotAgent: ApexClusterSlotAgent,
    private val settings: ClusterSettingsStore,
    registry: ToolRegistry,
    mainExecutor: ToolExecutor,
) : ViewModel() {

    private var runtime: ClusterRuntime? = null
    private var pendingAnswer: CompletableDeferred<String>? = null
    private var pendingConfirmChoice: CompletableDeferred<Boolean>? = null

    private val _ui = MutableStateFlow(ClusterUiState())
    val ui: StateFlow<ClusterUiState> = _ui.asStateFlow()

    /** 启动一次集群任务：goal 必填；acceptance 逐条映射为 TEST 证据的验收条件 */
    fun start(goal: String, acceptance: List<String>) {
        val objective = goal.trim()
        if (objective.isBlank() || _ui.value.running) return
        val criteria = acceptance.mapNotNull { it.trim().takeIf(String::isNotBlank) }
            .map { AcceptanceCriterion(text = it, evidenceKind = ClusterEvidenceKind.TEST) }
        val task = ClusterTask(
            id = "task-" + System.currentTimeMillis(),
            goal = GoalContract(objective = objective, acceptance = criteria),
            policyVersion = "builtin@1",
            createdAt = System.currentTimeMillis(),
            budget = ClusterBudget(id = "budget:cluster", taskTokens = TASK_TOKEN_BUDGET),
        )
        val options = ClusterRuntimeOptions(
            escalation = ::onEscalation,
            confirm = ::onConfirm,
            globalToolSource = { id -> registry.getTool(id) },
            globalToolExecutor = mainExecutor,
            maxSlots = settings.maxSlots(),
        )
        val rt = ClusterRuntime(slotAgent, options)
        runtime = rt
        _ui.value = ClusterUiState(running = true, budgetTokens = task.budget.taskTokens)
        viewModelScope.launch {
            val collector = launch { collectRuntime(rt) }
            val result = rt.run(task, TraceCollector())
            collector.cancel()
            _ui.update {
                it.copy(
                    running = false,
                    finalAnswer = result.finalAnswer.ifBlank { it.finalAnswer },
                    error = if (result.state == ClusterRunState.FAILED) result.reason else null,
                )
            }
        }
    }

    fun answer(text: String) {
        pendingAnswer?.complete(text.trim())
    }

    fun dismissQuestion() {
        pendingAnswer?.cancel()
    }

    fun decideConfirm(approve: Boolean) {
        pendingConfirmChoice?.complete(approve)
    }

    /** 用户终止（TERMINATE 用户动作直通口） */
    fun terminate() {
        val rt = runtime ?: return
        viewModelScope.launch {
            rt.uiCommand(ClusterToolIds.TERMINATE, """{"taskId":""}""")
            refreshSnapshot()
        }
    }

    fun pin(slotId: String) {
        val rt = runtime ?: return
        viewModelScope.launch {
            rt.uiCommand(ClusterToolIds.PIN_TAB, """{"slotId":"$slotId"}""")
            refreshSnapshot()
        }
    }

    fun unpin(slotId: String) {
        val rt = runtime ?: return
        viewModelScope.launch {
            rt.uiCommand(ClusterToolIds.UNPIN_TAB, """{"slotId":"$slotId"}""")
            refreshSnapshot()
        }
    }

    /** ticker：full / action / off（UI 内部命令直通口） */
    fun setTickerMode(mode: String) {
        val rt = runtime ?: return
        viewModelScope.launch {
            rt.uiCommand(ClusterToolIds.SET_TICKER, """{"tickerMode":"$mode"}""")
            refreshSnapshot()
        }
    }

    private suspend fun onEscalation(request: CognitionEscalationRequest): CognitionEscalationOutcome {
        val deferred = CompletableDeferred<String>()
        pendingAnswer = deferred
        _ui.update { it.copy(pendingQuestion = ClusterPendingQuestion(request.question, request.options)) }
        val answered = runCatching { withTimeout(ESCALATION_TIMEOUT_MS) { deferred.await() } }.getOrNull()
        pendingAnswer = null
        _ui.update { it.copy(pendingQuestion = null) }
        return if (answered != null && answered.isNotBlank()) {
            CognitionEscalationOutcome(CognitionEscalationStatus.ANSWERED, answered)
        } else {
            CognitionEscalationOutcome(CognitionEscalationStatus.TIMEOUT)
        }
    }

    private suspend fun onConfirm(call: ClusterToolCall): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        pendingConfirmChoice = deferred
        _ui.update {
            it.copy(pendingConfirm = ClusterPendingConfirm(call.toolId, call.arguments.take(200)))
        }
        val approved = runCatching { withTimeout(CONFIRM_TIMEOUT_MS) { deferred.await() } }.getOrNull() ?: false
        pendingConfirmChoice = null
        _ui.update { it.copy(pendingConfirm = null) }
        return approved
    }

    /** 事件分流：STREAM → 主流；TICKER → 槽位卡 + ticker 行；其余 → 详情 */
    private suspend fun collectRuntime(rt: ClusterRuntime) {
        var waited = 0
        while (rt.journal == null && waited < SESSION_WAIT_POLLS && isActive) {
            delay(SESSION_WAIT_MS)
            waited += 1
        }
        val journal = rt.journal ?: return
        journal.events().collect { event ->
            route(event)
            refreshSnapshot()
        }
    }

    private fun route(event: ClusterStreamEvent) {
        when (event.visibility) {
            StreamVisibility.STREAM -> _ui.update { it.copy(mainStream = (it.mainStream + event.text).takeLast(30)) }

            StreamVisibility.TICKER -> {
                val line = "[${event.slotId ?: "lead"}] ${event.text}"
                _ui.update { state ->
                    val cards = if (event.slotId == null) {
                        state.slotCards
                    } else {
                        val others = state.slotCards.filterNot { it.slotId == event.slotId }
                        others + ClusterSlotCard(event.slotId ?: "", event.text)
                    }
                    state.copy(
                        ticker = (state.ticker + line).takeLast(40),
                        slotCards = cards,
                    )
                }
            }

            else -> _ui.update { state ->
                val line = "${event.kind.name} ${event.slotId ?: "-"} ${event.text}".trim()
                state.copy(detail = (state.detail + line).takeLast(200))
            }
        }
    }

    private suspend fun refreshSnapshot() {
        val snapshot: ClusterUiSnapshot = runtime?.uiSnapshot() ?: return
        _ui.update { state ->
            state.copy(
                phase = snapshot.phase,
                state = snapshot.state,
                pinnedTabs = snapshot.pinnedTabs,
                tokensUsed = snapshot.usedTokens,
                finalAnswer = state.finalAnswer.ifBlank { snapshot.finalAnswer },
            )
        }
    }

    /** 认知轨迹落点：相位切换经 refreshSnapshot 反映到页面，不重复转发 */
    private class TraceCollector : CognitionTraceSink {
        override suspend fun emit(event: CognitionTraceEvent) = Unit

        override suspend fun transition(transition: CognitionPhaseTransition) = Unit
    }

    companion object {
        private const val TASK_TOKEN_BUDGET: Long = 200_000L
        private const val ESCALATION_TIMEOUT_MS: Long = 15 * 60_000L
        private const val CONFIRM_TIMEOUT_MS: Long = 10 * 60_000L
        private const val SESSION_WAIT_MS: Long = 50L
        private const val SESSION_WAIT_POLLS: Int = 400
    }
}
