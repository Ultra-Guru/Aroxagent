package com.apex.agent.cluster.model

/** 认知策略 ID（策略是数据：可装载、可版本化；@ 后为策略版本） */
object ClusterPolicyIds {
    const val LEAD_BALANCED = "lead.balanced@v1"
    const val SCOUT_READONLY = "scout.readonly@v1"
    const val WORKER_TDD = "worker.tdd@v1"
    const val WORKER_IMPL = "worker.impl@v1"
    const val WORKER_DOCS = "worker.docs@v1"
    const val WORKER_HARNESS = "worker.harness@v1"
    const val WORKER_TERMINAL = "worker.terminal@v1"
    const val WORKER_BROWSER = "worker.browser@v1"
    const val REVIEWER_ADVERSARIAL = "reviewer.adversarial@v1"
    const val REVIEWER_SECURITY = "reviewer.security@v1"
    const val REVIEWER_PERF = "reviewer.perf@v1"
    const val SYNTHESIZER_EVIDENCE = "synthesizer.evidence@v1"
    const val ARBITER_EVIDENCE = "arbiter.evidence@v1"

    val ALL: List<String> = listOf(
        LEAD_BALANCED,
        SCOUT_READONLY,
        WORKER_TDD,
        WORKER_IMPL,
        WORKER_DOCS,
        WORKER_HARNESS,
        WORKER_TERMINAL,
        WORKER_BROWSER,
        REVIEWER_ADVERSARIAL,
        REVIEWER_SECURITY,
        REVIEWER_PERF,
        SYNTHESIZER_EVIDENCE,
        ARBITER_EVIDENCE,
    )
}

/**
 * 角色卡模板库（方案附录 C，10 张）。禁写路径按角色写死，由 ClusterToolGrant.pathGlobs
 * 在执行层强制，不靠提示词自觉；allowedTools 里的通用工具（Read / Edit / Write /
 * SearchFiles / ShellExecute / Browser*）引用本仓既有 ID，其余为集群专属工具。
 */
object ClusterRoleCatalog {
    const val ARCHITECT = "architect"
    const val ANDROID_EXPERT = "android-expert"
    const val VERIFIER = "verifier"
    const val DOC_WRITER = "doc-writer"
    const val TEST_ENGINEER = "test-engineer"
    const val REVERSE_ENGINEER = "reverse-engineer"
    const val TERMINAL_ENGINEER = "terminal-engineer"
    const val BROWSER_ENGINEER = "browser-engineer"
    const val SECURITY_AUDITOR = "security-auditor"
    const val PERFORMANCE_ANALYST = "performance-analyst"

    /** 生产源码：除实现类角色外一律禁写 */
    private val SOURCE_PATHS = listOf("src/main/kotlin", "app/src/main/kotlin")

    val ALL: List<AgentCard> = listOf(
        AgentCard(
            roleId = ARCHITECT,
            name = "架构师",
            nameEn = "Architect",
            duties = "拆 DAG、写 ContractBlock；禁写源码",
            dutiesEn = "Splits the goal into a DAG and writes ContractBlocks; never writes source",
            policyId = ClusterPolicyIds.LEAD_BALANCED,
            defaultTickerVerb = "拆解",
            defaultTickerVerbEn = "decomposing",
            allowedTools = listOf(
                ClusterToolIds.DECOMPOSE, ClusterToolIds.PUBLISH_CONTRACT, ClusterToolIds.DISJOINT_AUDIT,
            ),
            deniedPathGlobs = SOURCE_PATHS,
            acceptance = listOf("DAG 无环", "每个子任务都有 ContractBlock 与文件归属", "验收条件都映射到证据类型"),
            preferredProfileKind = ClusterProfileKind.CLOUD_STRONG,
            maxConcurrency = 1,
        ),
        AgentCard(
            roleId = ANDROID_EXPERT,
            name = "Android 专家",
            nameEn = "Android expert",
            duties = "Compose / 模块实现；禁改 Gradle 版本",
            dutiesEn = "Compose and module implementation; never bumps Gradle versions",
            policyId = ClusterPolicyIds.WORKER_IMPL,
            defaultTickerVerb = "实现",
            defaultTickerVerbEn = "implementing",
            allowedTools = listOf(
                "Read", "Edit", "Write", "SearchFiles",
                ClusterToolIds.SUBMIT_ARTIFACT, ClusterToolIds.ATTACH_EVIDENCE,
                ClusterToolIds.RUN_LOCAL_GATE, ClusterToolIds.REQUEST_REVIEW,
            ),
            deniedPathGlobs = listOf("gradle/libs.versions.toml"),
            acceptance = listOf("编译通过", "单测通过", "产物已提交并附证据"),
            preferredProfileKind = ClusterProfileKind.CLOUD_CHEAP,
            maxConcurrency = 2,
        ),
        AgentCard(
            roleId = VERIFIER,
            name = "验证师",
            nameEn = "Verifier",
            duties = "异 profile 复现与门禁；禁改被验产物",
            dutiesEn = "Reproduces and gates with a different profile; never edits the artifact under review",
            policyId = ClusterPolicyIds.REVIEWER_ADVERSARIAL,
            defaultTickerVerb = "验证",
            defaultTickerVerbEn = "verifying",
            allowedTools = listOf(
                "Read", "SearchFiles",
                ClusterToolIds.RUN_LOCAL_GATE, ClusterToolIds.VERIFY_ARTIFACT,
                ClusterToolIds.SUBMIT_EVIDENCE, ClusterToolIds.DISJOINT_AUDIT,
            ),
            deniedPathGlobs = SOURCE_PATHS,
            acceptance = listOf("门禁结果附证据", "评审 profile 不同于生产者"),
            preferredProfileKind = ClusterProfileKind.CLOUD_CHEAP,
            maxConcurrency = 2,
        ),
        AgentCard(
            roleId = DOC_WRITER,
            name = "文档师",
            nameEn = "Doc writer",
            duties = "README / 规格 / .changelog；禁改代码",
            dutiesEn = "README, specs and .changelog; never edits code",
            policyId = ClusterPolicyIds.WORKER_DOCS,
            defaultTickerVerb = "写文档",
            defaultTickerVerbEn = "documenting",
            allowedTools = listOf(
                "Read", "Write", "SearchFiles",
                ClusterToolIds.SUBMIT_ARTIFACT, ClusterToolIds.PUBLISH_FACT,
            ),
            deniedPathGlobs = SOURCE_PATHS,
            acceptance = listOf("文档与实现一致", "变更记录已写"),
            preferredProfileKind = ClusterProfileKind.CLOUD_CHEAP,
            maxConcurrency = 2,
        ),
        AgentCard(
            roleId = TEST_ENGINEER,
            name = "测试工程师",
            nameEn = "Test engineer",
            duties = "补单测与 Macrobenchmark；禁改生产逻辑",
            dutiesEn = "Adds unit tests and macrobenchmarks; never edits production logic",
            policyId = ClusterPolicyIds.WORKER_HARNESS,
            defaultTickerVerb = "补测试",
            defaultTickerVerbEn = "testing",
            allowedTools = listOf(
                "Read", "Edit", "Write", "SearchFiles",
                ClusterToolIds.RUN_LOCAL_GATE, ClusterToolIds.SUBMIT_ARTIFACT,
                ClusterToolIds.SUBMIT_EVIDENCE,
            ),
            deniedPathGlobs = SOURCE_PATHS,
            acceptance = listOf("新测试先红后绿", "门禁通过"),
            preferredProfileKind = ClusterProfileKind.CLOUD_CHEAP,
            maxConcurrency = 2,
        ),
        AgentCard(
            roleId = REVERSE_ENGINEER,
            name = "逆向专家",
            nameEn = "Reverse engineer",
            duties = "so / 协议分析；禁联网外发",
            dutiesEn = "Analyzes native binaries and protocols; no network egress",
            policyId = ClusterPolicyIds.SCOUT_READONLY,
            defaultTickerVerb = "分析",
            defaultTickerVerbEn = "analyzing",
            allowedTools = listOf(
                "Read", "SearchFiles",
                ClusterToolIds.ACQUIRE_TMUX_SESSION, ClusterToolIds.PUBLISH_FACT,
            ),
            deniedPathGlobs = listOf("src", "app"),
            acceptance = listOf("分析结论附复现步骤"),
            preferredProfileKind = ClusterProfileKind.ONDEVICE_7B,
            maxConcurrency = 1,
        ),
        AgentCard(
            roleId = TERMINAL_ENGINEER,
            name = "终端工程师",
            nameEn = "Terminal engineer",
            duties = "PRoot / tmux / apt / PTY；禁无确认提权",
            dutiesEn = "PRoot, tmux, apt and PTY; no privilege escalation without confirmation",
            policyId = ClusterPolicyIds.WORKER_TERMINAL,
            defaultTickerVerb = "执行",
            defaultTickerVerbEn = "running",
            allowedTools = listOf(
                "ShellExecute",
                ClusterToolIds.ACQUIRE_TMUX_SESSION, ClusterToolIds.ACQUIRE_PTY,
                ClusterToolIds.RELEASE_WORKSPACE, ClusterToolIds.PUBLISH_FACT,
            ),
            deniedPathGlobs = emptyList(),
            acceptance = listOf("命令输出留痕"),
            preferredProfileKind = ClusterProfileKind.ONDEVICE_SMALL,
            maxConcurrency = 2,
        ),
        AgentCard(
            roleId = BROWSER_ENGINEER,
            name = "浏览器工程师",
            nameEn = "Browser engineer",
            duties = "浏览器工具经 ClusterBrowserLease；禁执行任意 JS 外发数据",
            dutiesEn = "Drives browser tools through ClusterBrowserLease; no arbitrary JS data egress",
            policyId = ClusterPolicyIds.WORKER_BROWSER,
            defaultTickerVerb = "浏览",
            defaultTickerVerbEn = "browsing",
            allowedTools = listOf(
                "BrowserNavigate", "BrowserSnapshot", "BrowserClick", "BrowserExtractContent",
                ClusterToolIds.BROWSER_LEASE, ClusterToolIds.PUBLISH_FACT,
            ),
            deniedPathGlobs = emptyList(),
            acceptance = listOf("页面状态留痕"),
            preferredProfileKind = ClusterProfileKind.CLOUD_CHEAP,
            maxConcurrency = 2,
        ),
        AgentCard(
            roleId = SECURITY_AUDITOR,
            name = "安全审计",
            nameEn = "Security auditor",
            duties = "注入检测、权限与密钥审计；风险 BLOCKED 只读",
            dutiesEn = "Injection, permission and secret audits; read-only at BLOCKED risk level",
            policyId = ClusterPolicyIds.REVIEWER_SECURITY,
            defaultTickerVerb = "审计",
            defaultTickerVerbEn = "auditing",
            allowedTools = listOf(
                "Read", "SearchFiles",
                ClusterToolIds.QUERY_AUDIT, ClusterToolIds.QUARANTINE, ClusterToolIds.PUBLISH_FACT,
            ),
            deniedPathGlobs = listOf("src", "app"),
            acceptance = listOf("发现项附位置与证据"),
            preferredProfileKind = ClusterProfileKind.CLOUD_STRONG,
            maxConcurrency = 1,
        ),
        AgentCard(
            roleId = PERFORMANCE_ANALYST,
            name = "性能分析师",
            nameEn = "Performance analyst",
            duties = "基准与降档建议；禁改阈值需确认",
            dutiesEn = "Benchmarks and throttling advice; threshold edits need confirmation",
            policyId = ClusterPolicyIds.REVIEWER_PERF,
            defaultTickerVerb = "分析",
            defaultTickerVerbEn = "analyzing",
            allowedTools = listOf(
                ClusterToolIds.GET_CAPACITY, ClusterToolIds.GET_COST,
                ClusterToolIds.EXPORT_TRACE, ClusterToolIds.PUBLISH_FACT,
            ),
            deniedPathGlobs = listOf("src", "app"),
            acceptance = listOf("建议附基准数据"),
            preferredProfileKind = ClusterProfileKind.CLOUD_CHEAP,
            maxConcurrency = 1,
        ),
    )

    private val byId: Map<String, AgentCard> = ALL.associateBy { it.roleId }

    fun find(roleId: String): AgentCard? = byId[roleId]

    fun roleName(roleId: String, english: Boolean = false): String =
        byId[roleId]?.localizedName(english) ?: roleId
}
