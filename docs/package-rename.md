# 包名更换（com.apex.agent → com.arox.agent，2026-12）

> 背景：仓库已更名为 Ultra-Guru/Aroxagent，代码包名随之整体更换。
> 本文记录改了什么、刻意保留什么、对已安装用户的影响，以及真机验收清单。

## 一、改动范围

| 对象 | 之前 | 现在 |
| --- | --- | --- |
| Kotlin 包 / 目录 / 导入 | `com.apex.agent.*` | `com.arox.agent.*` |
| `namespace`（主应用与插件 APK） | `com.apex.agent` | `com.arox.agent` |
| 跨 APK 契约（action / extra） | `com.apex.agent.plugin.PLUGIN` … | `com.arox.agent.plugin.PLUGIN` … |
| AIDL（终端服务 / 插件 SDK） | `package com.apex.agent…` | `package com.arox.agent…` |
| JNI 导出符号 | `Java_com_apex_agent_…` | `Java_com_arox_agent_…` |
| 布局自定义 View FQN / `rootProject.name` | `com.apex.agent.browser.NeonRingView` / `apex-agent` | `com.arox.agent…` / `aroxagent` |
| CI workflows / scripts / docs 的 FQN 与路径 | 同步替换 | |

纯机械替换：路径含 `com/apex/agent` 的文件 `git mv`，三种子串全仓替换，残留核对为零。

## 二、刻意保留：已发布的应用身份

`applicationId` 是应用在系统里的身份：数据目录、覆盖升级、Shizuku 与权限授予都以它
为准。一旦发布就不能更改——改了就是**另一个应用**：老版本无法被覆盖升级，
Ubuntu rootfs / 工作区 / 保险库 / 记忆全部留在旧目录且新包名无权读取。

因此本仓保留已发布的身份，只更换代码包名：

| Gradle 项 | 值 | 说明 |
| --- | --- | --- |
| `namespace` | `com.arox.agent` | 代码包、`R` 类、`BuildConfig` |
| `applicationId`（主应用） | `com.apex.agent` | 已发布身份，不变 |
| `applicationId` / 插件 id（工作流插件） | `com.apex.agent.plugin.workflow` | 已发布身份，不变；新插件 APK 可覆盖升级旧安装 |

两者允许不同（Android 官方支持）。应用的对外名称由 `app_name` 资源决定，用户看不到
包名；`AboutScreen` 展示的 `BuildConfig.APPLICATION_ID` 仍是旧身份，这是预期行为。

如果将来确需更换应用身份（例如品牌或法律原因），不要直接改这一行：需要先在旧版本里
做「导出数据 → 新应用导入」的迁移通道，并作为新的主版本号发布。届时把
`app/build.gradle.kts` 与 `plugins/plugin-workflow/build.gradle.kts` 的 `applicationId`
改成 `com.arox.agent…` 即可，不牵动其它代码。

## 三、对已安装用户的影响（覆盖升级）

数据目录不变，因此 rootfs、工作区、保险库、记忆、偏好全部保留，升级链照常。

一次性影响只有一条：**无障碍服务需要重新开启**。无障碍服务的组件名由
「applicationId / 类全名」组成，类名随代码包名变化，系统会把旧条目视为已失效：

- 系统设置 → 无障碍里的开关在升级后回到关闭状态，用户需手动重新开启；
- 有 Root / Shizuku 的设备可由 `PhoneSystem {"repair_accessibility": true}` 自动写回；
- 权限引导页（新手引导 / 权限页）会如实显示未开启，按引导重开即可。

Shizuku 授权、悬浮窗、通知权限按 applicationId 发放，不受影响。

用旧 action 字符串编译的第三方插件需要重新编译（本仓内置插件已同步）。

## 四、验证口径

- GitHub Actions 全绿（App Module Compile + 模块单测 / Static Analysis / Build Debug APK /
  JNI 契约测试 / AIDL / Hilt / Room 代码生成）；
- **未做真机回归**（沙箱无设备）。首次装机请重点看：

| 检查项 | 预期 |
| --- | --- |
| 覆盖安装旧版本 | 升级成功（不是并排安装）；rootfs / 工作区 / 记忆仍在 |
| 升级后首次启动 | 无崩溃；若从最近任务恢复旧界面状态也正常 |
| 系统设置 → 无障碍 | 重新开启后，终端 / 手机操控 / 自动化正常 |
| Shizuku | 授权保持，无需重新授予 |
| 终端（JNI / AIDL） | Ubuntu 环境可用 |
| 插件发现 | 旧插件 id 被拦截并引导卸载；工作流插件可覆盖安装 |

## 五、刻意不动

- 六个兄弟库的 Maven 坐标（`com.apex.browser` / `workspace` / `memkit` 等）：属于独立
  仓库，改坐标要各自发版并同步锁文件；经代码检索六库源码没有 `com.apex.agent` 引用。
- 类名（`ApexAgentEngine` 等）、应用显示名 `app_name`、`.changelog/released`、`promo/`、
  `vendor/`、`ComposeFoundry/`。
