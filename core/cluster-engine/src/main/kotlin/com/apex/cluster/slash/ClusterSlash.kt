package com.apex.cluster.slash

import com.apex.agent.cluster.model.ArbitrationRule
import com.apex.agent.cluster.model.ClusterTopology
import com.apex.agent.cluster.model.CognitionPhase

/**
 * 集群专属斜杠命令（方案 V3 §5.9 表 11）。命令表与 Coding 的 `com.apex.agent.slash`
 * 完全独立 —— 只复用「空白容忍、畸形降级 Unknown 原样转发」的解析语义，不复用命令表。
 *
 * - [Plain]：不以 `/` 开头的普通消息；
 * - [Unknown]：未登记或畸形，原样作为普通消息转发；思考档位类命令在集群作用域里
 *   一律落在这里，并带 [ClusterSlashCommand.Unknown.hint] 提示（不建任何档位状态）。
 */
sealed interface ClusterSlashCommand {
    val raw: String

    data class Plain(override val raw: String) : ClusterSlashCommand

    data class Unknown(
        override val raw: String,
        val reason: String = "unknown_command",
        val hint: String = UNKNOWN_HINT,
    ) : ClusterSlashCommand

    /** `/cluster 目标文本 --topology fanout`：创建集群任务 */
    data class Cluster(override val raw: String, val goal: String, val topology: ClusterTopology?) : ClusterSlashCommand

    /** `/team 模板 槽数`：装载角色模板或增删 slot */
    data class Team(override val raw: String, val template: String, val count: Int) : ClusterSlashCommand

    /** `/phase` 查看；`/phase verify --force` 强制推进（推进需确认，由调用方把关） */
    data class Phase(override val raw: String, val target: CognitionPhase?, val force: Boolean) : ClusterSlashCommand

    /** `/budget` 查看；`/budget 2m --slot 槽位` 调整（调高需确认，由调用方把关） */
    data class Budget(override val raw: String, val amount: Long?, val slotId: String?) : ClusterSlashCommand

    data class Pin(override val raw: String, val slotId: String) : ClusterSlashCommand

    data class Unpin(override val raw: String, val slotId: String) : ClusterSlashCommand

    /** `/verify --gate jvmTest`：手动触发验证链 */
    data class Verify(override val raw: String, val gate: String?) : ClusterSlashCommand

    data class Arbitrate(override val raw: String, val rule: ArbitrationRule) : ClusterSlashCommand

    /** `/ticker off` 关闭；`/ticker 文本` 指定模式；不带参数即切换 */
    data class Ticker(override val raw: String, val enabled: Boolean, val mode: String?) : ClusterSlashCommand

    companion object {
        const val UNKNOWN_HINT: String = "未登记的集群命令，已原样作为消息转发。集群使用 /phase 与 /budget，思考档位不适用"
    }
}

/** 解析后的参数：`--flag value` / `--flag`，以及其后的位置参数 */
private data class SlashArgs(
    val flags: Map<String, String>,
    val positional: List<String>,
    val badFlag: String?,
)

/**
 * 集群斜杠解析器（纯 JVM、零 Android 依赖）。
 * 畸形输入一律降级为 [ClusterSlashCommand.Unknown] 并保留原文，不抛异常。
 */
object ClusterSlashParser {

    val COMMANDS: List<String> = listOf("cluster", "team", "phase", "budget", "pin", "unpin", "verify", "arbitrate", "ticker")

    private val FLAG_NAME = Regex("^[A-Za-z][A-Za-z0-9-]*$")
    private val BUDGET_PATTERN = Regex("^([0-9]+)([kKmM]?)$")
    private val BOOLEAN_FLAGS = setOf("force")
    private const val TRUE_VALUE = "true"
    const val MAX_TEAM_SLOTS: Int = 16

    fun parse(raw: String): ClusterSlashCommand {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("/")) return ClusterSlashCommand.Plain(raw)
        val tokens = tokenize(trimmed)
        val head = tokens.firstOrNull()
        if (head == null || !head.startsWith("/") || head.length < 2) {
            return ClusterSlashCommand.Unknown(raw, reason = "malformed")
        }
        val args = split(tokens.drop(1))
        if (args.badFlag != null) return ClusterSlashCommand.Unknown(raw, reason = "bad_flag")
        val name = head.substring(1).lowercase()
        return when (name) {
            "cluster" -> parseCluster(raw, args)
            "team" -> parseTeam(raw, args)
            "phase" -> parsePhase(raw, args)
            "budget" -> parseBudget(raw, args)
            "pin" -> parseSlotCommand(raw, args) { slotId -> ClusterSlashCommand.Pin(raw, slotId) }
            "unpin" -> parseSlotCommand(raw, args) { slotId -> ClusterSlashCommand.Unpin(raw, slotId) }
            "verify" -> parseVerify(raw, args)
            "arbitrate" -> parseArbitrate(raw, args)
            "ticker" -> parseTicker(raw, args)
            else -> ClusterSlashCommand.Unknown(raw, reason = "unknown_command")
        }
    }

    private fun parseCluster(raw: String, args: SlashArgs): ClusterSlashCommand {
        if (hasUnknownFlag(args, setOf("topology"))) {
            return ClusterSlashCommand.Unknown(raw, reason = "unknown_flag")
        }
        val goal = args.positional.joinToString(" ").trim()
        if (goal.isEmpty()) return ClusterSlashCommand.Unknown(raw, reason = "missing_goal")
        val topology = args.flags["topology"]?.let { topologyOf(it) }
        if (args.flags.containsKey("topology") && topology == null) {
            return ClusterSlashCommand.Unknown(raw, reason = "unknown_topology")
        }
        return ClusterSlashCommand.Cluster(raw, goal, topology)
    }

    private fun parseTeam(raw: String, args: SlashArgs): ClusterSlashCommand {
        if (args.flags.isNotEmpty()) return ClusterSlashCommand.Unknown(raw, reason = "unknown_flag")
        val template = args.positional.getOrNull(0)?.trim().orEmpty()
        if (template.isEmpty()) return ClusterSlashCommand.Unknown(raw, reason = "missing_template")
        val count = args.positional.getOrNull(1)?.let { it.toIntOrNull() }
            ?: return ClusterSlashCommand.Team(raw, template, 0)
        if (count !in 1..MAX_TEAM_SLOTS) return ClusterSlashCommand.Unknown(raw, reason = "bad_count")
        return ClusterSlashCommand.Team(raw, template, count)
    }

    private fun parsePhase(raw: String, args: SlashArgs): ClusterSlashCommand {
        if (hasUnknownFlag(args, setOf("force"))) {
            return ClusterSlashCommand.Unknown(raw, reason = "unknown_flag")
        }
        val force = args.flags["force"] == TRUE_VALUE
        val target = args.positional.getOrNull(0)?.let { phaseOf(it) }
        if (args.positional.isNotEmpty() && target == null) {
            return ClusterSlashCommand.Unknown(raw, reason = "unknown_phase")
        }
        return ClusterSlashCommand.Phase(raw, target, force)
    }

    private fun parseBudget(raw: String, args: SlashArgs): ClusterSlashCommand {
        if (hasUnknownFlag(args, setOf("slot"))) {
            return ClusterSlashCommand.Unknown(raw, reason = "unknown_flag")
        }
        if (args.positional.size > 1) return ClusterSlashCommand.Unknown(raw, reason = "bad_amount")
        val amount = args.positional.getOrNull(0)?.let { budgetOf(it) }
        if (args.positional.isNotEmpty() && amount == null) {
            return ClusterSlashCommand.Unknown(raw, reason = "bad_amount")
        }
        return ClusterSlashCommand.Budget(raw, amount, args.flags["slot"])
    }

    private fun parseSlotCommand(
        raw: String,
        args: SlashArgs,
        build: (String) -> ClusterSlashCommand,
    ): ClusterSlashCommand {
        if (args.flags.isNotEmpty() || args.positional.size != 1) {
            return ClusterSlashCommand.Unknown(raw, reason = "missing_slot")
        }
        val slotId = args.positional[0].trim()
        if (slotId.isEmpty()) return ClusterSlashCommand.Unknown(raw, reason = "missing_slot")
        return build(slotId)
    }

    private fun parseVerify(raw: String, args: SlashArgs): ClusterSlashCommand {
        if (hasUnknownFlag(args, setOf("gate"))) {
            return ClusterSlashCommand.Unknown(raw, reason = "unknown_flag")
        }
        if (args.positional.isNotEmpty()) return ClusterSlashCommand.Unknown(raw, reason = "unexpected_argument")
        return ClusterSlashCommand.Verify(raw, args.flags["gate"])
    }

    private fun parseArbitrate(raw: String, args: SlashArgs): ClusterSlashCommand {
        if (args.flags.isNotEmpty() || args.positional.size != 1) {
            return ClusterSlashCommand.Unknown(raw, reason = "missing_rule")
        }
        val rule = when (args.positional[0].lowercase().replace('_', '-')) {
            "evidence-first" -> ArbitrationRule.EVIDENCE_FIRST
            "contract-first" -> ArbitrationRule.CONTRACT_FIRST
            "human" -> ArbitrationRule.HUMAN
            else -> return ClusterSlashCommand.Unknown(raw, reason = "unknown_rule")
        }
        return ClusterSlashCommand.Arbitrate(raw, rule)
    }

    private fun parseTicker(raw: String, args: SlashArgs): ClusterSlashCommand {
        if (args.flags.isNotEmpty() || args.positional.size > 1) {
            return ClusterSlashCommand.Unknown(raw, reason = "bad_mode")
        }
        val mode = args.positional.getOrNull(0)?.trim().orEmpty()
        if (mode.isEmpty()) return ClusterSlashCommand.Ticker(raw, enabled = true, mode = null)
        if (mode.equals("off", ignoreCase = true)) return ClusterSlashCommand.Ticker(raw, enabled = false, mode = null)
        return ClusterSlashCommand.Ticker(raw, enabled = true, mode = mode)
    }

    private fun hasUnknownFlag(args: SlashArgs, allowed: Set<String>): Boolean =
        args.flags.keys.any { it !in allowed }

    internal fun topologyOf(input: String): ClusterTopology? = when (input.trim().lowercase().replace('-', '_')) {
        "star" -> ClusterTopology.STAR
        "pipeline" -> ClusterTopology.PIPELINE
        "fanout", "fan_out", "parallel_fan_out" -> ClusterTopology.PARALLEL_FAN_OUT
        "debate" -> ClusterTopology.DEBATE
        "hierarchical", "hierarchy" -> ClusterTopology.HIERARCHICAL
        else -> null
    }

    internal fun phaseOf(input: String): CognitionPhase? =
        CognitionPhase.entries.firstOrNull { it.name.equals(input.trim(), ignoreCase = true) }

    /** `2m` → 2_000_000；`500k` → 500_000；纯数字原样；其余 null */
    internal fun budgetOf(input: String): Long? {
        val match = BUDGET_PATTERN.matchEntire(input.trim()) ?: return null
        // 位数封顶，杜绝乘法溢出回绕
        if (match.groupValues[1].length > 12) return null
        val base = match.groupValues[1].toLongOrNull() ?: return null
        val scaled = when (match.groupValues[2]) {
            "k", "K" -> base * 1_000L
            "m", "M" -> base * 1_000_000L
            else -> base
        }
        return if (scaled < 0L) null else scaled
    }

    private fun split(tokens: List<String>): SlashArgs {
        val flags = LinkedHashMap<String, String>()
        val positional = ArrayList<String>()
        var index = 0
        while (index < tokens.size) {
            val token = tokens[index]
            if (token.startsWith("--")) {
                val name = token.substring(2)
                if (!FLAG_NAME.matches(name)) return SlashArgs(flags, positional, token)
                val next = tokens.getOrNull(index + 1)
                if (next != null && !next.startsWith("--") && name.lowercase() !in BOOLEAN_FLAGS) {
                    flags[name.lowercase()] = next
                    index += 2
                } else {
                    flags[name.lowercase()] = TRUE_VALUE
                    index += 1
                }
            } else {
                positional += token
                index += 1
            }
        }
        return SlashArgs(flags, positional, null)
    }

    /** sh 式词法：未引用的空白处分词；单双引号内算一个 token（引号被消费）；双引号内支持反斜杠转义 */
    internal fun tokenize(text: String): List<String> {
        val tokens = ArrayList<String>()
        val builder = StringBuilder()
        var inToken = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> {
                    inToken = true
                    i += 1
                    while (i < text.length && text[i] != '"') {
                        if (text[i] == '\\' && i + 1 < text.length) {
                            builder.append(text[i + 1])
                            i += 2
                        } else {
                            builder.append(text[i])
                            i += 1
                        }
                    }
                    if (i < text.length) i += 1
                }

                c == '\'' -> {
                    inToken = true
                    i += 1
                    while (i < text.length && text[i] != '\'') {
                        builder.append(text[i])
                        i += 1
                    }
                    if (i < text.length) i += 1
                }

                c.isWhitespace() -> {
                    if (inToken) {
                        tokens += builder.toString()
                        builder.setLength(0)
                        inToken = false
                    }
                    i += 1
                }

                else -> {
                    inToken = true
                    builder.append(c)
                    i += 1
                }
            }
        }
        if (inToken) tokens += builder.toString()
        return tokens
    }
}
