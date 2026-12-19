package com.arox.agent.phone

import com.arox.agent.core.tools.builtin.phone.PhoneAppRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PhoneAppRuleStore] 持久化往返（存储为内存桩——生产经 Context 构造的
 * SharedPreferences 路径与之共用同一套编解码）。
 */
class PhoneAppRuleStoreTest {

    private class MemStore(initial: String? = null) : PhoneAppRuleStore.Store {
        var saved: String? = initial
        override fun load(): String? = saved
        override fun save(value: String) { saved = value }
    }

    @Test
    fun `rules load from storage and defaults to normal for unknown packages`() {
        val store = PhoneAppRuleStore(MemStore("com.example.chat=BLOCK"))
        assertEquals(mapOf("com.example.chat" to PhoneAppRule.BLOCK), store.rules.value)
        assertEquals(PhoneAppRule.BLOCK, store.ruleOf("com.example.chat"))
        assertEquals("没有条目 = 照常", PhoneAppRule.NORMAL, store.ruleOf("com.example.notes"))
    }

    @Test
    fun `set and remove round-trip through storage and survive a reload`() {
        val mem = MemStore()
        val store = PhoneAppRuleStore(mem)
        assertTrue(store.rules.value.isEmpty())

        store.set("com.example.chat", PhoneAppRule.CONFIRM_EACH)
        store.set(" com.tencent.mm ", PhoneAppRule.BLOCK)
        assertEquals("com.example.chat=CONFIRM_EACH\ncom.tencent.mm=BLOCK", mem.saved)

        // 新进程：从同一份存储重建，规则原样回来
        val reloaded = PhoneAppRuleStore(mem)
        assertEquals(
            mapOf("com.example.chat" to PhoneAppRule.CONFIRM_EACH, "com.tencent.mm" to PhoneAppRule.BLOCK),
            reloaded.rules.value
        )

        // 删除 / 设回照常：条目消失（照常是默认态，不落盘）
        store.remove("com.example.chat")
        store.set("com.tencent.mm", PhoneAppRule.NORMAL)
        assertEquals("", mem.saved)
        assertTrue(PhoneAppRuleStore(mem).rules.value.isEmpty())
    }

    @Test
    fun `corrupted storage never throws and yields no rules`() {
        val store = PhoneAppRuleStore(MemStore("garbage\n=BAD\ncom.x=NOPE"))
        assertTrue(store.rules.value.isEmpty())
        // 删除一个不存在的条目：无操作，不写盘
        val mem = MemStore("")
        val empty = PhoneAppRuleStore(mem)
        empty.remove("com.example.none")
        assertEquals("", mem.saved)
        // 空包名：忽略
        empty.set("   ", PhoneAppRule.BLOCK)
        assertEquals("", mem.saved)
    }

    @Test
    fun `a failed save keeps the in-memory rules unchanged`() {
        val failing = object : PhoneAppRuleStore.Store {
            override fun load(): String? = null
            override fun save(value: String) { throw IllegalStateException("disk full") }
        }
        val store = PhoneAppRuleStore(failing)
        store.set("com.example.chat", PhoneAppRule.BLOCK)
        // 没落盘的规则不发布：设置页不会显示一条并未保存的规则
        assertTrue(store.rules.value.isEmpty())
        assertEquals(PhoneAppRule.NORMAL, store.ruleOf("com.example.chat"))
    }
}
