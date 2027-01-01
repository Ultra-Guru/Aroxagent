package com.arox.agent.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import java.io.File
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * GithubCredentialIssuer 契约测试（Git 审计 P0-1）：
 * askpass 脚本内容安全（token 嵌入、github.com 提示校验）、dispose 即删、
 * 非常规 token fail-closed、超龄脚本清扫。
 */
class GithubCredentialIssuerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 在真实 POSIX sh 里执行签发出的脚本（CI runner 是 ubuntu；无 sh 的机器跳过）。 */
    private fun runAskPass(rootfs: File, prompt: String): Pair<String, Int> {
        assumeTrue("需要 POSIX sh 执行 askpass 脚本", File("/bin/sh").exists())
        GithubCredentialIssuer.issue(rootfs, "ghp_abc123") ?: error("应签发成功")
        val script = rootfs.resolve("tmp").listFiles()!!.maxByOrNull { it.lastModified() }!!
        val proc = ProcessBuilder("sh", script.absolutePath, prompt).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText().trim()
        return out to proc.waitFor()
    }

    @Test
    fun `脚本只应答 host 精确为 githubcom 的提示`() {
        val rootfs = tmp.newFolder("rootfs")
        assertEquals("guru" to 0, runAskPass(rootfs, "Username for 'https://github.com/org/repo': "))
        assertEquals("ghp_abc123" to 0, runAskPass(rootfs, "Password for 'https://guru@github.com/org/repo': "))
        assertEquals("guru" to 0, runAskPass(rootfs, "Username for 'https://github.com:443/org/repo': "))
        assertEquals("ghp_abc123" to 0, runAskPass(rootfs, "Password for 'https://github.com:443/org/repo': "))
        assertEquals("guru" to 0, runAskPass(rootfs, "Username for 'https://GITHUB.COM/org/repo': "))
    }

    @Test
    fun `提示串只是包含 githubcom 的恶意 URL 拿不到凭据`() {
        // 旧实现是子串通配 `Password*github.com*`：路径或 userinfo 里带
        // github.com 的 URL 同样命中，PAT 被交给另一台主机。
        val rootfs = tmp.newFolder("rootfs")
        listOf(
            "Password for 'https://evil.example/github.com/x': ",
            "Password for 'https://evil.example/?next=github.com': ",
            "Password for 'https://github.com.evil.example/x': ",
            "Password for 'https://github.com@evil.example/x': ",
            "Username for 'https://github.com@evil.example/x': ",
            "Password for 'git@github.com:org/repo': ",
            "Password: ",
            "Enter passphrase for key '/root/.ssh/id_rsa': "
        ).forEach { prompt ->
            val (out, code) = runAskPass(rootfs, prompt)
            assertTrue("提示「$prompt」不应得到凭据（输出=$out）", out.isEmpty())
            assertTrue("提示「$prompt」必须退出非零", code != 0)
        }
    }

    @Test
    fun `脚本内容安全`() {
        val rootfs = tmp.newFolder("rootfs")
        GithubCredentialIssuer.issue(rootfs, "ghp_abc123") ?: error("应签发成功")
        val content = tmp.root.resolve("rootfs/tmp").listFiles()!!.single().readText()
        assertTrue(content.contains("'ghp_abc123'"))
        assertTrue("host 必须精确比对", content.contains("= \"github.com\" ] || exit 1"))
        assertFalse("旧的子串通配必须消失", content.contains("Username*github.com*"))
        assertFalse(content.contains("Password*github.com*"))
    }

    @Test
    fun `guest 路径指向 tmp 脚本`() {
        val rootfs = tmp.newFolder("rootfs")
        val issued = GithubCredentialIssuer.issue(rootfs, "ghp_abc123") ?: error("应签发成功")
        assertTrue(issued.guestAskPassPath.startsWith("/tmp/guru-askpass-"))
        assertTrue(issued.guestAskPassPath.endsWith(".sh"))
    }

    @Test
    fun `dispose 删除脚本`() {
        val rootfs = tmp.newFolder("rootfs")
        val issued = GithubCredentialIssuer.issue(rootfs, "ghp_abc123")!!
        val hostFile = tmp.root.resolve("rootfs/tmp").listFiles()!!.single()
        assertTrue(hostFile.exists())
        issued.dispose()
        assertFalse(hostFile.exists())
    }

    @Test
    fun `非常规 token fail-closed`() {
        val rootfs = tmp.newFolder("rootfs")
        // 单引号 / 换行 / $ 都无法安全嵌入脚本字面量——拒绝签发而非降级
        assertNull(GithubCredentialIssuer.issue(rootfs, "to'ken"))
        assertNull(GithubCredentialIssuer.issue(rootfs, "to\nken"))
        assertNull(GithubCredentialIssuer.issue(rootfs, "to\$ken"))
        assertNull(GithubCredentialIssuer.issue(rootfs, ""))
        assertNull(GithubCredentialIssuer.issue(rootfs, null))
        assertEquals(0, tmp.root.resolve("rootfs/tmp").listFiles()?.size ?: 0)
    }

    @Test
    fun `未连接返回 null`() {
        assertNull(GithubCredentialIssuer.issue(tmp.newFolder("rootfs2"), null))
    }

    @Test
    fun `超龄残留脚本被清扫`() {
        val rootfs = tmp.newFolder("rootfs")
        val tmpDir = rootfs.resolve("tmp").apply { mkdirs() }
        // 伪造一个 31 分钟前的残留脚本
        val stale = tmpDir.resolve("guru-askpass-${System.currentTimeMillis() - 31 * 60 * 1000}-old.sh")
        stale.writeText("#!/bin/sh\n")
        GithubCredentialIssuer.issue(rootfs, "ghp_abc123") ?: error("应签发成功")
        assertFalse("超龄脚本应被清扫", stale.exists())
    }

    @Test
    fun `新鲜脚本不被清扫误删`() {
        val rootfs = tmp.newFolder("rootfs")
        val tmpDir = rootfs.resolve("tmp").apply { mkdirs() }
        // 1 分钟前的脚本(可能仍在执行中——不删)
        val fresh = tmpDir.resolve("guru-askpass-${System.currentTimeMillis() - 60_000}-live.sh")
        fresh.writeText("#!/bin/sh\n")
        assertNotNull(GithubCredentialIssuer.issue(rootfs, "ghp_abc123"))
        assertTrue(fresh.exists())
    }
}
