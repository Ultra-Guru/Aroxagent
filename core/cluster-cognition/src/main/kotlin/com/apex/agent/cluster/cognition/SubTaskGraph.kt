package com.apex.agent.cluster.cognition

import com.apex.agent.cluster.model.ClusterSubTask

/**
 * 子任务图（DAG 分析，纯函数）：成环检测、拓扑序、就绪集、依赖密度、文件归属重叠。
 * 依赖只认已登记的子任务 ID；引用了不存在 ID 的依赖记入 missingDependencies 供 Lead 修正。
 */
class SubTaskGraph(val subTasks: List<ClusterSubTask>) {

    private val byId: Map<String, ClusterSubTask> = subTasks.associateBy { it.id }

    val ids: List<String>
        get() = subTasks.map { it.id }

    val size: Int
        get() = subTasks.size

    fun find(subTaskId: String): ClusterSubTask? = byId[subTaskId]

    /** Kahn 拓扑排序：成环时返回已能排出的前缀，长度小于子任务数即说明有环 */
    fun topoOrder(): List<String> {
        val pending = subTasks.associate { st ->
            st.id to st.dependsOn.filter { byId.containsKey(it) }.toMutableSet()
        }
        val dependents: Map<String, MutableList<String>> = subTasks.associate { st -> st.id to mutableListOf<String>() }
        for (st in subTasks) {
            for (dep in st.dependsOn) dependents[dep]?.add(st.id)
        }
        val queue = ArrayDeque(subTasks.map { it.id }.filter { pending[it]?.isEmpty() == true })
        val order = ArrayList<String>()
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            order += id
            for (child in dependents[id].orEmpty()) {
                val waiting = pending[child] ?: continue
                if (waiting.remove(id) && waiting.isEmpty()) queue.addLast(child)
            }
        }
        return order
    }

    fun hasCycle(): Boolean = topoOrder().size != subTasks.size

    fun missingDependencies(): List<Pair<String, String>> =
        subTasks.flatMap { st -> st.dependsOn.filter { !byId.containsKey(it) }.map { st.id to it } }

    /** 就绪集：未完成且全部依赖都已在 completed 里（失败的前置不会让下游就绪） */
    fun ready(completed: Set<String>): List<ClusterSubTask> =
        subTasks.filter { st -> st.id !in completed && st.dependsOn.all { it in completed } }

    /** 依赖密度 = 依赖边数 / 最大可能边数 n(n-1)/2；不足 2 个子任务时为 0 */
    val dependencyDensity: Float
        get() {
            val n = subTasks.size
            val maxEdges = n * (n - 1) / 2
            if (maxEdges == 0) return 0f
            val edges = subTasks.sumOf { st -> st.dependsOn.count { byId.containsKey(it) } }
            return edges.toFloat() / maxEdges.toFloat()
        }

    /** 文件归属重叠：归属路径条目里被多个子任务同时持有的比例 */
    fun fileOwnershipOverlap(): Float {
        val owners = subTasks.map { st -> st.id to normalizedOwnership(st) }.filter { it.second.isNotEmpty() }
        val total = owners.sumOf { it.second.size }
        if (total == 0 || owners.size < 2) return 0f
        val union = owners.flatMap { it.second }.toSet()
        return (total - union.size).toFloat() / total.toFloat()
    }

    /** 互相持有同一文件或目录前缀的子任务对（声明序） */
    fun overlappingPairs(): List<Pair<String, String>> {
        val owners = subTasks.map { st -> st.id to normalizedOwnership(st) }.filter { it.second.isNotEmpty() }
        val out = mutableListOf<Pair<String, String>>()
        for (i in owners.indices) {
            for (j in (i + 1) until owners.size) {
                if (owners[i].second.any { path -> owners[j].second.any { samePath(path, it) } }) {
                    out += owners[i].first to owners[j].first
                }
            }
        }
        return out
    }

    private fun normalizedOwnership(st: ClusterSubTask): List<String> =
        st.contract.fileOwnership.map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }.distinct()

    private fun samePath(a: String, b: String): Boolean =
        a == b || a.startsWith("$b/") || b.startsWith("$a/")
}
