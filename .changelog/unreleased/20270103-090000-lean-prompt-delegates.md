<!-- pr: lean-prompt-delegates -->

- 委派代理改用精简 system prompt 档（`AgentConfig.leanSystemPrompt`）：隔离子代理（`SubAgentRunner`）与集群槽位（`ApexClusterSlotAgent`）的工具面被收窄，此前却拿到与主代理相同的完整 system prompt——Memory 沉淀（它调不到 `Memory*` 工具）、终端策略、方言地图、权限阶梯、能力扩展攻略、设备 / 已连接服务快照、工具 / 技能目录、文件处方与通用规则，以及「你是 Android 上的 CODING agent」的身份，与「看不到主对话历史、只完成委派任务」的设定自相矛盾；这些段落还随设备状态逐轮变化，破坏 prompt cache 前缀
- 精简档保留：中性身份句、角色、3 行工具使用纪律、思考指令、工具清单、Session Context（委派方的角色提示）、2 行输出处理提醒；默认档（主代理）字节不变
- `EngineLeanPromptTest` 3 项（缺席段落 / 保留段落 / 体积至少减半）；`SubAgentRunnerTest` 断言子代理配置请求精简档
