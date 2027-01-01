<!-- pr: app-dead-code-cleanup -->

- 清理 app 层死代码：删除 13 个全仓零引用的函数（设置页未接线的引导态 / 元信息条两个 Composable、ClusterViewModel 的 ticker 入口、FileOpener 预览判定、UpdateChecker 下载地址选择、SkillAnalytics 清单解析、MarketInstallManager 旧安装入口、AnrWatchdog 文件列表、设置导航偏好的失效读写等）
- Coding 屏不再收集从未读取的 agentSettings 状态流（每次设置变更触发无意义重组）
- 删除只被死代码引用的中英文案 4 条
