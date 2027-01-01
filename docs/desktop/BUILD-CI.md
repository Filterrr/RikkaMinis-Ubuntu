# Android 与 Desktop 统一构建

唯一入口：Actions → **Build RikkaMinis Android APK and Desktop**（`.github/workflows/build-apk.yml`）。选择分支后点 Run workflow，`target` 控制构建范围：

| 事件 / target | Android | Desktop |
| --- | --- | --- |
| `main` 命中 push 路径、手动省略输入或 `all` | 是 | 三个平台 |
| `mobile` | 是 | 跳过 |
| `desktop` | 跳过，包括 NDK 和 Go | 三个平台 |

路径过滤只决定是否启动，不按文件分流。`src/android/**`、`src/desktop/**`（含 resources 图标）、`src/shared/**`、`assets/launcher-p2/**`、`deps/**`、`scripts/android-learning/**`、`verification/android-learning/**`、统一工作流及列入 paths 的校验脚本均可触发。双端联编选择功能分支和默认 `all`，同一次运行生成 APK 及三个 Desktop 平台产物；运行标题显示 `Build all · <分支>`。只验证桌面时可选 `desktop`，不需要 Android 密钥。桌面专用运行使用独立并发组，不取消同分支正在发布的 APK。

## 依赖与发布边界

`workflow-check` 在两条路径前执行离线契约测试、共享迁移回归、Kotlin → CSS 令牌一致性与单一模型来源校验（含双端 shared-core 依赖和 wrapper 一致性），并运行合入上游的 Android learning 验证器 **43 项标准库测试**；此处不启动模拟器、不冒充 API 35 UI 验证。MCP 门禁契约会捕获实际编译/JUnit 参数，要求 canonical `McpResourcePolicy` 及其测试被执行，并锁住 `npm test` 中的资源 UI 回归，不能仅靠注释或名称字符串报绿。源码清单检查也覆盖不经 Gradle 的 P1 / 子代理 / 回合意图 / 无 token 回归入口；P1 的 `--check-sources` 不下载工具链、不编译、不创建输出，防止模型迁移后 Android 发布门禁仍引用旧路径。Android-only 的 `checks` 同样运行 `:shared-core:test`。随后 Android `prepare` 一次性生成原生输入，`checks` 和 `build` 并行；构建验证签名、APK 内容并等待同 SHA 的 `checks` 成功后才上传 APK。只有 `main` 能更新 `android-latest`。固定 debug 签名用于升级兼容，并非生产签名。

Desktop 矩阵只依赖 `workflow-check`，不下载 Android 产物。各平台独立失败，不取消其他平台；桌面失败会使整次运行失败，但**不会撤销或阻止**通过 Android 门禁的 APK 发布。每个 runner 使用匹配架构的 Temurin 17 和 Node 22，在 `src/desktop` 执行：

```bash
bash ./gradlew --no-daemon --stacktrace :shared-core:test :service:test :service:installDist
python ../../scripts/test_shared_prompt_context.py
python ../../scripts/test_shared_tools.py
python ../../scripts/test_shared_palette.py
npm ci
npm test
node tests/settings.test.cjs renderer/settings.js
npm run runtime
./runtime/bin/java -version
# 仅执行下表中与当前系统及架构匹配的一条打包命令
```

使用干净签出，保留 `src/desktop/gradle/wrapper`、锁文件及已生成的 PNG/ICO/ICNS。Windows 用 Git Bash；Ubuntu 24.04 需要 `libgtk-3-0t64 libfuse2t64 xz-utils`。`runtime` 用当前 JDK 的 jlink 生成，不能复用其他平台的目录。`dist` 先检查服务和图标，再以 `--publish never` 调用 electron-builder。

共享 JVM 离线入口优先使用上述 wrapper 步骤已缓存的 **项目固定 Gradle 分发**，不能被 runner 自带的 `GRADLE_HOME` 覆盖。仅当该变量指向同版本、且包含完整 compiler / serialization / JUnit / Hamcrest JAR 时才可作为备用；不下载依赖、不静默借其他版本。`test_shared_regression_inputs.py` 覆盖全局版本错配、缺 JUnit、含空格路径及多个缓存候选。

| Runner | 命令 | Artifact 后缀 | 包格式 |
| --- | --- | --- | --- |
| `windows-2022` | `npm run dist -- --win nsis zip --x64` | `win-x64-unsigned` | NSIS `.exe`、ZIP |
| `ubuntu-24.04` | `npm run dist -- --linux AppImage deb zip --x64` | `linux-x64-unsigned` | AppImage、deb、ZIP |
| `macos-15` | `npm run dist -- --mac dmg zip --arm64` | `mac-arm64-unsigned` | DMG、ZIP |

每个平台打包后、上传前执行 `python tests/package_smoke.py --unpacked <matrix.unpacked> --output package-check --static-only`，检查 `app.asar` 的生产入口、服务主类与 shared-core JAR，并要求应用和内置 Java 的二进制格式都匹配包布局（Linux ELF、Windows PE、macOS Mach-O），且 Java 架构覆盖应用架构。对应目录分别为 `dist/win-unpacked`、`dist/linux-unpacked`、`dist/mac-arm64/RikkaMinis.app`。仅用标准库，不安装 GUI 自动化依赖、不关闭沙箱，也**不表示运行过窗口或安装程序**。离线布局反例测试在 `workflow-check` 执行。

## 下载与复核

从对应运行的 **Artifacts** 下载 `RikkaMinis-desktop-<后缀>` 并解开外层压缩包。每种格式必须恰好有一个非空文件；CI 对 `dist` 源文件生成 `SHA256SUMS`，再按清单复核待上传副本。未上传 unpacked 目录、blockmap 或更新元数据。在解压目录运行：

```bash
sha256sum -c SHA256SUMS       # Linux / Windows Git Bash
shasum -a 256 -c SHA256SUMS   # macOS
```

Desktop **仅上传 Actions artifact**，不发 Release，无 Windows 发布者签名、Apple Developer ID 签名或公证；macOS 可能包含本地 ad-hoc 签名。系统可能警告或阻止启动。清单只能检查内容一致性，不能验证发布者身份。打包成功不等同于真机安装或 GUI 验收。

失败时查看对应 job 日志及 `desktop-tests-<平台>-<架构>-<尝试次数>`（保留 7 天），含当时已有的 Gradle / Node 测试日志和 XML、HTML 报告。若在测试启动前失败，可能没有报告。

离线检查：从仓库根目录执行：

```bash
python3 scripts/test_unified_build_workflow.py -v
python3 scripts/test_shared_regression_inputs.py -v
python3 -m unittest discover -s scripts -p 'test_android_learning_verification.py' -v
python3 -m unittest discover -s src/desktop/tests -p 'test_package_smoke.py' -v
python3 -m unittest discover -s tests -p 'test_desktop_delivery.py' -v
python3 scripts/check_shared_core.py
python3 scripts/p1-regression/run.py --check-sources
```

这些检查只需 Python 标准库；已安装 PyYAML 时附加 YAML 结构解析。它们不触发远端任务，也不下载工具链或构建安装包；无 `--check-sources` 运行 P1 才会编译真实生产逻辑并执行 SQLite / ViewModel 回归。

提示词兼容回归可从仓库根目录单独执行 `python3 scripts/test_shared_prompt_context.py`。需要 PATH 中的 JDK 17，以及已有 wrapper 分发缓存（或 `GRADLE_HOME`）；脚本不下载依赖、不调用 Gradle、不需要 Android SDK。桌面矩阵在 Gradle 后、npm 前执行同一入口。它编译真实 Android `SystemPromptAssembler` 和 canonical shared `PromptContext`，运行四个 JUnit 类共 22 项测试；其中旧输出兼容测试逐字节比较七类片段的 2187 种 null / 空串 / Unicode 组合及两种 memory 模式。此检查不覆盖 Android UI、完整应用构建、在线模型或桌面 GUI 行为。

共享调色板兼容回归可执行 `python3 scripts/test_shared_palette.py`。同样只用 JDK 17 与固定 wrapper 缓存，编译真实 `PorcelainStackPresentationTest`、`ProductionSources` 与 canonical `PorcelainTokens`，不加载 Compose/Android、不复制色值；7 项源码/AA 对比度检查保持 `>=4.5:1`。这捕获颜色提取后仍按旧 `Color(0xFF...)` 文本形状取值的迁移漏项，并在三个 Desktop runner 及完整 Android 单测中执行，不是放宽可读性要求。

## 本地交付监督

`scripts/desktop_acceptance.py`、`desktop_delivery.py recheck` 与 `desktop_extracted.py` 采用仓库内 `acceptance_process.py` 有界执行。Linux 要求 Python 和内核允许 pidfd，缺失则启动前失败；pidfd 不可用的后代不回退数字 PID 信号。清理异常继续尽力回收并记录失败；截止 / 强制结束 reaper 不能因末次列表为空而通过。非 Linux 为明确标注的 direct-child-only，不当成跨平台后代回收验收。静态标准库 `desktop_delivery.py verify` 不导入监督器、不启动命令，仍可从交付目录独立执行。
