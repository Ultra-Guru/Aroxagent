# 市场安装账本（market.lock，2026-12）

> 评审结论：市场此前是一个下载入口，不是供应链——制品模型、来源、内容指纹、
> 撤销全缺。本账本是供应链的第一块地基，对应评审 P0「市场整体重写」的第一步。

## 一、它是什么

一个追加式账本文件 `files/market/market.lock`。每次市场安装成功后记一条：

| 字段 | 含义 |
| --- | --- |
| `key` | `类型:id`（`skill:web_scraper` / `mcp:github` / `connector:feishu`） |
| `kind` / `id` | Skill 用 manifest id；MCP 用配置名；连接器用 def id |
| `source` / `origin` | 来源（内置模板 / manifest / zip / github / modelsphere / clawhub / manual）与坐标（URL / 仓库 / 文件名） |
| `version` | 安装时的版本号（未知留空） |
| `contentHash` | 安装内容的 SHA-256（Skill 为安装文本；MCP / 连接器为稳定字段拼接） |
| `installedAt` / `updatedAt` | 首次安装与最近覆盖时刻 |
| `reinstallCount` | 同键被重复安装的次数 |

## 二、它回答的三个问题

1. **装了什么**：跨 Skill / MCP / 连接器三种注册表的共同索引（`entries()` / `find()`）。
2. **有没有被改过**：`verify(actual)` 比对当前指纹与入账指纹，返回漂移清单。
3. **重装覆盖了哪一版**：覆盖保留首次安装时刻并累加 `reinstallCount`。

## 三、纪律

- **不参与安装流程**：各注册表仍是各自的事实源，账本只是共同索引；写入失败不阻断安装。
- **原子写入**：先写 `.tmp` 再改名；改名失败直接写目标文件。
- **坏档隔离**：解析失败把坏文件改成 `.corrupt` 后缀，从空账本起步——一个坏文件不卡死市场。
- **纯 JVM**：`core:tool-registry`，JUnit4 + 临时目录，时间由 `now` 参数注入。

## 四、接线

`MarketInstallManager` 在三个安装成功点入账：
- Skill：`installSkillFromJson`（内置模板 / URL / 魔搭 / ClawHub / GitHub / 粘贴 JSON 都经它）与本地 ZIP 导入；
- MCP：`addMcpServer`；
- 连接器：`addConnector`。

## 五、尚未做（后续切片）

- 卸载时同步移除账本条目（`remove()` 已有，卸载路径未接）；
- 市场页展示「已安装清单 / 漂移提示」；
- 依赖解析与 `BundleManifest` 五类统一；
- 基于账本的快照回滚与撤销。
