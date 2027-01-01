package com.arox.agent.di

import android.content.Context
import com.arox.agent.core.code.CodeAgentEngine
import com.arox.agent.core.code.CodeContextProvider
import com.arox.agent.core.code.CodeConversationMemory
import com.arox.agent.core.code.RulesProvider
import com.arox.agent.core.llm.ModelRole
import com.arox.agent.core.llm.runtime.ModelRoleRouter
import com.arox.agent.core.codetools.CodeWorkspaceRoots
import com.arox.agent.core.codetools.git.GitCommandRunner
import com.arox.agent.core.codetools.tools.CodeTodoTool
import com.arox.agent.git.ProotGitCommandRunner
import com.arox.agent.github.GithubTokenManager
import com.arox.agent.platform.terminal.proot.PRootCapabilitySource
import com.arox.agent.platform.terminal.proot.PRootHostEnvironment
import com.arox.agent.core.engine.AgentConfig
import com.arox.agent.core.engine.AgentEngine
import com.arox.agent.core.engine.AgentMode
import com.arox.agent.core.engine.ApexAgentEngine
import com.arox.agent.core.engine.EngineRoleGrants
import com.arox.agent.tools.BrowserRoleAuth
import com.arox.agent.tools.ProotCommandSpawner
import com.arox.agent.core.code.thinking.CodeAdaptiveThinkingSelector
import com.arox.agent.core.code.thinking.CodeThinkingLevel
import com.arox.agent.core.engine.compression.ContextCompressor
import com.arox.agent.core.engine.ExecutionMemoryObserver
import com.arox.agent.core.llm.LlmClient
import com.arox.agent.core.llm.runtime.ModelRuntime
import com.arox.agent.core.tools.ToolExecutor
import com.arox.agent.core.tools.ToolRegistry
import com.arox.agent.core.tools.catalog.ToolActivationStore
import com.arox.agent.core.tools.skill.SkillRegistry
import com.arox.agent.platform.code.ws.CodeWorkspaceManager
import com.arox.agent.ui.screen.code.history.CodeHistoryStore
import com.arox.agent.ui.screen.code.session.CodeSessionStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Named
import javax.inject.Singleton

/**
 * # Code Module — Coding 模式 DI 装配
 *
 * Coding 模式与 Agent 模式**同级别**：独立的引擎实例（@Named("code")）、独立的
 * 会话记忆（per-workspace 隔离），但**共享**全部能力基础设施：
 *
 * | 共享单例 | 互用效果 |
 * |---|---|
 * | ToolRegistry / ToolExecutor | 110+ 工具 + v3 门控/熔断/重试 + v4 目录 —— 两模式同一套规则 |
 * | SkillRegistry | prompt 型技能注入两模式系统提示词（安装即生效） |
 * | McpManager | McpSearchWebSearch / McpGithub* 一等工具两模式可用 |
 * | ModelRuntime | 多模型角色路由（PRIMARY/VISION/REASONING/SUMMARY） |
 * | CS-Mem observer | 编码动作同样进入认知记忆 |
 *
 * 引擎构造不重写 Agent Loop：CodeAgentEngine 是 ApexAgentEngine 的薄包装，
 * 编码行为经 additionalSystemContext 通道注入（见 [com.arox.agent.core.code.CodePrompts]）。
 */
@Module
@InstallIn(SingletonComponent::class)
object CodeModule {

    /** 共享 todo 工具单例（注册表与 CodeViewModel 看同一份状态）。 */
    @Provides
    @Singleton
    fun provideCodeTodoTool(): CodeTodoTool = CodeTodoTool()

    /**
     * 子 Agent / 终端命令仪表盘只读观察层（fleet 包，Spec §3.3）：
     * VM（事件旁路 / 会话换号）与装配层观察者（SubAgentRunner 旁路）共享
     * **同一单例**——store.currentConversationId() 即「会话级 Provider」的
     * 唯一事实源（会话边界换号，两通道同源不串台）。纯内存态、不落盘。
     */
    @Provides
    @Singleton
    fun provideAgentFleetStore(): com.arox.agent.ui.screen.code.fleet.AgentFleetStore =
        com.arox.agent.ui.screen.code.fleet.AgentFleetStore()

    /**
     * SubAgentRunner 的观察者接线（Spec §3.2 通道二/三）：装配层在 onStart
     * 时从 store 读 conversationId 绑定 runId——不可用降级 unbound 桶
     * （不展示）；迟到旧 id 事件由 store 丢弃。
     */
    @Provides
    @Singleton
    fun provideFleetSubAgentObserver(
        store: com.arox.agent.ui.screen.code.fleet.AgentFleetStore
    ): com.arox.agent.core.code.subagent.SubAgentObserver =
        com.arox.agent.ui.screen.code.fleet.FleetSubAgentObserver(store)

    /** AUTO 档自治选档器（纯函数无状态；VM 发送前预检 + 运行中深水区升级观察）。 */
    @Provides
    @Singleton
    fun provideCodeAdaptiveThinkingSelector(): CodeAdaptiveThinkingSelector =
        CodeAdaptiveThinkingSelector()

    /**
     * 编码会话 UI 快照仓库（#152）：按 workspaceId 存消息/todos/lastActiveFile。
     *
     * ⚠️ baseDir 必须与引擎记忆目录（code_memory）隔离——两者都以 ws_<id>.json
     * 命名，同目录会静默互相覆盖（引擎侧存 API 级完整历史，本仓库存 UI 展示态）。
     */
    @Provides
    @Singleton
    fun provideCodeSessionStore(@ApplicationContext context: Context): CodeSessionStore {
        return CodeSessionStore(File(context.filesDir, "code_sessions"))
    }

    /**
     * Coding 历史对话归档仓库（v1.4.10）：新会话先归档（UI 快照 + 引擎记忆
     * 原文件），历史面板可恢复/删除。目录约定：code_history 与引擎记忆目录
     * code_memory 同层隔离。
     */
    @Provides
    @Singleton
    fun provideCodeHistoryStore(@ApplicationContext context: Context): CodeHistoryStore {
        return CodeHistoryStore(
            baseDir = File(context.filesDir, "code_history"),
            deepMemoryDir = File(context.filesDir, "code_memory")
        )
    }

    /**
     * git 命令执行通道（#153）：宿主无 git 二进制，git 预装在 PRoot Ubuntu
     * rootfs 内；工作区恒定 bind 为 guest /workspace（与终端会话同源）。
     * rootfsBaseDir / hostEnvironment / persistentHome 与 McpModule 的
     * ProotMcpProcessLauncher 接线同款约定（TerminalModule 提供）。
     * v3 S3（G2）：注入 GitHub PAT 供应器——已连接时 git clone/push 等经
     * 凭据桥真实可用（见 GithubTerminalEnvInjector）。
     */
    @Provides
    @Singleton
    fun provideProotGitCommandRunner(
        @ApplicationContext context: Context,
        hostEnvironment: PRootHostEnvironment,
        rootfsBaseDir: File,
        workspaceRoots: CodeWorkspaceRoots,
        capabilitySource: PRootCapabilitySource,
        githubTokenManager: GithubTokenManager
    ): GitCommandRunner {
        return ProotGitCommandRunner(
            hostEnv = hostEnvironment.hostEnv(),
            libprootPath = hostEnvironment.prootBinary.absolutePath,
            rootfsDir = rootfsBaseDir,
            isRootfsReady = { ProotCommandSpawner.isRootfsResolvable(rootfsBaseDir) },
            workspaceRoots = workspaceRoots,
            persistentHomeDir = File(context.filesDir, "linux/home"),
            // T92：argv 能力门（与终端会话/apt 同款版本自适应）
            capabilities = capabilitySource::invoke,
            // v3 S3（G2）：GitHub 凭据供应（未连接返回 null = 不注入）
            gitHubTokenProvider = { githubTokenManager.getToken() }
        )
    }

    /** 工作区管理器（创建/列出/删除/激活 + 环境探测）。 */
    @Provides
    @Singleton
    fun provideCodeWorkspaceManager(
        @ApplicationContext context: Context
    ): CodeWorkspaceManager {
        // 工作区物理目录与 LinuxWorkspaceManager 同源父目录
        // （<filesDir>/linux/workspaces/）—— code_* 工具、terminal 会话、
        // Agent 文件工具三方看同一份文件；default 工作区即 Agent 沙箱根。
        val base = File(context.filesDir, "linux/workspaces")
        val index = File(context.filesDir, "code_workspaces")
        return CodeWorkspaceManager(workspacesBaseDir = base, indexDir = index)
    }

    /** CodeWorkspaceRoots 契约绑定（code_* 工具的动态根解析）。 */
    @Provides
    @Singleton
    fun provideCodeWorkspaceRoots(manager: CodeWorkspaceManager): CodeWorkspaceRoots = manager

    /** JIT 上下文提供者（环境探测 + 项目统计 → 系统提示词）。 */
    @Provides
    @Singleton
    fun provideCodeContextProvider(manager: CodeWorkspaceManager): CodeContextProvider {
        return object : CodeContextProvider {
            override fun provide(workspaceRoot: File, activeFile: String?): String? {
                // system 工作区（根 = /，2026-10 默认整个系统）：全系统根不做
                // 环境嗅探/项目统计 —— 深度遍历宿主根既慢又无项目语义。
                if (workspaceRoot.absolutePath == "/") return null
                val env = manager.detectEnvironment(workspaceRoot)
                val stats = manager.projectStats(workspaceRoot)
                return listOfNotNull(env.summary, stats).joinToString(" · ").ifBlank { null }
            }
        }
    }

    /** per-workspace 对话记忆（文件式，按 workspaceId 分片）。 */
    @Provides
    @Singleton
    fun provideCodeConversationMemory(@ApplicationContext context: Context): CodeConversationMemory {
        return CodeConversationMemory(File(context.filesDir, "code_memory"))
    }

    /**
     * Coding 引擎（@Named("code")）。
     *
     * 2026-12：kit 三条思考线（标准 standard-loop / 织造 loom-weave / 信使
     * courier-dispatch）已退役——评审结论是「五套循环同时活着，每个特性都要
     * 写两遍」。现仅存两条路径，都由 [ApexAgentEngine] 承载：
     * - 经典深潜线：ReAct 主循环（`executeBuildLoop`，七档思考画像）；
     * - Mcode Sgc 内核：`AgentConfig.kernelLoopEnabled`（设置「推理内核」= mcode）。
     *
     * 返回 [CodeAgentEngine]（包装层）而非内层引擎：FusionModule 的引擎人设
     * 注入端口以 `as? ApexAgentEngine` 识别注入目标——直接返回内层引擎会让
     * 原本静默关闭的注入口意外打开。
     */
    @Provides
    @Singleton
    @Named("code")
    fun provideCodeAgentEngine(
        llmClient: LlmClient,
        toolRegistry: ToolRegistry,
        toolExecutor: ToolExecutor,
        contextCompressor: ContextCompressor,
        skillRegistry: SkillRegistry,
        privilegeInfoProvider: com.arox.agent.core.engine.PrivilegeInfoProvider,
        environmentInfoProvider: com.arox.agent.core.engine.EnvironmentInfoProvider,
        memoryObserver: ExecutionMemoryObserver,
        connectedServicesProvider: AndroidConnectedServicesProvider,
        modelRuntime: ModelRuntime,
        codeMemory: CodeConversationMemory,
        codeContextProvider: CodeContextProvider,
        // Issue #165：生命周期钩子派发口（coding 引擎实例同样接入）
        hookRunner: com.arox.agent.core.engine.HookRunner,
        // 技能渐进披露：与 Agent 模式共享同一激活存储（SkillActivate 工具
        // 写入的是全局单例；coding 引擎读同一份才能让装备即时生效——
        // 也避免 46 技能全量注入撞爆 coding 请求体积）。
        skillActivation: com.arox.agent.core.tools.skill.SkillActivationStore,
        // 上下文策略档位 / 推理内核选择的实时设置源（压缩门与 AgentConfig 读取）
        settingsRepository: com.arox.agent.ui.screen.settings.SettingsRepository,
        // v3 GOAL 模式：目标验收协调器（与 Agent 屏共享单例；深潜线引擎挂
        // 每轮验收钩子，见 ApexAgentEngine.goalCoordinator）
        goalCoordinator: com.arox.agent.core.engine.goal.GoalModeCoordinator,
        // #395 abort 语义收口：弹窗提问（AskUserChoice/权限门）随 abort 即时收场，
        // 引擎流不再吃满 5 分钟超时（取消卡死根因）
        userQuestionBridge: com.arox.agent.core.engine.UserQuestionBridge,
        // P97：Prompt 快照源挂载（PromptDump / PromptSectionList 工具数据源）
        promptPipelineHolder: PromptPipelineHolder,
        // P99：上下文策略状态源（ContextPolicyGet 数据源；压缩门读设置档位）
        contextPolicyStateHolder: ContextPolicyStateHolder
    ): AgentEngine {
        // 工具循环 v2 + 限速友好：设置层快照拍平进编码引擎（与 Agent 屏
        // AgentModule 同源字段；maxIterations 0 = 无上限哨兵）。
        val agentSettings = settingsRepository.agentSettings.value
        val richPayload = agentSettings.rateLimitFriendly && agentSettings.rateLimitRichPayload
        // Issue #222 真接线：上下文预算取默认模型 Profile 的 contextWindow
        //（8k 模型不再按 128k 满打满算地压水位/触发压缩），缺失/非法回退
        // 全局 maxContextTokens 设置值。UI 侧圆环分母同源（CodeUsageOps.
        // contextWindowTokens），引擎快照与圆环口径一致。
        val codeContextWindow = settingsRepository.profiles.value
            .firstOrNull { it.isDefault }
            ?.effectiveContextWindow(agentSettings.maxContextTokens)
            ?: agentSettings.maxContextTokens
        // 真机 P0 修复（browser_* 从未到达模型）：计划层角色过滤与调用层 RoleGate /
        // 目录层 ToolSearch 同源 —— AgentConfig.grantedRoles 此前从未被 DI 填充（恒空集），
        // EngineToolPlanner 据此把 41 个 browser_* 整行剔除，关限制 / 激活专家模板均无效。
        // 每轮计划现取 BrowserRoleAuth（设置开关 + 模板授予，热生效）；子代理不继承。
        EngineRoleGrants.install { BrowserRoleAuth.currentGrants() }
        val codeConfig = AgentConfig(
            mode = AgentMode.BUILD,
            thinkingLevel = CodeThinkingLevel.STANDARD.toAgentLevel(),
            maxIterations = 40,
            toolCallParallelism = agentSettings.toolCallParallelism,
            maxContextTokens = codeContextWindow,
            // 压缩三件套真接线（用户反馈"假设置"）：基准改读设置值，不再硬编码。
            // 富载荷模式按其产品语义在用户基准上做增量抬升 —— ×2 / +0.05 / +3，
            // 与旧硬编码对的差值完全一致（8k→16k、0.8→0.85、6→9），默认用户零行为漂移；
            // 用户显式改过设置后，改动真实生效（设置页"重启生效"提示已覆盖 DI 快照语义）。
            maxToolOutputLength = (if (richPayload) agentSettings.maxToolOutputLength * 2
            else agentSettings.maxToolOutputLength).coerceIn(200, 100_000),
            compressionThreshold = (if (richPayload) agentSettings.compressionThreshold + 0.05f
            else agentSettings.compressionThreshold).coerceIn(0.5f, 0.95f),
            preserveRecentTurns = (if (richPayload) agentSettings.preserveRecentTurns + 3
            else agentSettings.preserveRecentTurns).coerceIn(1, 50),
            // 2026-12 上下文管理：输出预留 = 窗口的 8%（钳制 1K..8K）——回复也要占窗口，
            // 压缩门不再压到「刚好卡线」（8K 窗口 ≈ 1K / 128K 窗口 ≈ 8K）。
            reserveOutputTokens = (codeContextWindow * 0.08f).toInt().coerceIn(1_024, 8_192),
            // 推理内核选择：mcode = SgcKernel（K8 迁移开关的用户入口）
            kernelLoopEnabled = agentSettings.reasoningKernel == "mcode",
            // #197 工位作用域：coding 引擎只注入 coding/all 编码技能
            // （与 Agent 屏的聊天技能提示词层完全独立）
            skillScope = "coding"
        )
        // P97：深潜线引擎先取引用（构造后 promptPipeline 挂给 PromptDump 工具）
        val deepDiveDelegate = ApexAgentEngine(
                llmClient = llmClient,
                toolRegistry = toolRegistry,
                toolExecutor = toolExecutor,
                config = codeConfig,
                memory = codeMemory,
                contextCompressor = contextCompressor,
                skillRegistry = skillRegistry,
                privilegeInfoProvider = privilegeInfoProvider,
                environmentInfoProvider = environmentInfoProvider,
                memoryObserver = memoryObserver,
                connectedServicesProvider = connectedServicesProvider,
                modelRuntime = modelRuntime,
                // 独立激活存储：ToolOpen 的会话激活不与 Agent 模式互相污染
                toolActivation = ToolActivationStore(),
                // Issue #165：coding 引擎同样接入生命周期钩子（会话/回合/压缩事件）
                hookRunner = hookRunner,
                // 技能激活共享（见参数 KDoc）：目录 + 已装备方法论注入。
                skillActivation = skillActivation,
                // v3 GOAL 模式：每轮收尾快速模型验收（无目标时零行为差异）
                goalCoordinator = goalCoordinator,
                // #395 abort 语义收口（与 Agent 屏同源）：取消任务时同步
                // 收口桥接层挂起的提问/权限弹窗
                userQuestionGateway = userQuestionBridge
        )
        val deepDive = CodeAgentEngine(
            delegate = deepDiveDelegate,
            codeMemory = codeMemory,
            contextProvider = codeContextProvider,
            // Issue #164：规则提供者（无状态可直 new）——refreshContext 时
            // 组装 Global/Project Rules 追加进 additionalSystemContext
            rulesProvider = RulesProvider()
        )
        // P97：深潜线引擎的 Prompt 段级管道挂载（PromptDump / PromptSectionList
        // 的快照源；kit 三线提示词在库内组装不可及，快照 line 字段如实标注）
        promptPipelineHolder.attach(deepDiveDelegate.promptPipeline)
        // P99：上下文策略状态源挂载（ContextPolicyGet 同源读引擎状态）+
        // 压缩门档位通道（SettingsRepository.contextPolicyPreset 实时读取）
        contextPolicyStateHolder.attach(deepDiveDelegate::currentContextPolicyState)
        deepDiveDelegate.contextPolicyPresetProvider = {
            settingsRepository.agentSettings.value.contextPolicyPreset.takeIf { it != 0 }
        }
        return deepDive
    }
}
