package com.arox.agent.platform.terminal.tools.v2

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * ═══ 对话实录修复（agent 失败复盘 → 工具层引导）═══
 *
 * 本文件集中存放 terminal v2 工具面向 LLM 的三类宽容能力，均为纯函数
 *（无运行时依赖，可 JVM 单测）：
 *
 * 1. **参数别名宽容读取**（实录 #8）：模型把 `sessionId` 写成 `session_id`
 *    是高频命名混用。schema 校验层（ToolSchema）已对必填参数别名互认；
 *    工具层用 [longArg] / [intArg] / [stringArg] / [boolArg] 同步宽容读取，
 *    保证「校验放行 → 工具也能读到」全链路一致，首轮调用即成功。
 *
 * 2. **heredoc 风险提示**（实录 #7）：多行 heredoc 直灌 PTY 曾把会话挂死在
 *    PS2 `>` 续行符上（结束符未到达，Ctrl+C 经 TerminalSignal 无法送达
 *    前台的 shell 本体），最终只能 SIGKILL 整会话。[heredocAdvisory] 在
 *    命令文本里探测 heredoc 起始符，输出「先落文件再执行 + CTRL_C 自救」
 *    的前置警告 —— 不阻断执行（尊重模型判断），但把代价写明白。
 *
 * 3. **EVENT 模式无文本提示**（实录 #9）：TerminalObserve 的 EVENT 模式
 *    只返回事件计数（字节本体在 RingBuffer，不在事件里），模型曾拿着
 *    eventCount=92 当作“读过了”。[EVENT_MODE_HINT] 随输出附带，指明
 *    读文本要走 SCREEN / RAW。
 */
internal object AgentGuidance {

    /** EVENT 模式输出附带的读取指引（实录 #9）。 */
    const val EVENT_MODE_HINT =
        "EVENT mode returns event METADATA only (counts/cursors) — NO output text. " +
            "To read what the command printed, use mode=SCREEN (with scrollbackLines) " +
            "or mode=RAW (bytes since afterCursor)."

    /** 信号未送达时的自救指引（实录 #7：heredoc 挂死两次 Ctrl+C 无效）。 */
    const val SIGNAL_UNDELIVERED_HINT =
        "signal NOT delivered: the shell itself is in the foreground (e.g. waiting at a " +
            "heredoc PS2 '>' continuation prompt). JOB-scope signals cannot reach it by " +
            "design. To interrupt, send TerminalWrite {\"kind\":\"KEY\",\"key\":\"CTRL_C\"} " +
            "(goes through the PTY line discipline); to abort the whole session use " +
            "scope=SESSION."

    /**
     * heredoc 起始符探测：`<<` / `<<-`（排除 `<<<` here-string —— 它单行自洽
     * 不会挂）。命中时返回前置警告；无 heredoc 返回 null（零噪音）。
     */
    fun heredocAdvisory(text: String): String? {
        if (!text.contains("<<")) return null
        val hasHeredocStart = RX_HEREDOC_START.containsMatchIn(text)
        if (!hasHeredocStart) return null
        return "⚠ this input contains a heredoc start (<<). If the terminator line never " +
            "arrives, the shell will hang at the '>' (PS2) prompt and JOB-scope signals " +
            "CANNOT interrupt it. Prefer writing the script to a file first (CodeWrite / " +
            "Write), then executing the file. If the session is already hung at '>', " +
            "recover with TerminalWrite {\"kind\":\"KEY\",\"key\":\"CTRL_C\"}."
    }

    /**
     * E4（代码强制）：heredoc 起始符命中时的拒绝文案。此前只有「不阻断执行」的
     * 事后警告 —— 命令照样写进会话，挂死照样发生。现在 TerminalRun /
     * TerminalWrite 在写入任何字节之前判定并拒绝，模型照提示改走「先落文件
     * 再执行」。[heredocAdvisory] 保留作挂死后的自救提示文案。
     */
    const val HEREDOC_REJECTED: String =
        "heredoc rejected (nothing was sent to the session): feeding a heredoc (<<) into a " +
            "terminal session can leave the shell hanging at the '>' (PS2) continuation prompt, " +
            "and JOB-scope signals cannot interrupt it. Write the script to a file first " +
            "(CodeWrite / Write), then execute the file (TerminalExec, or TerminalRun for sessions)."

    /** 命令 / 写入文本含 heredoc 起始符时返回拒绝文案；否则 null。 */
    fun heredocRejection(text: String): String? =
        if (heredocAdvisory(text) == null) null else HEREDOC_REJECTED

    /** heredoc 起始符：`<<` / `<<-` 后跟词字符或引号；`<<<` 排除。 */
    private val RX_HEREDOC_START = Regex("""(?<!<)<{2}-?\s*['"]?[A-Za-z_]\w*""")

    /** E6 拒绝文案的固定前缀：先声明「什么都没执行」，再给理由与改法。 */
    const val INTERACTIVE_REJECTED_PREFIX: String =
        "interactive program rejected (nothing was executed): "

    private const val SESSION_FIX =
        "For a live prompt or terminal open a session instead: " +
            "TerminalCreate → TerminalWrite → TerminalObserve / TerminalWait."

    private const val REPL_REJECTION =
        "starts an interactive interpreter: no script or code argument was given, so it " +
            "waits for keyboard input until timeout_ms kills it. Pass the work as arguments " +
            "instead (e.g. `python3 script.py`, `python3 -c '…'`, `node -e '…'`). $SESSION_FIX"

    private const val TUI_REJECTION =
        "is a full-screen terminal program that needs a keyboard. Read files with " +
            "head / tail / grep or the CodeRead tool instead. $SESSION_FIX"

    private const val SHELL_REJECTION =
        "opens an interactive shell: no script or -c command was given. Pass the script or " +
            "the command instead (e.g. `bash script.sh`, `bash -c '…'`). $SESSION_FIX"

    private const val FOLLOW_REJECTION =
        "follows its input forever and never exits. Use `tail -n N FILE` for the end of the " +
            "file, or a session (TerminalCreate → TerminalRun) when you really need to follow it."

    private const val SSH_SHELL_REJECTION =
        "opens an interactive remote shell. Pass the remote command as arguments " +
            "(e.g. `ssh host 'ls -la'`). $SESSION_FIX"

    private const val AUTH_REJECTION =
        "prompts on the terminal (password / PIN / device code). A one-shot command cannot " +
            "answer it: ask the user to complete the login in a session " +
            "(TerminalCreate → TerminalWrite), or to supply the credential another way " +
            "(e.g. an environment variable or a token file)."

    private const val LOGIN_REJECTION =
        "is a browser / device-code login flow that needs the user at the terminal. A " +
            "one-shot command cannot complete it: ask the user to log in in a session " +
            "(TerminalCreate → TerminalWrite), or to provide a token via an environment variable."

    /** 交互式解释器：不带脚本 / 代码参数即进入 REPL。 */
    private val REPL_PROGRAMS = setOf(
        "node", "ruby", "irb", "php", "perl", "psql", "mysql", "mariadb", "sqlite3",
        "mongo", "mongosh", "redis-cli", "lua", "R", "ghci", "erl", "iex", "julia",
        "deno", "bun", "jshell"
    )

    /** `python` / `python3` / `python3.12` 一族。 */
    private val RX_PYTHON = Regex("""python[0-9.]*""")

    /** 交互式 shell：裸调用进 REPL，带脚本或 -c 则是普通命令。 */
    private val SHELL_PROGRAMS = setOf("sh", "bash", "zsh", "dash", "fish", "ash", "ksh")

    /** 全屏终端程序：一次性执行里必然空等（`top` 批模式另算，见 [classifyInteractive]）。 */
    private val TUI_PROGRAMS = setOf("vi", "vim", "nvim", "nano", "emacs", "less", "more", "man",
        "htop", "btop", "watch")

    /** 纯信息开关：带它们的调用不是 REPL（`node -v` / `python3 --version`）。 */
    private val INFORMATIONAL_FLAGS = setOf("-v", "-V", "-h", "-?", "--version", "--help", "--usage")

    private val RX_ASSIGNMENT = Regex("""[A-Za-z_][A-Za-z0-9_]*=.*""")

    /** 控制流关键字与前缀命令：跳过后才是真正的程序名。 */
    private val KEYWORD_PREFIXES = setOf(
        "do", "then", "else", "elif", "time", "exec", "command", "nohup", "!"
    )

    /**
     * E6（代码强制）：一次性执行（TerminalExec）里必然空等的命令 —— 裸 REPL / 交互式
     * shell / 全屏 TUI / 跟随输出 / 终端登录。此前仅靠提示词「Interactive programs
     * REQUIRE a session」与本工具描述里的「非交互命令」，`python3` 照样启动，空等到
     * timeout_ms 才被杀，白费一轮等待。[command] 里任一段命中即返回第一条拒绝文案
     * （含改法）；都不命中返回 null（零噪音）。
     *
     * 判定只看「程序名 + 是否带脚本 / 代码实参」这类可确定的事实，引号内的分隔符
     * 不拆段（`echo "a; man b"` 不会被误判）；`python3 -c '…'`、`tail -n 20`、
     * `ssh host 'cmd'` 都放行。宁可漏判（退回原来的超时路径）也不误拦正常命令。
     */
    fun interactiveLaunchRejection(command: String): String? =
        interactiveHits(command).firstOrNull()?.let { INTERACTIVE_REJECTED_PREFIX + it }

    /** 被判为交互式的各段（给模型看的「段 + 理由」）。 */
    internal fun interactiveHits(command: String): List<String> {
        val hits = ArrayList<String>()
        for (raw in splitTopLevel(command)) {
            val segment = raw.trim()
            if (segment.isEmpty()) continue
            val body = skipPrefixes(tokenize(segment)) ?: continue
            val reason = classifyInteractive(
                body.first().substringAfterLast('/'),
                body.drop(1)
            ) ?: continue
            hits.add("'$segment' $reason")
        }
        return hits
    }

    /**
     * 按顶层分隔符拆段（引号内不拆）：`;` `|` `&` 换行，以及子 shell / 命令替换的括号
     * 与反引号。连续分隔符产生的空段由调用方跳过。
     */
    private fun splitTopLevel(text: String): List<String> {
        val parts = ArrayList<String>()
        val current = StringBuilder()
        var quote = ' '
        for (ch in text) {
            when {
                // 引号字符保留在段里：拆段只管「引号内不拆」，剥引号是 tokenize 的事
                // （空实参 `''` 不能在这里被丢掉）
                quote != ' ' -> {
                    current.append(ch)
                    if (ch == quote) quote = ' '
                }
                ch == '\'' || ch == '"' -> {
                    quote = ch
                    current.append(ch)
                }
                ch in SEPARATORS -> {
                    parts.add(current.toString())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
        }
        parts.add(current.toString())
        return parts
    }

    /** 按空白切词（引号成对剥离；空引号算一个空实参 —— `php -r ''` 不能丢）。 */
    private fun tokenize(text: String): List<String> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        var quote = ' '
        var quoted = false
        for (ch in text) {
            when {
                quote != ' ' -> if (ch == quote) quote = ' ' else current.append(ch)
                ch == '\'' || ch == '"' -> {
                    quote = ch
                    quoted = true
                }
                ch.isWhitespace() -> {
                    if (quoted || current.isNotEmpty()) {
                        tokens.add(current.toString())
                        current.setLength(0)
                        quoted = false
                    }
                }
                else -> current.append(ch)
            }
        }
        if (quoted || current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }

    /**
     * 跳过环境赋值、控制流关键字、`sudo` / `env` 及其开关，返回「程序名 + 实参」。
     * 无可执行部分（纯赋值、只剩关键字）返回 null。
     */
    private fun skipPrefixes(tokens: List<String>): List<String>? {
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            if (RX_ASSIGNMENT.matches(t) || t in KEYWORD_PREFIXES) {
                i++
                continue
            }
            if (t == "sudo" || t == "env") {
                i++
                while (i < tokens.size && tokens[i].startsWith("-") && !RX_ASSIGNMENT.matches(tokens[i])) i++
                continue
            }
            return tokens.drop(i)
        }
        return null
    }

    /** 单段的交互式判定；正常命令返回 null。 */
    private fun classifyInteractive(program: String, args: List<String>): String? {
        // 实参 = 不以 `-` 开头的词，外加单独的 `-`（读 stdin：`python3 - <<EOF` 是合法写法）
        val positional = args.count { !it.startsWith("-") || it == "-" }
        val informational = args.any { it in INFORMATIONAL_FLAGS }
        val first = args.firstOrNull()
        val second = args.getOrNull(1)
        return when {
            (program in REPL_PROGRAMS || program in SHELL_PROGRAMS || RX_PYTHON.matches(program)) &&
                positional == 0 && !informational ->
                if (program in SHELL_PROGRAMS) SHELL_REJECTION else REPL_REJECTION

            program in TUI_PROGRAMS -> TUI_REJECTION
            // `top` 批模式（-b / -bn1）打一遍就退出，是合法的一次性用法
            program == "top" && args.none { it.startsWith("-b") } -> TUI_REJECTION
            program == "tail" &&
                args.any { it == "-f" || it == "-F" || it.startsWith("--follow") } -> FOLLOW_REJECTION
            program == "ssh" && positional == 1 -> SSH_SHELL_REJECTION
            program in setOf("su", "passwd", "adduser", "telnet") && "-c" !in args -> AUTH_REJECTION
            program == "gh" && first == "auth" && second in setOf("login", "refresh") &&
                "--with-token" !in args -> LOGIN_REJECTION
            program == "npm" && first in setOf("login", "adduser") -> LOGIN_REJECTION
            program == "docker" && first == "login" && "--password-stdin" !in args -> LOGIN_REJECTION
            program == "aws" && first == "configure" && args.size == 1 -> AUTH_REJECTION
            program == "gcloud" && first == "auth" && second == "login" -> LOGIN_REJECTION
            program in setOf("az", "firebase", "heroku") && first == "login" -> LOGIN_REJECTION
            else -> null
        }
    }

    private const val SEPARATORS = ";|&\n()`{}"
}

// ═══ 参数别名宽容读取（实录 #8）：keys 按优先级排列，首个命中者胜出 ═══
// 与 ToolSchema.validate 的别名互认规则同源：camelCase 主名在前，
// snake_case / 常见同义别名在后（如 afterCursor 的 cursor 简写）。

/** Long 参数宽容读取：如 json.longArg("sessionId", "session_id")。 */
internal fun JsonObject.longArg(vararg keys: String): Long? =
    keys.firstNotNullOfOrNull { k ->
        (this[k] as? JsonPrimitive)?.content?.toLongOrNull()
    }

/** Int 参数宽容读取。 */
internal fun JsonObject.intArg(vararg keys: String): Int? =
    keys.firstNotNullOfOrNull { k ->
        (this[k] as? JsonPrimitive)?.content?.toIntOrNull()
    }

/** String 参数宽容读取。 */
internal fun JsonObject.stringArg(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { k ->
        (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

/** Boolean 参数宽容读取（严格布尔，不做字符串猜测）。 */
internal fun JsonObject.boolArg(vararg keys: String): Boolean? =
    keys.firstNotNullOfOrNull { k ->
        (this[k] as? JsonPrimitive)?.booleanOrNull
    }
