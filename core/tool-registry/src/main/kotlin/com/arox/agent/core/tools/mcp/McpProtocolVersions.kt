package com.arox.agent.core.tools.mcp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * MCP 协议修订版 —— 全仓唯一事实源。
 *
 * MCP 客户端（[McpClient] / [McpHttpTransport]）、逆向 Host
 * （platform:mcp-host 的 McpHostServer）与全部进程内内置服务器
 * （BUILTIN 传输）都从这里取修订版，不再各自散落 `PROTOCOL_VERSION` 常量
 * —— 每台内置服务器、HTTP 传输与逆向 Host 曾各写一份 `2024-11-05`，
 * 服务器侧一律只会应答最老的握手修订版。
 *
 * ## 协商规则（规范 Lifecycle「Version Negotiation」）
 *
 * 规范原文（2025-11-25 修订版，modelcontextprotocol.io 的
 * specification/2025-11-25/basic/lifecycle）：
 * - 客户端在 initialize 请求里 MUST 发送自己支持的协议版本，SHOULD 是
 *   客户端支持的最新版本；
 * - 服务器支持被请求的版本时 MUST 原样应答，否则 MUST 应答它支持的
 *   另一个版本，SHOULD 是服务器支持的最新版本；
 * - 客户端不支持服务器应答的版本时 SHOULD 断开。
 *
 * [negotiate] 是服务器侧的这条规则（原样应答，否则回 [LATEST_SUPPORTED]）；
 * 客户端侧的宣告 / 校验见 [McpClient.initialize]。
 *
 * ## 修订版取舍
 *
 * - 2025-11-25 是**仍以 initialize 握手建立会话**的最新修订版；之后的
 *   2026-07-28 改为无状态协议（取消 initialize 握手与 Mcp-Session-Id，
 *   每个请求在 `_meta` 里声明协议版本，服务器必须实现 server/discover），
 *   本仓尚未实现，不在此列。等修订版升级时只需改本文件。
 * - 同时保留 2025-06-18 / 2025-03-26 / 2024-11-05：服务器只回这些旧版时
 *   会话照常建立，而不是被当成「握手成功但零工具」。
 *
 * ## HTTP 请求头
 *
 * 规范 Transports「Protocol Version Header」：initialize 之后的所有 HTTP
 * 请求 MUST 携带 [HEADER]，值 SHOULD 是握手协商出的版本；服务器收到不支持
 * 的版本 MUST 回 400。客户端实现见 [McpHttpTransport]。
 *
 * ## 宽松策略（刻意偏离规范）
 *
 * 规范要求客户端不支持服务器应答的版本时断开。本仓的立场是**连通优先**：
 * 只要对方回了能解析的 initialize 结果就继续会话，仅留一条告警与启动事件
 * 详情（见 [McpClient.initialize]）。tools/list 与 tools/call 的报文形状
 * 在上述修订版之间是增量可选字段，按宽松 JSON 解析即可消费，断开只会让
 * 用户凭空少一台服务器。
 */
object McpProtocolVersions {

    /** 仍以 initialize 握手建会话的最新修订版（客户端宣告 / 服务器回退应答）。 */
    const val LATEST_SUPPORTED = "2025-11-25"

    /** 2025-06-18：结构化工具输出（structuredContent / outputSchema）、HTTP 后续请求必带协议版本头。 */
    const val REV_2025_06_18 = "2025-06-18"

    /** 2025-03-26：Streamable HTTP 传输取代 HTTP+SSE，工具注解（annotations）。 */
    const val REV_2025_03_26 = "2025-03-26"

    /** 2024-11-05：HTTP+SSE 传输的早期握手修订版（2025-03-26 起被 Streamable HTTP 取代），旧的固定宣告值。 */
    const val REV_2024_11_05 = "2024-11-05"

    /** 本仓实现的全部握手修订版，新 → 旧。 */
    val SUPPORTED: List<String> = listOf(LATEST_SUPPORTED, REV_2025_06_18, REV_2025_03_26, REV_2024_11_05)

    /** HTTP 请求头名：initialize 之后的所有请求携带本次会话协商出的协议版本。 */
    const val HEADER = "MCP-Protocol-Version"

    /** 协议版本是否在本仓的支持列表内（null / 空白 / 未知修订版 → false）。 */
    fun isSupported(version: String?): Boolean = version != null && version in SUPPORTED

    /**
     * 服务器侧协商（规范 Lifecycle「Version Negotiation」的应答侧）：客户端请求
     * 的版本在 [SUPPORTED] 内 → 原样应答；否则（缺失 / 空白 / 不支持）回
     * [LATEST_SUPPORTED]。内置服务器与逆向 Host 的 initialize 共用这一条规则。
     */
    fun negotiate(requested: String?): String =
        requested?.takeIf { isSupported(it) } ?: LATEST_SUPPORTED

    /**
     * 从 JSON-RPC 对象里读 `protocolVersion`：既用于 initialize 请求的
     * `params`（客户端宣告的版本），也用于 initialize 响应的 `result`
     * （服务器应答的版本）。防御式读取 —— 缺失 / JSON null / 非字符串 /
     * 空白一律视为未上报，返回 null（畸形字段不向上抛）。
     */
    fun protocolVersionOf(obj: JsonObject?): String? =
        (obj?.get(FIELD_PROTOCOL_VERSION) as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.takeIf { it.isNotBlank() }

    private const val FIELD_PROTOCOL_VERSION = "protocolVersion"
}
