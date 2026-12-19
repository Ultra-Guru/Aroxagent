# 命名规范与 Agent 开放标准对照（2026-12）

> 用户反馈：「项目中很多命名不标准；工具、函数、工具调用、工作流、Agent IDE 级工具与 skills 和 MCP 都没做。」本文把业界标准术语与本仓的对应物逐项对照，给出命名规则与差距。

## 一、业界标准术语（网络调研，来源附后）

| 标准术语 | 定义（来源） | 本仓对应物 | 差距 |
| --- | --- | --- | --- |
| **Function（函数）** | OpenAI function calling 里的函数，等价于 Tool；并行调用由 `parallel_tool_calls` 控制 | 同 Tool；并行由 `AgentConfig.toolCallParallelism` 控制 | 术语统一叫「工具」，文档与 UI 不再混用「函数」 |
| **Tool call（工具调用）** | 模型输出的一次结构化调用请求：工具名 + JSON 入参 | `AgentEvent.ToolCallStart` / `ToolOutputChunk` / `ToolCallComplete`；流式参数分片 `ToolCallArgsDelta` | 一致 |
| **Workflow（工作流）** | 多步骤任务的编排：计划、执行、验证收尾 | `ExecutionPlan` / `PlanStep` / Goal 模式 / `AgentConfig.mode` | 一致 |
| **Skill（技能）** | **一个目录里的 `SKILL.md`**，YAML frontmatter 必填 `name` 与 `description`，正文是操作说明；**渐进披露**：启动时只载入 name + description，正文按需读取（agentskills.io 规范） | `SkillManifest`（`apex-skill-v1` JSON）；新增 `SkillMdParser` 把标准 SKILL.md 转成清单；`assets/skills/<目录>/SKILL.md` 随包释放 | **本轮补齐**：同一个技能文件在本仓、Claude Code、Google Android CLI 之间通用 |
| **MCP** | Model Context Protocol：Host ↔ Client ↔ Server 的开放协议 | `McpClient` / `McpManager` / `McpHostServer` | 工具 id 形如 `Mcp{Server}{Tool}`，无分隔符；MCP 规范允许 |
| **Agent IDE 级工具** | 编码 agent 的文件级工具：读 / 写 / 改 / 搜索 / 诊断 | `CodeRead` / `CodeWrite` / `CodeEdit` / `CodeGrep` / `CodeGlob` / `CodeCheck` / `CodeRepoMap` | 齐全 |
| **Android dev skill** | Google 官方为 Android CLI / Android Studio 提供 `android skills`；社区为 Claude Code 提供 Android 技能 | **本轮内置** `android-development` 技能（`assets/skills/android-development/SKILL.md`） | **本轮补齐** |

## 二、命名规则（本仓）

| 对象 | 规则 | 示例 |
| --- | --- | --- |
| 工具 id | PascalCase，仅字母数字，≤64 字符，全局唯一 | `CodeRead`、`SkillActivate`、`PhoneTap` |
| 技能 id | PascalCase（由标准 kebab-case 名转换） | `AndroidDevelopment` |
| 技能目录与 SKILL.md `name` | 小写字母数字与连字符（Agent Skills 规范） | `android-development` |
| 事件 | 名词 + 阶段 | `ToolCallStart`、`ResponseComplete` |


## 三、减少提示词注入

提示词注入指把大段说明文字塞进系统提示词让模型「照着做」。它的问题：占用上下文、难以测试、随版本漂移。本仓的改进方向：

- **技能走渐进披露**：启动时只有技能名与描述进提示词（约 100 token / 个），正文在 `SkillActivate` 后才读取。随包技能释放时不自动激活，因此不再默认全文注入。
- **能用代码表达的不用提示词**：命名校验、参数校验、权限门、版本协商都已在代码里（`SkillNaming`、JSON schema、权限门、MCP 版本协商）。
- **SKILL.md 按规范在加载时校验（2026-12）**：`SkillMdParser` 现在逐条执行 agentskills.io 的硬性规则——`name` 1–64 个字符、小写字母数字、连字符只在中间且不连续；`description` ≤1024 个字符；声明了 `name` 时必须与所在目录名一致。不合规范的文件在随包释放时跳过并记日志；带目录名调用时直接报错（`SkillMdParser.Invalid`，文案可展示给用户）。

## 来源

- Agent Skills 规范：<https://agentskills.io/specification>；<https://platform.claude.com/docs/en/agents-and-tools/agent-skills/overview>
- MCP Tools（工具名不含空格、逗号或特殊字符，服务器内唯一）：<https://modelcontextprotocol.io/specification/2025-11-25/server/tools>
- OpenAI Function calling：<https://developers.openai.com/api/docs/guides/function-calling>
- Google Android skills：<https://developer.android.com/tools/agents/android-skills>
