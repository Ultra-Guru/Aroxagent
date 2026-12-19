<!-- pr: fix/mcp-title-and-version-header -->

- MCP 客户端读取工具顶层的 `title`（规范自 2025-06-18 起的位置），更早服务器放在 `annotations` 里的照旧兼容
- 逆向 MCP 主机对带无效或不受支持 `MCP-Protocol-Version` 头的请求回 400 并列出支持的版本（规范要求）；不带该头的请求照常放行
