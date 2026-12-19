package com.arox.agent.platform.terminal.tools.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * E6（代码强制）回归锁 —— 一次性执行里交互式程序的判定（纯函数，无运行时依赖）。
 *
 * 此前「Interactive programs REQUIRE a session」只是提示词：裸 REPL / 全屏 TUI /
 * 跟随输出照样启动，空等到 timeout_ms 才被杀。这里锁两件事：
 * 1. 必然空等的形态一律拒绝，文案带改法（带脚本 / 换会话）；
 * 2. 正常命令零误伤 —— 带脚本或代码实参的解释器、`tail -n`、带远程命令的 ssh、
 *    引号内的分隔符、环境赋值 / sudo / 控制流关键字之后的程序名。
 */
// ═════════════════════════ interactiveLaunchRejection（E6）═════════════════════════

class AgentGuidanceInteractiveTest {

    private fun rejects(command: String): String {
        val reason = AgentGuidance.interactiveLaunchRejection(command)
        assertNotNull("应拒绝：$command", reason)
        return reason!!
    }

    private fun allows(command: String) {
        assertNull("不应拦截正常命令：$command", AgentGuidance.interactiveLaunchRejection(command))
    }

    // ─────────── 拒绝：一次性执行里必然空等的形态 ───────────

    @Test
    fun `bare interpreters are rejected with an actionable fix`() {
        for (cmd in listOf("python3", "python", "python3.12", "node", "ruby", "psql", "sqlite3",
                "redis-cli", "lua", "deno", "/usr/bin/python3")) {
            val reason = rejects(cmd)
            assertTrue("$cmd → $reason", reason.startsWith(AgentGuidance.INTERACTIVE_REJECTED_PREFIX))
            assertTrue("必须说明是解释器在等键盘：$reason", reason.contains("interactive interpreter"))
            assertTrue("必须给出带脚本的改法：$reason", reason.contains("script.py"))
            assertTrue("必须给出会话路径：$reason", reason.contains("TerminalCreate"))
        }
    }

    @Test
    fun `flag-only interpreter calls are repl but information flags are not`() {
        rejects("python3 -i")
        rejects("node --interactive")
        rejects("psql --quiet")
        allows("python3 --version")
        allows("node -v")
        allows("python3 -V")
        allows("php -h")
    }

    @Test
    fun `interpreter with script or code argument is a normal command`() {
        allows("""python3 script.py""")
        allows("""python3 -c 'print(1)'""")
        allows("""python3 -c "import sys; print(sys.version)"""")
        allows("""node -e "console.log(1)"""")
        allows("""php -r ''""")
        allows("""python3 -m venv .venv""")
        allows("python3 - <<'PYEOF'\nprint(1)\nPYEOF")
        allows("python3 -m http.server 8000 &")
        allows("Rscript plot.R")
        allows("npm install")
        allows("git log --oneline")
        allows("echo hello && python3 tools/report.py --json")
    }

    @Test
    fun `bare shells are rejected but bash with script or -c is not`() {
        val sh = rejects("sh")
        assertTrue(sh, sh.contains("interactive shell"))
        rejects("bash")
        rejects("zsh -l")
        allows("bash script.sh")
        allows("""bash -c 'echo hi'""")
        allows("sh -c 'echo hi' && ls")
    }

    @Test
    fun `full-screen terminal programs are rejected`() {
        for (cmd in listOf("vim notes.txt", "nano file", "less /etc/hosts", "man ls", "htop",
                "watch -n 1 df", "top")) {
            val reason = rejects(cmd)
            assertTrue("$cmd → $reason", reason.contains("full-screen terminal program"))
        }
        allows("top -b -n 1")
        allows("top -bn1")
        allows("head -n 50 file")
        allows("grep -n foo bar")
    }

    @Test
    fun `tail follow never exits`() {
        val reason = rejects("tail -f /var/log/app.log")
        assertTrue(reason, reason.contains("never exits"))
        assertTrue(reason, reason.contains("tail -n N FILE"))
        allows("tail -n 20 app.log")
        allows("tail -c 200 app.log")
        allows("tail --bytes=100 app.log")
    }

    @Test
    fun `terminal logins and interactive shells are refused`() {
        rejects("gh auth login")
        rejects("gh auth refresh")
        rejects("npm login")
        rejects("docker login")
        rejects("aws configure")
        rejects("az login")
        rejects("gcloud auth login")
        rejects("ssh build.example.com")
        rejects("su -")
        allows("""ssh build.example.com 'ls -la'""")
        allows("ssh -p 2222 -i key.pem host 'uptime'")
        allows("gh auth status")
        allows("gh auth login --with-token < token.txt")
        allows("""su -c 'ls /data'""")
        allows("docker login --password-stdin")
        allows("docker ps")
        allows("aws configure list")
    }

    // ─────────── 解析纪律：只看真正的程序名，不误伤正常命令 ───────────

    @Test
    fun `env assignments sudo and control-flow keywords are skipped`() {
        rejects("FOO=1 python3")
        rejects("sudo -E python3")
        rejects("export A=1; node")
        rejects("cd /tmp && vim x.txt")
        rejects("for f in *.txt; do less \"\$f\"; done")
        rejects("echo start\ntail -f log\n")
        allows("FOO=1 python3 app.py")
        allows("sudo apt-get install -y ripgrep")
        allows("export A=1; python3 app.py")
        allows("time python3 bench.py")
        allows("nohup python3 server.py")
        allows("exec python3 start.py")
    }

    @Test
    fun `separators inside quotes are not split and quoted words are not programs`() {
        allows("""echo "use: man ls; vim a.txt"""")
        allows("""echo 'run python3 && node' | tee note.txt""")
        allows("""python3 -c "import os; print(os.getcwd())"""")
        allows("""git commit -m "docs; less is more" """)
        allows("""echo "(man) top" """)
        allows("echo \$(which python3)")
        allows("echo `date`")
    }

    @Test
    fun `each interactive segment is reported in order`() {
        val hits = AgentGuidance.interactiveHits("python3 && tail -f log; node")
        assertEquals(3, hits.size)
        assertTrue(hits[0], hits[0].startsWith("'python3' starts"))
        assertTrue(hits[1], hits[1].startsWith("'tail -f log'"))
        assertTrue(hits[2], hits[2].startsWith("'node'"))
    }

    @Test
    fun `rejection states that nothing ran and points at sessions`() {
        val reason = rejects("vim /etc/hosts")
        assertTrue(reason.startsWith(AgentGuidance.INTERACTIVE_REJECTED_PREFIX))
        assertTrue(reason, reason.contains("'/etc/hosts'") || reason.contains("vim /etc/hosts"))
        assertTrue(reason, reason.contains("TerminalCreate"))
    }
}
