---
name: android-development
description: Android 开发纪律。涉及 Gradle 构建、Compose 界面、adb 调试、单元测试、APK 打包与 PRoot 环境约束的 Android 项目任务时使用。
license: Apache-2.0
version: 1.0.0
---

# Android 开发

本技能对齐 Google 官方 Android skills 的覆盖面（Gradle、Compose、测试、调试），并补上本机的环境约束。
按需查阅对应章节，不要凭记忆猜 API。

## 环境约束（先读）

- 终端运行在 PRoot Ubuntu 沙箱里，不是 Android 设备本身。`adb`、`sdkmanager`、Android SDK 只在用户装了 SDK 的环境里可用，用 `adb devices` 先确认，不要假设一定有设备。
- Android SDK 不在 PATH 时用 `TerminalExec` 查 `ANDROID_HOME` / `ANDROID_SDK_ROOT`，不要猜路径。
- 构建可能需要联网下载依赖；失败先看是否离线，不要重试超过 2 次。
- 应用本身跑在手机上，能直接装 APK 时优先用 `AppInstall`。

## Gradle

- 项目根目录执行 `./gradlew <task>`；先看 `./gradlew tasks` 确认任务名，不要臆造任务。
- 只跑受影响模块：`./gradlew :app:compileDebugKotlin`、`:app:testDebugUnitTest`。
- 测试过滤：`--tests "com.example.FooTest"`。
- 构建失败先看第一个 `e: ` 或 `FAILED` 行，不要从最后一个往前猜。
- 依赖冲突用 `./gradlew :app:dependencies --configuration debugRuntimeClasspath`。

## Compose

- 用 `MaterialTheme` 与现有组件，不要自造按钮/卡片；图标用 `Icons` 现有项。
- 状态用 `remember` / `rememberSaveable`；跨页面共享用 ViewModel 的 `StateFlow`。
- 列表用 `LazyColumn` 并给稳定 `key`。
- 重组开销大的地方用 `derivedStateOf` 与按需读取。
- 主题用项目已有的颜色语义（`MaterialTheme.colorScheme`），不要写死颜色。

## 测试

- 单元测试放 `src/test`，JUnit4 + `runTest`，不用 `runBlocking` 与 `Thread.sleep`，用假类替身，不引入 mock 框架。
- 先看仓库已有的同类测试，照着写，命名用反引号中文用例名。
- 测试要验证行为，不要只断言实现细节。

## 调试

- `adb logcat -d | grep -i <tag>` 取崩溃日志；崩溃先看 `FATAL EXCEPTION` 后的栈。
- 截图：`adb exec-out screencap -p > /sdcard/screen.png`。
- 应用无响应用 `adb shell dumpsys activity top | head -50`。

## 打包与安装

- Debug APK：`./gradlew :app:assembleDebug`，产物在 `app/build/outputs/apk/debug/`。
- 安装：`adb install -r <apk>`；没有设备时用 `AppInstall`。
