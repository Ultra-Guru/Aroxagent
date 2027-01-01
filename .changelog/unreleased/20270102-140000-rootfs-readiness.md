<!-- pr: rootfs-readiness -->

- Plugin Worker / Claude 钩子的沙箱端口（`SandboxWorkerProcessPort` / `SandboxClaudeHookPort`）接线修正：旧接线把 rootfs 指向从未被创建的 `filesDir/linux/rootfs`（真实布局是 `filesDir/rootfs/ubuntu`），就绪门禁恒为 false——每次 spawn 都以「rootfs 未就绪」失败，argv 能力门也被写死成 TERMUX_BUNDLED；现改为 DI 注入 `PRootHostEnvironment` / `rootfsBaseDir` / `PRootCapabilitySource`（与 ExtensionModule、ToolModule 同源）
- 五处 DI（NodeInstallPort、ProotGitCommandRunner、REA 命令端口、MCP 沙箱 launcher 与其就绪探针、ProotSandboxCommandRunner；共六处判定）的 rootfs 就绪判定统一为 `ProotCommandSpawner.isRootfsResolvable`：旧判定只看 `current` 标记是否存在，标记损坏（指向缺失的 versions/ 目录）时门禁说就绪、实际解析失败静默回落宿主（ToolModule 的 P1 修复此前只覆盖一处）；裸布局（只有 bin/）此前在这些入口永远判未就绪
- FusionModule 的 REA 命令端口补齐 `manifestAndroidCommands`（与 TerminalExec 同样由 intents.json 派生），KDoc「逐项对齐」的说法现在成立
- `ProotCommandSpawnerTest` 新增 `isRootfsResolvable` 两项（标记可解析 / 损坏标记 / 裸布局 / 空标记回落）
