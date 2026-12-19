package com.arox.agent.core.code

/**
 * # PromptMarkerSections —— 系统上下文里「外部所有者」的标记段
 *
 * `additionalSystemContext` 是一块共享地：Coding 层每次发送前整段重写它，而
 * 应用层其它模块（如 Fusion 目录 `<!-- FUSION_CATALOG -->`）也把带标记的段落
 * 写在同一处。整段重写等于每次发送都把别人的段落抹掉 —— Fusion 目录（提示
 * 模型「任务匹配某个包时调用 FusionActivate」）在 Coding 模式下只活一轮。
 *
 * 约定：任何模块要往 `additionalSystemContext` 里放需要跨轮存活的内容，必须用
 * 成对标记包起来：`<!-- NAME -->…<!-- /NAME -->`。[extract] 把这些段原样取回，
 * Coding 层重写时把它们追加在末尾。
 */
internal object PromptMarkerSections {

    /** 成对标记段：`<!-- NAME -->` 到同名的 `<!-- /NAME -->`（大小写敏感的名称）。 */
    private val RX_SECTION = Regex("""<!-- ([A-Z][A-Z0-9_]*) -->[\s\S]*?<!-- /\1 -->\n?""")

    /** 取出文本里全部成对标记段（去掉尾部换行，其余保持原文）；无标记段返回空表。 */
    fun extract(text: String): List<String> =
        RX_SECTION.findAll(text).map { it.value.trimEnd('\n', '\r') }.toList()
}
