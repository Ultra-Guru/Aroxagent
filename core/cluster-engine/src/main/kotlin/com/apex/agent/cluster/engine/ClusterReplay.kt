package com.apex.agent.cluster.engine

import com.apex.agent.cluster.stream.ClusterStreamEvent
import com.apex.agent.cluster.model.StreamVisibility
import com.apex.agent.cluster.stream.ClusterStreamRouter
import com.apex.agent.cluster.stream.StreamRouting
import kotlinx.serialization.encodeToString

/** 回放级别：STRUCTURE（默认）/ PARAMETERS / CONTENT。CONTENT 只在本地调试构建查看，永不导出 */
enum class ClusterReplayLevel { STRUCTURE, PARAMETERS, CONTENT }

/**
 * 事件回放投影：脱敏只替换字符串叶子（text / meta 的值），不改事件形状。
 * - STRUCTURE：只留结构（seq / kind / slot / toolId / phase），文本与 meta 值全部清空；
 * - PARAMETERS：保留 meta 与参数摘要，文本清空；
 * - CONTENT：原样（只供本地调试查看，不在导出路径上出现）。
 */
object ClusterReplay {

    fun project(event: ClusterStreamEvent, level: ClusterReplayLevel): ClusterStreamEvent = when (level) {
        ClusterReplayLevel.CONTENT -> event
        ClusterReplayLevel.PARAMETERS -> event.copy(text = "")
        ClusterReplayLevel.STRUCTURE -> event.copy(
            text = "",
            meta = event.meta.mapValues { "" },
            usage = null,
        )
    }

    /** 导出前校验：CONTENT 级别永不导出，返回 false 让调用方拒导出而不是悄悄降级 */
    fun exportable(level: ClusterReplayLevel): Boolean = level == ClusterReplayLevel.STRUCTURE || level == ClusterReplayLevel.PARAMETERS

    /** 路由：事件到四条流的去向（MainStreamRejectsDelta 契约的同一真源） */
    fun routing(event: ClusterStreamEvent): StreamRouting =
        ClusterStreamRouter.route(event.kind, event.phase)

    fun visibilityOf(event: ClusterStreamEvent): StreamVisibility = routing(event).visibility

    /** 单行 JSON（JSONL 的一行） */
    fun line(event: ClusterStreamEvent): String =
        ClusterJson.json.encodeToString(ClusterStreamEvent.serializer(), event)
}
