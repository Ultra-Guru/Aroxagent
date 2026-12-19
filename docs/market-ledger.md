# 市场安装账本（market.lock，2026-12）

> 评审结论：市场此前是一个下载入口，不是供应链——制品模型、来源、内容指纹、
> 撤销全缺。本账本是供应链的第一块地基，对应评审 P0「市场整体重写」的第一步。
> 第二切片（2026-12-20）：账本变得可信且可见——卸载同步出账、对账安全网、
> 已装清单的来源 / 安装时刻 / 漂移徽标。

## 一、它是什么

一个追加式账本文件 `files/market/market.lock`。每次市场安装成功后记一条：

| 字段 | 含义 |
| --- | --- |
| `key` | `类型:id`（`skill:web_scraper` / `mcp:github` / `connector:feishu`） |
| `kind` / `id` | Skill 用 manifest id；MCP 用配置名；连接器用 def id |
| `source` / `origin` | 来源（内置模板 / manifest / zip / github / modelsphere / clawhub / manual）与坐标（URL / 仓库 / 文件名） |
| `version` | 安装时的版本号（未知留空） |
| `contentHash` | 安装内容的 SHA-256（口径见下） |
| `hashScheme` | 指纹口径：`0` = 初版（Skill 取安装原文，注册表侧无法复算）；`1` = 统一口径（`MarketContentHash`）。首批账本文件缺此字段按 `0` 读入 |
| `installedAt` / `updatedAt` | 首次安装与最近覆盖时刻 |
| `reinstallCount` | 同键被重复安装的次数 |

## 二、它回答的问题

1. **装了什么**：跨 Skill / MCP / 连接器三种注册表的共同索引（`entries()` / `find()`）。
   已装管理页签按注册表为准逐个查账本，展示「来源 · 安装时刻」。
2. **有没有被改过**：账本指纹与当前内容指纹不一致即漂移，已装卡片显示
   「内容已改动」徽标（`MarketLedgerSync` 的投影；`verify(actual)` 是同一比对的批量入口）。
3. **重装覆盖了哪一版**：覆盖保留首次安装时刻并累加 `reinstallCount`。
4. **账本与注册表对不上怎么办**：`reconcile` 按注册表现状清掉孤儿条目（见下）。

## 三、纪律

- **注册表是事实源，账本只是共同索引**：账本不参与安装流程，写入失败不阻断安装；
  已装清单永远从注册表出发——账本里多出来的条目不会变成界面上的行。
- **指纹只有一个口径**：`MarketContentHash`（core/tool-registry）是唯一出处，
  安装入账与已装清单校验调用同一个函数，两侧不会各算各的：
  - Skill：注册表内 manifest 的规范编码文本。不用安装原文——注册表落盘的是解码后
    重新编码的结果（id 归一、prettyPrint），原文在注册表侧取不回来，重启重载后
    同样可复算；JSON 路径与本地 ZIP 路径同一口径。
  - MCP：`name|url|transport` 稳定字段。
  - 连接器：`id|type|endpoint` 稳定字段。
  - 初版口径（`hashScheme = 0`）的 Skill 条目不参与漂移判定——宁可不提示也不误报，
    重装后自动升级为统一口径。摘要只用于比对，不验证来源可信度。
- **删除走漏斗**：市场页的每一处用户删除都经 `MarketLedgerSync`——先调注册表移除，
  成功之后才删账本条目；注册表移除失败（返回 false / 抛异常 / 取消）时条目保留。
- **原子写入**：先写 `.tmp` 再改名；改名失败直接写目标文件。
- **坏档隔离**：解析失败把坏文件改成 `.corrupt` 后缀，从空账本起步——一个坏文件不卡死市场。
- **纯 JVM**：`core:tool-registry`，JUnit4 + 临时目录，时间由 `now` 参数注入；
  注册表依赖经 `MarketLedgerSync.Ports` 注入，测试手写 fake。

## 四、接线

### 安装入账（`MarketInstallManager`）

- Skill：`installSkillFromJson`（内置模板 / URL / 魔搭 / ClawHub / GitHub / 粘贴 JSON
  都经它）与本地 ZIP 导入——指纹同为 `MarketContentHash.skill(manifest)`；
- MCP：`addMcpServer`；连接器：`addConnector`（指纹 `MarketContentHash.mcp` / `.connector`）。

### 卸载出账（`MarketLedgerSync`，每种制品一条漏斗）

`MarketplaceModule.provideMarketLedgerSync` 组装 `MarketLedger` +
`MarketRegistryLedgerPorts`（三张注册表的接线）+ AppLogger 留痕桥，注入 `MarketViewModel`：

| 界面入口 | 漏斗 |
| --- | --- |
| 已安装管理 · Skills / 集成：卸载技能 | `uninstallSkill`（`SkillRegistry.uninstall` 成功才出账） |
| 已安装管理 · MCP：删除 | `removeMcpServer`（`McpManager.removeServer` 正常返回才出账） |
| 已安装管理 · 连接器：删除 | `removeConnector`（`ConnectorRegistry.remove` 成功才出账） |

### 对账安全网（`reconcile`）

`MarketLedger.reconcile(isInstalled)`：纯函数式的判定（账本条目 + `类型, id` 是否仍安装
的谓词）→ 孤儿条目移除。谓词先判完全部条目再落盘，任一谓词抛异常则整次对账作废；
不认识的类型一律保留。`MarketLedgerSync.reconcile()` 把三张注册表的现状接成谓词，
`MarketViewModel.reconcileLedger()` 在「我的成员 / 已安装管理」视图加载时触发
（切到该视图、以及在该视图下的每次刷新）：IO 线程 fire-and-forget，失败吞掉并经
AppLogger 留痕，绝不阻塞列表与 UI。覆盖的路径：扩展 / 插件管理器卸载、Agent 工具
卸载、文件被直接删掉。

### 已装清单投影（来源 / 安装时刻 / 漂移）

`skillInfos` / `mcpInfos` / `connectorInfos` 以注册表清单为准逐个查账本，产出
`InstallInfo(source, installedAt, drift)`；没有账本条目的已装制品不出现在投影里。
`snapshotState()` 在 IO 线程取投影（防御式：任何失败退化为空投影，列表照常展示），
已装管理四个页签（Skills / MCP / 连接器 / 集成）经 `MarketLedgerFootnote` 渲染
「来源 · 安装时刻」一行，漂移时追加「内容已改动」徽标（`MarketLedgerUi.kt`）。

## 五、尚未做（后续切片）

- **MCP / 连接器的真实安装点未入账**：市场页的 MCP 安装（手动添加 / 目录安装 /
  编辑保存 / 配置导入、Hub / mcp.so / Registry / Operit 各安装器）直接调
  `mcpManager.addServer`，连接器添加直接调 `connectorRegistry.add`——都不经
  `MarketInstallManager.addMcpServer` / `addConnector`，所以这两类目前没有账本条目，
  已装页签也就不显示来源与漂移（代码路径已就绪，入账后才生效）。接线属于改动安装流程，
  本切片按约定不碰；
- 初版口径（`hashScheme = 0`）的 Skill 条目要重装一次才参与漂移判定；
- MCP 的 STDIO 形态指纹不含 command / args（口径沿用首批的 `name|url|transport`）；
- `source` 粒度粗：所有 JSON 路径都记为 `manifest`，URL / GitHub / ClawHub / 魔搭的
  区分尚未落到入账；
- 依赖解析与 `BundleManifest` 五类统一；
- 基于账本的快照回滚与撤销。
