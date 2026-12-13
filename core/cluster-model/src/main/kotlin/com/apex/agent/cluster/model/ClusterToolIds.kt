package com.apex.agent.cluster.model

/**
 * 集群专属工具 ID（方案 §11.3 表 18–24 逐行枚举）：PascalCase、Cluster 前缀。
 *
 * 全部 CATALOG 档、0 个进 CORE（不污染单 agent 常驻上下文）。工具实现在
 * :core:cluster-tools，每个工具类用字符串字面量重复声明自己的 ID（供
 * scripts/check_tool_ids.py 静态解析与计数）；本表是 ticker 文案、角色卡与
 * 唯一性测试的真源。表 24 末行的 ClusterRecall / ClusterSaveFact /
 * ClusterQuarantine 是三个工具（方案标题的「58」未把它们逐个计入），逐行展开共 62 个。
 */
object ClusterToolIds {
    // 任务与图组（12）
    const val CREATE_TASK = "ClusterCreateTask"
    const val UPDATE_TOPOLOGY = "ClusterUpdateTopology"
    const val DECOMPOSE = "ClusterDecompose"
    const val ASSIGN_SLOT = "ClusterAssignSlot"
    const val MATERIALIZE_CONTEXT = "ClusterMaterializeContext"
    const val DISPATCH = "ClusterDispatch"
    const val SYNTHESIZE = "ClusterSynthesize"
    const val PAUSE = "ClusterPause"
    const val RESUME = "ClusterResume"
    const val TAKEOVER = "ClusterTakeover"
    const val TERMINATE = "ClusterTerminate"
    const val REPLAN = "ClusterReplan"

    // 上下文、黑板与产物组（10）
    const val FORK_CONTEXT = "ClusterForkContext"
    const val PUBLISH_CONTRACT = "ClusterPublishContract"
    const val READ_BLACKBOARD = "ClusterReadBlackboard"
    const val PUBLISH_FACT = "ClusterPublishFact"
    const val COMPARE_AND_SWAP_FACT = "ClusterCompareAndSwapFact"
    const val SUBMIT_ARTIFACT = "ClusterSubmitArtifact"
    const val GET_ARTIFACT = "ClusterGetArtifact"
    const val LIST_ARTIFACTS = "ClusterListArtifacts"
    const val ATTACH_EVIDENCE = "ClusterAttachEvidence"
    const val EXPORT_EVIDENCE_PACK = "ClusterExportEvidencePack"

    // 通信与协商组（8）
    const val SEND_MESSAGE = "ClusterSendMessage"
    const val BROADCAST = "ClusterBroadcast"
    const val ASK_PEER = "ClusterAskPeer"
    const val ASK_USER = "ClusterAskUser"
    const val NEGOTIATE = "ClusterNegotiate"
    const val VOTE = "ClusterVote"
    const val ARBITRATE = "ClusterArbitrate"
    const val HANDOFF = "ClusterHandoff"

    // 认知策略组（7）
    const val SET_PHASE = "ClusterSetPhase"
    const val ESTIMATE_TOKEN_BUDGET = "ClusterEstimateTokenBudget"
    const val SELECT_TOPOLOGY = "ClusterSelectTopology"
    const val SELECT_STRATEGY = "ClusterSelectStrategy"
    const val ESCALATE = "ClusterEscalate"
    const val SET_STOP_CONDITION = "ClusterSetStopCondition"
    const val LOAD_COGNITION_POLICY = "ClusterLoadCognitionPolicy"

    // 验证链组（7）
    const val DISJOINT_AUDIT = "ClusterDisjointAudit"
    const val RUN_LOCAL_GATE = "ClusterRunLocalGate"
    const val SUBMIT_EVIDENCE = "ClusterSubmitEvidence"
    const val REQUEST_REVIEW = "ClusterRequestReview"
    const val MERGE_QUEUE = "ClusterMergeQueue"
    const val REJECT_PARALLEL = "ClusterRejectParallel"
    const val VERIFY_ARTIFACT = "ClusterVerifyArtifact"

    // 工作区、沙箱与远端组（8）
    const val ACQUIRE_WORKTREE = "ClusterAcquireWorktree"
    const val ACQUIRE_TMUX_SESSION = "ClusterAcquireTmuxSession"
    const val RELEASE_WORKSPACE = "ClusterReleaseWorkspace"
    const val ACQUIRE_PTY = "ClusterAcquirePty"
    const val SYNC_REMOTE_ARTIFACT = "ClusterSyncRemoteArtifact"
    const val RUN_REMOTE_COMMAND = "ClusterRunRemoteCommand"
    const val BROWSER_LEASE = "ClusterBrowserLease"
    const val A11Y_LEASE = "ClusterA11yLease"

    // 可观测、UI 与记忆组（10）
    const val QUERY_AUDIT = "ClusterQueryAudit"
    const val EXPORT_TRACE = "ClusterExportTrace"
    const val GET_COST = "ClusterGetCost"
    const val GET_CAPACITY = "ClusterGetCapacity"
    const val PIN_TAB = "ClusterPinTab"
    const val UNPIN_TAB = "ClusterUnpinTab"
    const val SET_TICKER = "ClusterSetTicker"
    const val RECALL = "ClusterRecall"
    const val SAVE_FACT = "ClusterSaveFact"
    const val QUARANTINE = "ClusterQuarantine"

    /** 任务与图（12） */
    val TASK_GRAPH: List<String> = listOf(
        CREATE_TASK, UPDATE_TOPOLOGY, DECOMPOSE, ASSIGN_SLOT, MATERIALIZE_CONTEXT, DISPATCH,
        SYNTHESIZE, PAUSE, RESUME, TAKEOVER, TERMINATE, REPLAN,
    )

    /** 上下文、黑板与产物（10） */
    val CONTEXT: List<String> = listOf(
        FORK_CONTEXT, PUBLISH_CONTRACT, READ_BLACKBOARD, PUBLISH_FACT, COMPARE_AND_SWAP_FACT,
        SUBMIT_ARTIFACT, GET_ARTIFACT, LIST_ARTIFACTS, ATTACH_EVIDENCE, EXPORT_EVIDENCE_PACK,
    )

    /** 通信与协商（8） */
    val COMMS: List<String> = listOf(
        SEND_MESSAGE, BROADCAST, ASK_PEER, ASK_USER, NEGOTIATE, VOTE, ARBITRATE, HANDOFF,
    )

    /** 认知策略（7） */
    val COGNITION: List<String> = listOf(
        SET_PHASE, ESTIMATE_TOKEN_BUDGET, SELECT_TOPOLOGY, SELECT_STRATEGY, ESCALATE,
        SET_STOP_CONDITION, LOAD_COGNITION_POLICY,
    )

    /** 验证链（7） */
    val VERIFY: List<String> = listOf(
        DISJOINT_AUDIT, RUN_LOCAL_GATE, SUBMIT_EVIDENCE, REQUEST_REVIEW, MERGE_QUEUE,
        REJECT_PARALLEL, VERIFY_ARTIFACT,
    )

    /** 工作区、沙箱与远端（8） */
    val WORKSPACE: List<String> = listOf(
        ACQUIRE_WORKTREE, ACQUIRE_TMUX_SESSION, RELEASE_WORKSPACE, ACQUIRE_PTY,
        SYNC_REMOTE_ARTIFACT, RUN_REMOTE_COMMAND, BROWSER_LEASE, A11Y_LEASE,
    )

    /** 可观测、UI 与记忆（10） */
    val OBSERVE: List<String> = listOf(
        QUERY_AUDIT, EXPORT_TRACE, GET_COST, GET_CAPACITY, PIN_TAB, UNPIN_TAB, SET_TICKER,
        RECALL, SAVE_FACT, QUARANTINE,
    )

    /** UI 内部命令：走 ClusterEvent 通道，不注入模型提示词（避免模型乱 pin） */
    val UI_INTERNAL: Set<String> = setOf(PIN_TAB, UNPIN_TAB, SET_TICKER)

    /** 默认常驻的 6 个导航级入口（其余按相位与 ToolGrant 注入） */
    val NAVIGATION_ENTRY: List<String> = listOf(
        CREATE_TASK, DECOMPOSE, DISPATCH, READ_BLACKBOARD, SUBMIT_ARTIFACT, ASK_USER,
    )

    val ALL: List<String> = TASK_GRAPH + CONTEXT + COMMS + COGNITION + VERIFY + WORKSPACE + OBSERVE

    /** 逐行枚举的总数（方案标题写 58，未把表 24 末行记忆三工具逐个计入） */
    const val COUNT: Int = 62

    private val ALL_SET: Set<String> = ALL.toSet()

    fun isClusterTool(id: String): Boolean = id in ALL_SET
}
