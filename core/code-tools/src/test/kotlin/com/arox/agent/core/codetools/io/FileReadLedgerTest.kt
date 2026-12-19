package com.arox.agent.core.codetools.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [FileReadLedger] 的新鲜度口径：登记只在文件未被改动时保持新鲜；
 * 外部改动（内容 / 长度 / 修改时间）让登记失效；容量上限淘汰最久未触碰的条目。
 *
 * 不读墙钟：修改时间由测试显式前移（[File.setLastModified]）。
 */
class FileReadLedgerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `untracked file is not fresh`() {
        FileReadLedger.clear()
        val file = tmp.newFile("a.txt")

        assertFalse(FileReadLedger.isFresh(file))
        assertEquals(0, FileReadLedger.size())
    }

    @Test
    fun `mark keeps the file fresh until its content changes`() {
        FileReadLedger.clear()
        val file = tmp.newFile("b.txt")
        file.writeText("v1")

        FileReadLedger.mark(file)
        assertTrue(FileReadLedger.isFresh(file))
        assertTrue(FileReadLedger.isFresh(file))

        file.writeText("v2 with a different length")
        file.setLastModified(file.lastModified() + 60_000L)

        assertFalse(FileReadLedger.isFresh(file))
        // 过期条目顺手清除
        assertEquals(0, FileReadLedger.size())
    }

    @Test
    fun `length change is detected even when the timestamp is unchanged`() {
        FileReadLedger.clear()
        val file = tmp.newFile("c.txt")
        file.writeText("aaaa")
        val stamp = file.lastModified()
        FileReadLedger.mark(file)

        file.writeText("a")
        file.setLastModified(stamp)

        assertFalse(FileReadLedger.isFresh(file))
    }

    @Test
    fun `timestamp change alone is detected`() {
        FileReadLedger.clear()
        val file = tmp.newFile("d.txt")
        file.writeText("same")
        FileReadLedger.mark(file)

        file.setLastModified(file.lastModified() + 120_000L)

        assertFalse(FileReadLedger.isFresh(file))
    }

    @Test
    fun `capacity evicts the least recently touched entry first`() {
        FileReadLedger.clear()
        val dir = tmp.newFolder("many")
        val files = (0 until FileReadLedger.MAX_ENTRIES + 3).map { i ->
            File(dir, i.toString().padStart(3, '0') + ".txt").also { it.writeText("x") }
        }
        val first = files[0]
        // 先记满其余条目，最后重新触碰最早的文件：它应当活过随后的淘汰
        files.drop(1).forEach { FileReadLedger.mark(it) }
        FileReadLedger.mark(first)

        assertEquals(FileReadLedger.MAX_ENTRIES, FileReadLedger.size())
        assertTrue(first.exists() && FileReadLedger.isFresh(first))
        // 最早被淘汰的是 001（比 000 更久未被触碰）
        assertFalse(FileReadLedger.isFresh(files[1]))
        assertTrue(FileReadLedger.isFresh(files.last()))
    }

    @Test
    fun `re-mark after an external change restores freshness`() {
        FileReadLedger.clear()
        val file = tmp.newFile("e.txt")
        file.writeText("v1")
        FileReadLedger.mark(file)
        file.writeText("v2!")
        file.setLastModified(file.lastModified() + 60_000L)
        assertFalse(FileReadLedger.isFresh(file))

        FileReadLedger.mark(file)

        assertTrue(FileReadLedger.isFresh(file))
    }
}
