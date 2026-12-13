package com.apex.agent.cluster.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 集群运行作用域（方案 §13「worker 生命周期长于父 turn」）：slot 协程挂在这里，
 * 生命周期是「一次集群 run」而不是一次模型调用。pin 标签、切页、父 turn 结束都不取消 slot；
 * 只有用户取消集群或本作用域被销毁才取消全部 slot。
 *
 * 取消语义对齐 N-09：取消后至多再放行 [undispatchedLimit] 个原子动作
 * （由 [tryAtomicAction] 记账），其余未派发动作一律不再启动。
 */
class ClusterRunScope(
    parent: CoroutineScope,
    private val undispatchedLimit: Int = 1,
) {
    // 不用 kotlinx 内部 API CoroutineScope.job：取父 Job 只能走 coroutineContext[Job]
    private val supervisor = SupervisorJob(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + supervisor)
    private val slots = ConcurrentHashMap<String, Job>()
    private val cancelled = AtomicBoolean(false)
    private val undispatched = AtomicInteger(0)

    @Volatile
    private var cancelReason: String = ""

    val isCancelled: Boolean
        get() = cancelled.get()

    val reason: String
        get() = cancelReason

    /** 在途槽数 */
    val activeSlots: Int
        get() = slots.values.count { it.isActive }

    /** 取消后未被派发、被记账拦下的动作数 */
    val undispatchedActions: Int
        get() = undispatched.get()

    /**
     * 启动一个 slot。作用域已取消时不启动，记一笔未派发并返回 null。
     * 同一 slotId 重复启动时取消旧协程再挂新的。
     */
    fun launchSlot(slotId: String, block: suspend CoroutineScope.() -> Unit): Job? {
        if (cancelled.get()) {
            undispatched.incrementAndGet()
            return null
        }
        slots[slotId]?.cancel()
        val job = scope.launch { block() }
        slots[slotId] = job
        job.invokeOnCompletion { slots.remove(slotId, job) }
        return job
    }

    /** 未取消时恒真；取消后前 [undispatchedLimit] 次为真，之后恒假 */
    fun tryAtomicAction(): Boolean {
        if (!cancelled.get()) return true
        return undispatched.getAndIncrement() < undispatchedLimit.coerceAtLeast(0)
    }

    /** 取消整次 run：所有 slot 协程一起取消 */
    fun cancel(reason: String) {
        cancelReason = reason
        cancelled.set(true)
        supervisor.cancel(CancellationException(reason))
    }

    suspend fun joinAll() {
        slots.values.toList().joinAll()
    }

    /** 等价于取消（作用域不跨 run 复用） */
    fun close() {
        cancel("scope_closed")
    }
}
