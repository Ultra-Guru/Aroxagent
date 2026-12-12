package com.apex.agent.cluster.engine

import com.apex.agent.cluster.model.ClusterCheckpoint
import com.apex.agent.cluster.model.CognitionPhase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** 检查点存储：原子写（tmp + renameTo）、损坏即跳过、任务间不串、文件名防路径穿越。 */
class ClusterCheckpointStoreTest {

    private lateinit var dir: File
    private lateinit var store: ClusterCheckpointStore

    @Before
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "cluster-cp-${System.nanoTime()}")
        store = ClusterCheckpointStore(dir)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun checkpoint(id: String, taskId: String = "task-1", createdAt: Long): ClusterCheckpoint =
        ClusterCheckpoint(
            id = id,
            taskId = taskId,
            phase = CognitionPhase.EXECUTE,
            graphSnapshot = """{"subTasks":["s1","s2"]}""",
            blackboardVersion = 7L,
            artifactRefs = listOf("art-1"),
            runtimeHandles = mapOf("slot-a" to "engine-handle"),
            createdAt = createdAt,
        )

    @Test
    fun `保存后可读回且不留临时文件`() = runTest {
        val saved = store.save(checkpoint("cp-1", createdAt = 10L))
        assertTrue(saved)
        assertTrue(dir.isDirectory)
        assertEquals(listOf("task-1-cp-1.json"), dir.listFiles()!!.map { it.name })
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(ClusterAtomicFile.TMP_SUFFIX) })
        val restored = store.latest("task-1")
        assertEquals(checkpoint("cp-1", createdAt = 10L), restored)
    }

    @Test
    fun `latest 取 createdAt 最大的检查点`() = runTest {
        store.save(checkpoint("cp-a", createdAt = 10L))
        store.save(checkpoint("cp-c", createdAt = 30L))
        store.save(checkpoint("cp-b", createdAt = 20L))
        assertEquals("cp-c", store.latest("task-1")?.id)
        assertEquals(listOf("cp-a", "cp-b", "cp-c"), store.list("task-1").map { it.id })
        assertEquals(3, store.list("task-1").size)
    }

    @Test
    fun `反向：没有可读检查点时 latest 为 null`() = runTest {
        assertNull(store.latest("task-1"))
        assertTrue(store.list("task-1").isEmpty())
        store.save(checkpoint("cp-1", taskId = "task-2", createdAt = 10L))
        assertNull("别的任务的检查点不混入", store.latest("task-1"))
        assertEquals("cp-1", store.latest("task-2")?.id)
    }

    @Test
    fun `反向：损坏的检查点被跳过，不半解析`() = runTest {
        store.save(checkpoint("cp-1", createdAt = 10L))
        val broken = store.file("task-1", "cp-broken")
        broken.writeText("""{"id":"cp-broken","taskId":"task-1","phase":"EXECUTE"""")
        assertEquals(listOf("cp-1"), store.list("task-1").map { it.id })
        assertEquals("cp-1", store.latest("task-1")?.id)
        store.file("task-1", "cp-1").writeText("not json at all")
        assertTrue(store.list("task-1").isEmpty())
        assertNull(store.latest("task-1"))
    }

    @Test
    fun `覆盖写保持完整性：同名检查点只留最新一份`() = runTest {
        store.save(checkpoint("cp-1", createdAt = 10L))
        val newer = checkpoint("cp-1", createdAt = 20L).copy(blackboardVersion = 9L)
        assertTrue(store.save(newer))
        assertEquals(1, dir.listFiles()!!.size)
        assertEquals(newer, store.latest("task-1"))
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(ClusterAtomicFile.TMP_SUFFIX) })
    }

    @Test
    fun `反向：原子写失败返回 false 且不留半截目标文件`() {
        val blocker = File(dir, "blocker")
        blocker.writeText("not a directory")
        val target = File(blocker, "nested/cp.json")
        assertFalse(ClusterAtomicFile.write(target, "{}"))
        assertFalse(File(blocker, "nested/cp.json").exists())
        assertNull(ClusterAtomicFile.read(target))
        assertEquals("not a directory", ClusterAtomicFile.read(blocker))
    }

    @Test
    fun `safe 阻止路径穿越：文件名不出目录`() = runTest {
        assertEquals(".._etc_passwd", ClusterAtomicFile.safe("../etc/passwd"))
        assertEquals("_", ClusterAtomicFile.safe(""))
        assertEquals("a_b__c", ClusterAtomicFile.safe("a/b\\\\c"))
        val nested = store.file("../etc", "../../x")
        assertEquals(dir.canonicalFile, nested.parentFile?.canonicalFile)
        assertEquals(dir.canonicalFile, nested.canonicalFile.parentFile)
        store.save(checkpoint("cp-1", taskId = "../../evil", createdAt = 10L))
        val names = dir.listFiles()!!.map { it.name }
        assertEquals(listOf(".._.._evil-cp-1.json"), names)
        assertTrue(names.none { it.contains('/') })
        assertEquals(1, store.list("../../evil").size)
    }
}
