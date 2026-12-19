# 市场安装账本（market.lock，2026-12）

> 评审结论：市场此前是一个下载入口，不是供应链——制品模型、来源、内容指纹、
> 撤销全缺。本账本是供应链的第一块地基，对应评审 P0「市场整体重写」的第一步。
> 第二切片（2026-12-20）：账本变得可信且可见——卸载同步出账、对账安全网、
> 已装清单的来源 / 安装时刻 / 漂移徽标。
> 第三切片（2026-12-20）：市场的 MCP / 连接器安装全部经安装漏斗入账，
> 已装页签对这两类同样显示来源与漂移。

## 一、它是什么

一个追加式账本文件 `files/market/market.lock`。每次市场安装成功后记一条：

| 字段 | 含义 |
| --- | --- |
| `key` | `类型:id`（`skill:web_scraper` / `mcp:github` / `connector:feishu`） |
| `kind` / `id` | Skill 用 manifest id；MCP 用配置名；连接器用 def id |
| `source` / `origin` | 来源与坐标。Skill：`manifest` / `zip`；MCP 与连接器取闭合词表（`manual` / `import` / `catalog` / `hub` / `mcpso` / `operit` / `registry` / `github`，常量在 `MarketLedger.SOURCE_*`）；坐标为目录条目 / 仓库地址 / 文件名 |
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
- **安装走漏斗**：市场页的每一处 MCP / 连接器安装都经 `MarketLedgerSync.installMcp` /
  `installConnector`（Skill 经 `recordSkillInstall`）——注册表写入成功才入账；写入
  返回 failure 或抛异常时账本绝不多出条目。
- **删除走漏斗**：市场页的每一处用户删除都经 `MarketLedgerSync`——先调注册表移除，
  成功之后才删账本条目；注册表移除失败（返回 false / 抛异常 / 取消）时条目保留。
- **原子写入**：先写 `.tmp` 再改名；改名失败直接写目标文件。
- **坏档隔离**：解析失败把坏文件改成 `.corrupt` 后缀，从空账本起步——一个坏文件不卡死市场。
- **纯 JVM**：`core:tool-registry`，JUnit4 + 临时目录，时间由 `now` 参数（`MarketLedgerSync`
  的假钟）注入；注册表依赖经 `MarketLedgerSync.Ports` 注入，安装路径以写注册表的 lambda
  传入，测试手写 fake / 脚本化结局。

## 四、接线

### 安装入账（`MarketLedgerSync` 漏斗，市场各安装路径收口）

入账只有一个出口：`MarketLedgerSync.installMcp` / `reinstallMcp` / `installConnector` /
`recordSkillInstall`，包住「写注册表」那一步——注册表成功才记账，失败（`Result.failure`
或抛异常，含取消）绝不多出条目。市场的调用点不再直接碰 `mcpManager.addServer` /
`connectorRegistry.add`：

| 制品 | 市场入口 | 调用点 | `source` | `origin` |
| --- | --- | --- | --- | --- |
| Skill | 模板 / URL / 魔搭 / ClawHub / GitHub / 粘贴 JSON | `MarketInstallManager.installSkillFromJson` | `manifest` | 空 |
| Skill | 本地 ZIP 导入 | `MarketInstallManager.installSkillFromFile` | `zip` | 空 |
| MCP | 添加对话框（含沙箱 STDIO） | `MarketViewModel.addMcpServer` → `MarketInstallManager.addMcpServer` | `manual` | 空 |
| MCP | 精选目录（随包 mcp_catalog） | `installCatalogEntry` → 同上 | `catalog` | 空 |
| MCP | 社区配置导入（粘贴 JSON / 本地 .json） | `importMcpConfig` → 同上 | `import` | 本地文件名 |
| MCP | 官方仓库（apex-mcp-hub） | `MarketHubController.installMcp` → 同上 | `hub` | `Ultra-Guru/apex-mcp-hub/<条目>` |
| MCP | mcp.so 社区目录 | `MarketMcpSoController.installServer` → 同上 | `mcpso` | 详情页地址 |
| MCP | Operit 社区插件 | `MarketOperitController.installPlugin` → 同上 | `operit` | 仓库页地址 |
| MCP | MCP Registry（官方 / PulseMCP） | `MarketRegistryController` → `RegistryMcpInstaller.install` | `registry` | 仓库地址 |
| MCP | GitHub 仓库探测（server.json / .mcp.json / src monorepo） | `MarketInstallManager.installGithubCandidate` → `RegistryMcpInstaller.install` | `github` | 仓库地址 |
| 连接器 | 添加表单 | `MarketViewModel.addConnector` → `MarketInstallManager.addConnector` | `manual` | 空 |

- `RegistryMcpInstaller` 是 GitHub 探测与 Registry 目录的共用安装器，自己注入
  `MarketLedgerSync`（不依赖 `MarketInstallManager`，依赖图无环）；npm 沙箱预装后
  写配置失败的回滚分支不产生条目。
- 已安装管理的「编辑」保存（`MarketViewModel.updateMcpServer` → `MarketInstallManager.updateMcpServer`
  → `reinstallMcp`）是覆盖写，同样入账：沿用既有条目的来源 / 坐标 / 版本，
  `reinstallCount` 加一——否则用户自己刚保存的编辑会被漂移徽标误报。
- 不经市场账本的 MCP 写入（按约定不改非市场路径）：扩展系统的 MCP 适配端口（统一
  安装向导 / Agent 扩展工具共用）、设置页 GitHub MCP 配置、WebSearch 渠道的
  `SearchMcpInstaller`、融合包 / 插件宿主 / 官方 GitHub MCP 预置、Agent 的 `McpConnect`
  工具（无同名配置时直接写注册表）。
  这些服务器没有账本条目，已装页签不显示来源与漂移。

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

- **非市场路径的 MCP 安装不入账**：扩展系统的 MCP 适配端口（统一安装向导与 Agent
  扩展工具共用，改它会连带改变 Agent 工具的行为）、设置页 GitHub MCP 配置、WebSearch
  渠道安装器、融合包 / 插件宿主预置——这些服务器没有账本条目；若要让市场的统一安装
  向导入账，需在扩展适配层按来源记账；
- 初版口径（`hashScheme = 0`）的 Skill 条目要重装一次才参与漂移判定；
- MCP 的 STDIO 形态指纹不含 command / args（口径沿用首批的 `name|url|transport`）；
- `source` 粒度粗：Skill 的所有 JSON 路径都记为 `manifest`，URL / GitHub / ClawHub /
  魔搭的区分尚未落到入账；MCP / 连接器已在安装点带来源；
- 依赖解析与 `BundleManifest` 五类统一；
- 基于账本的快照回滚与撤销。
