package com.apex.agent.cluster.stream

import com.apex.agent.cluster.model.ClusterRoleCatalog
import com.apex.agent.cluster.model.ClusterToolIds
import com.apex.agent.cluster.model.CognitionPhase
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

/** ticker 文案语言 */
enum class TickerLocale { ZH, EN }

/** 工具动作状态 */
enum class ToolActivityStatus { RUNNING, DONE, FAILED }

/**
 * 卡片小字的输入信号（结构化，不含任何文案）。所有文案都由 [ClusterTickerTextMapper]
 * 生成，禁止模型自造状态文案，保证「干什么就是什么」。
 */
sealed interface ClusterTickerCue {
    data class Tool(
        val toolId: String,
        val args: Map<String, String> = emptyMap(),
        val status: ToolActivityStatus = ToolActivityStatus.RUNNING,
        val rawArguments: String? = null,
    ) : ClusterTickerCue

    data class Phase(val phase: CognitionPhase) : ClusterTickerCue

    data class Thinking(val usedTokens: Long, val phase: CognitionPhase) : ClusterTickerCue

    data class WaitingPeer(val roleName: String) : ClusterTickerCue

    data class WaitingUser(val question: String) : ClusterTickerCue

    data object Queued : ClusterTickerCue

    data object Draining : ClusterTickerCue

    data class BudgetWarn(val usedPercent: Int) : ClusterTickerCue

    data class ModelSwitch(val modelName: String) : ClusterTickerCue

    data class Done(val evidenceCount: Int, val tokens: Long) : ClusterTickerCue

    data class Tail(val text: String) : ClusterTickerCue
}

/** 工具参数扁平化：数组记条数（{key}.count），对象按点号展开，原始值取 content */
object TickerArgs {
    private val json = Json { ignoreUnknownKeys = true }

    fun flatten(arguments: String?): Map<String, String> {
        if (arguments.isNullOrBlank()) return emptyMap()
        return try {
            val root = json.parseToJsonElement(arguments)
            val out = LinkedHashMap<String, String>()
            if (root is JsonObject) root.forEach { (key, value) -> put(out, key, value) }
            out
        } catch (e: SerializationException) {
            emptyMap()
        } catch (e: IllegalArgumentException) {
            emptyMap()
        }
    }

    private fun put(out: MutableMap<String, String>, key: String, value: JsonElement) {
        when (value) {
            is JsonPrimitive -> out[key] = value.content
            is JsonArray -> {
                out["$key.count"] = value.size.toString()
                if (value.all { it is JsonPrimitive }) {
                    out[key] = value.joinToString(", ") { (it as JsonPrimitive).content }
                }
            }
            is JsonObject -> {
                value.forEach { (nestedKey, nested) -> put(out, "$key.$nestedKey", nested) }
                out["$key.count"] = value.size.toString()
            }
            else -> out[key] = value.toString()
        }
    }
}

/** 参数摘要：SHA-256 前 8 位（argsDigest8；密钥永不进 digest，由调用方先脱敏） */
object ArgsDigest {
    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    fun digest8(input: String): String = sha256Hex(input).take(8)
}

/** 模型输出尾句：去 Markdown、取最后一行、超长尾截加省略号（≤ 40 字） */
object TickerTail {
    private val markers = listOf("**", "__", "`", "~~", "|", "#", ">")

    fun normalize(raw: String, maxLen: Int = 40): String {
        var text = raw
        markers.forEach { text = text.replace(it, "") }
        val last = text.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: return ""
        val stripped = last.trimStart('-', '*', ' ')
        return head(stripped, maxLen)
    }

    fun head(text: String, maxLen: Int): String =
        if (text.length <= maxLen) text else text.take(maxLen) + "…"
}

/**
 * ticker 文案模板（方案附录 D 逐行枚举 32 条 + 通用兜底）。
 *
 * 模板按「 · 」与「 → 」切段：首段恒保留，后续段只有占位符全部有值才保留 ——
 * 调用期未知的量（如拆解结果条数）不编造，直接省略该段。
 */
object ClusterTickerTextMapper {
    private data class Template(val zh: String, val en: String)

    private const val FALLBACK_ZH = "调用 {tool} · {digest}"
    private const val FALLBACK_EN = "Calling {tool} · {digest}"

    private val TEMPLATES: Map<String, Template> = mapOf(
        ClusterToolIds.CREATE_TASK to Template("创建集群任务 · {goal}", "Creating cluster task · {goal}"),
        ClusterToolIds.DECOMPOSE to Template("拆解目标 → {n} 个子任务", "Decomposing goal → {n} subtasks"),
        ClusterToolIds.ASSIGN_SLOT to Template("派给 {role} · {sub}", "Assigning to {role} · {sub}"),
        ClusterToolIds.DISPATCH to Template("下发 {sub} · 已排队 {n}", "Dispatching {sub} · {n} queued"),
        ClusterToolIds.MATERIALIZE_CONTEXT to Template("物化上下文 · {tokens} token", "Materializing context · {tokens} tokens"),
        ClusterToolIds.FORK_CONTEXT to Template("从检查点 fork · 复用 KV 前缀", "Forking from checkpoint · reusing KV prefix"),
        ClusterToolIds.PUBLISH_CONTRACT to Template("发布约定块 v{ver} · {m} 条文件归属", "Publishing contract v{ver} · {m} file owners"),
        ClusterToolIds.READ_BLACKBOARD to Template("读取黑板 v{ver} · {key}", "Reading blackboard v{ver} · {key}"),
        ClusterToolIds.PUBLISH_FACT to Template("写入事实 {key} · v{ver}", "Publishing fact {key} · v{ver}"),
        ClusterToolIds.COMPARE_AND_SWAP_FACT to Template("CAS 更新 {key} · 冲突重试 {n}", "CAS update {key} · retry {n} after conflict"),
        ClusterToolIds.SUBMIT_ARTIFACT to Template("提交产物 {file} v{ver} · {sha}", "Submitting artifact {file} v{ver} · {sha}"),
        ClusterToolIds.GET_ARTIFACT to Template("取产物 {file}@{ver}", "Fetching artifact {file}@{ver}"),
        ClusterToolIds.SEND_MESSAGE to Template("发消息给 {role} · {kind}", "Messaging {role} · {kind}"),
        ClusterToolIds.ASK_PEER to Template("询问 {role} · {question}", "Asking {role} · {question}"),
        ClusterToolIds.ASK_USER to Template("等待你的输入 · {question}", "Waiting for your input · {question}"),
        ClusterToolIds.NEGOTIATE to Template("协商第 {round} 轮 · {n} 方参与", "Negotiating round {round} · {n} parties"),
        ClusterToolIds.VOTE to Template("仲裁投票 · {n} 票 · 异 profile 校验", "Arbitration vote · {n} votes · cross-profile check"),
        ClusterToolIds.ARBITRATE to Template("仲裁冲突 {id} · {rule}", "Arbitrating conflict {id} · {rule}"),
        ClusterToolIds.SET_PHASE to Template("进入相位 {phase} · 理由 {reason}", "Entering phase {phase} · reason {reason}"),
        ClusterToolIds.ESTIMATE_TOKEN_BUDGET to Template("预估拆分成本 · {estimate} token", "Estimating split cost · {estimate} tokens"),
        ClusterToolIds.SELECT_STRATEGY to Template("选择策略 {strategy} · {reason}", "Selecting strategy {strategy} · {reason}"),
        ClusterToolIds.ESCALATE to Template("升级处理 · {reason}", "Escalating · {reason}"),
        ClusterToolIds.SET_STOP_CONDITION to Template("更新停止条件 v{ver}", "Updating stop conditions v{ver}"),
        ClusterToolIds.DISJOINT_AUDIT to Template("检查文件归属冲突 · {m} 个 slot", "Auditing file ownership · {m} slots"),
        ClusterToolIds.RUN_LOCAL_GATE to Template("运行 ./gradlew jvmTest · 门禁中", "Running ./gradlew jvmTest · gate in progress"),
        ClusterToolIds.VERIFY_ARTIFACT to Template("{reviewer} 复核 {file} · 异模型", "{reviewer} verifying {file} · different model"),
        ClusterToolIds.MERGE_QUEUE to Template("串行合并 {n} 个产物 · 第 {seq} 位", "Serial merge of {n} artifacts · position {seq}"),
        ClusterToolIds.ACQUIRE_TMUX_SESSION to Template("占用终端会话 {session}", "Acquiring terminal session {session}"),
        ClusterToolIds.SYNC_REMOTE_ARTIFACT to Template("同步 {file} → {host}:{path} · {dryRun}", "Syncing {file} → {host}:{path} · {dryRun}"),
        ClusterToolIds.QUERY_AUDIT to Template("查询审计 · {corr} · {n} 条", "Querying audit · {corr} · {n} events"),
        ClusterToolIds.RECALL to Template("回忆经验 · {scope} · 命中 {n}", "Recalling experience · {scope} · {n} hits"),
        ClusterToolIds.QUARANTINE to Template("隔离 {role} · 命中注入特征", "Quarantining {role} · injection signature hit"),
    )

    private val PLACEHOLDER = Regex("""\{([a-zA-Z0-9]+)\}""")

    /** 有专属模板的工具 ID（其余走通用兜底） */
    val templatedTools: Set<String> = TEMPLATES.keys

    fun text(cue: ClusterTickerCue, locale: TickerLocale = TickerLocale.ZH): String = when (cue) {
        is ClusterTickerCue.Tool -> toolText(cue, locale)
        is ClusterTickerCue.Phase ->
            "${phaseLabel(cue.phase, locale)} · ${pick("整理上下文", "preparing context", locale)}"
        is ClusterTickerCue.Thinking ->
            "${pick("思考中", "Thinking", locale)} · ${cue.usedTokens} token"
        is ClusterTickerCue.WaitingPeer ->
            pick("等待 ${cue.roleName} 的产物", "Waiting for ${cue.roleName}'s output", locale)
        is ClusterTickerCue.WaitingUser ->
            "${pick("等待你的输入", "Waiting for your input", locale)} · ${TickerTail.head(cue.question, 10)}"
        ClusterTickerCue.Queued -> pick("容量不足 · 排队中", "At capacity · queued", locale)
        ClusterTickerCue.Draining -> pick("收尾中 · 保存检查点", "Draining · saving checkpoint", locale)
        is ClusterTickerCue.BudgetWarn -> pick("预算 ${cue.usedPercent}% · 收尾中", "Budget ${cue.usedPercent}% · wrapping up", locale)
        is ClusterTickerCue.ModelSwitch ->
            pick(
                "切换模型 → ${cue.modelName} · 等待当前回合结束",
                "Switching model → ${cue.modelName} · waiting for the current turn",
                locale,
            )
        is ClusterTickerCue.Done ->
            "${pick("已完成", "Done", locale)} · ${cue.evidenceCount} ${pick("项证据", "evidence", locale)} · ${cue.tokens} token"
        is ClusterTickerCue.Tail -> TickerTail.normalize(cue.text)
    }

    fun phaseLabel(phase: CognitionPhase, locale: TickerLocale = TickerLocale.ZH): String = when (phase) {
        CognitionPhase.INTAKE -> pick("理解目标", "Intake", locale)
        CognitionPhase.DECOMPOSE -> pick("拆解", "Decompose", locale)
        CognitionPhase.CONTRACT -> pick("约定", "Contract", locale)
        CognitionPhase.DELEGATE -> pick("派发", "Delegate", locale)
        CognitionPhase.EXECUTE -> pick("执行", "Execute", locale)
        CognitionPhase.VERIFY -> pick("验证", "Verify", locale)
        CognitionPhase.ARBITRATE -> pick("仲裁", "Arbitrate", locale)
        CognitionPhase.SYNTHESIZE -> pick("综合", "Synthesize", locale)
    }

    private fun pick(zh: String, en: String, locale: TickerLocale): String =
        if (locale == TickerLocale.EN) en else zh

    private fun toolText(cue: ClusterTickerCue.Tool, locale: TickerLocale): String {
        val template = TEMPLATES[cue.toolId]
        val values = values(cue, locale)
        val body = render(
            if (template != null) {
                if (locale == TickerLocale.EN) template.en else template.zh
            } else {
                if (locale == TickerLocale.EN) FALLBACK_EN else FALLBACK_ZH
            },
            values,
        )
        return if (cue.status == ToolActivityStatus.FAILED) {
            "${pick("未完成", "incomplete", locale)} · $body"
        } else {
            body
        }
    }

    private fun values(cue: ClusterTickerCue.Tool, locale: TickerLocale): Map<String, String> {
        val args = cue.args
        val english = locale == TickerLocale.EN

        fun a(vararg keys: String): String {
            for (key in keys) {
                val value = args[key]
                if (!value.isNullOrBlank()) return value
            }
            return ""
        }

        fun count(vararg keys: String): String {
            for (key in keys) {
                val value = args["$key.count"]
                if (!value.isNullOrBlank()) return value
            }
            return ""
        }

        fun role(raw: String): String =
            if (raw.isEmpty()) "" else ClusterRoleCatalog.roleName(raw, english)

        val roleRaw = a("role", "roleId", "toSlot", "to")
        val fileRaw = a("path", "localUri", "uri", "file", "artifactId")
        val phaseRaw = a("phase")
        return mapOf(
            "goal" to TickerTail.head(a("goal"), 12),
            "n" to count(
                "subTasks", "parties", "voters", "artifactIds", "contractBlocks",
                "slots", "candidates", "conditions",
            ).ifEmpty { a("queued", "attempt", "limit", "topK", "hits", "count", "n") },
            "role" to role(roleRaw),
            "sub" to a("subTaskId"),
            "tokens" to a("tokens"),
            "ver" to a("version", "expectedVersion").ifEmpty {
                if (cue.toolId == ClusterToolIds.GET_ARTIFACT) "latest" else ""
            },
            "m" to count("fileOwnership", "contractBlock.fileOwnership", "pathGlobs", "globs", "contractBlocks"),
            "key" to a("key"),
            "file" to fileRaw.substringAfterLast('/'),
            "sha" to a("sha256", "sha8").take(8).ifEmpty {
                cue.rawArguments?.let { ArgsDigest.digest8(it) } ?: ""
            },
            "kind" to a("kind"),
            "question" to TickerTail.head(a("question"), 10),
            "round" to a("round", "rounds"),
            "phase" to (
                CognitionPhase.entries.firstOrNull { it.name.equals(phaseRaw, ignoreCase = true) }
                    ?.let { phaseLabel(it, locale) } ?: phaseRaw
                ),
            "reason" to TickerTail.head(a("reason"), 12),
            "estimate" to a("estimateTokens", "estimate"),
            "strategy" to a("strategy"),
            "id" to a("conflictId"),
            "rule" to a("rule"),
            "reviewer" to role(a("reviewerRole", "reviewerProfile", "reviewerPolicy")),
            "seq" to a("queueSeq", "sequence"),
            "session" to a("sessionName", "session"),
            "host" to a("host", "sshProfileId"),
            "path" to a("remotePath"),
            "dryRun" to a("dryRun", "direction"),
            "corr" to TickerTail.head(a("correlationId"), 8),
            "scope" to a("scope"),
            "tool" to cue.toolId,
            "digest" to (cue.rawArguments?.let { ArgsDigest.digest8(it) } ?: ""),
        )
    }

    private fun segments(template: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val buffer = StringBuilder()
        var separator = ""
        var index = 0
        while (index < template.length) {
            when {
                template.startsWith(" · ", index) -> {
                    out += separator to buffer.toString()
                    buffer.setLength(0)
                    separator = " · "
                    index += 3
                }
                template.startsWith(" → ", index) -> {
                    out += separator to buffer.toString()
                    buffer.setLength(0)
                    separator = " → "
                    index += 3
                }
                else -> {
                    buffer.append(template[index])
                    index += 1
                }
            }
        }
        out += separator to buffer.toString()
        return out
    }

    private fun render(template: String, values: Map<String, String>): String {
        val out = StringBuilder()
        segments(template).forEachIndexed { position, (separator, segment) ->
            var missing = false
            val text = PLACEHOLDER.replace(segment) { match ->
                val value = values[match.groupValues[1]]
                if (value.isNullOrEmpty()) {
                    missing = true
                    ""
                } else {
                    value
                }
            }
            if (position == 0 || !missing) {
                out.append(separator).append(text)
            }
        }
        return out.toString().trim().trimEnd(' ', '·', '→', '给')
    }
}
