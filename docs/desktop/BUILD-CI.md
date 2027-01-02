# Mobile 与 Desktop 统一构建发布

唯一入口：Actions → **Build RikkaMinis**（`.github/workflows/build-apk.yml`）。选择分支后点 Run workflow，`target` 控制构建范围：

| 事件 / target | Mobile · Android | Desktop | 发布行为 |
| --- | --- | --- | --- |
| `main` 命中 push 路径，或 main 手动 `all` / 省略输入 | 是 | 三个平台 | 全部成功后统一更新 Release |
| 功能分支手动 `all` / 省略输入 | 是 | 三个平台 | 仅 Actions artifacts，不发布 |
| 任意分支手动 `mobile` | 是 | 跳过 | 仅 artifacts，不更新 Release |
| 任意分支手动 `desktop` | 跳过，包括 NDK 和 Go | 三个平台 | 仅 artifacts，不需要 Android 签名密钥 |

路径过滤只决定是否启动，不按文件分流。`src/android/**`、`src/desktop/**`、`src/shared/**`、`assets/launcher-p2/**`、`deps/**`、发布脚本、统一工作流及列入 paths 的校验脚本均可触发；单纯 README / 图片改动不触发。运行标题显示 `Build all · <分支>`。同一 ref 的 push 和手动 all 共用并发组，取消旧的在途构建；mobile / desktop 分别隔离，单端验证不会取消联合发布。取消不等于版本保证，发布脚本另做防回滚检查。

## 依赖与发布边界

```text
workflow-check ─┬─ prepare ─┬─ checks ───────────────┐
                │           └─ build（等 checks） ───┤
                └─ desktop（Win / Linux / mac） ────┴─ release（仅 main + all）
```

`workflow-check` 在两端构建前执行离线工作流 / 发布包契约、共享迁移回归、Kotlin → CSS 令牌和单一模型来源检查（含双端 shared-core 依赖、wrapper 一致性），并运行 Android learning 验证器、进程证据及 fullchat 标准库宿主门禁。fullchat 正向 native/CLI 用例没有官方缓存 AAR 时明确 skip；此处不下载替代二进制、不启动模拟器，也不冒充 API 35 UI 验证。专用 Android 验证工作流负责官方 AAR 和真机证据。P1 / 子任务等独立入口也检查 canonical shared 来源。

Android `prepare` 只构建一次原生输入，交给并行 `checks` / `build`；`checks` 运行 shared-core 与完整 Android 单测、P1 回归和 instrumented 编译。`build` 验证 APK 签名 / 内容，等同 SHA 的 checks 成功后才上传，不直接发布。Desktop 矩阵只依赖 workflow-check，不下载 APK 或接触签名密钥，各平台失败不取消其他平台，但**任一平台失败 / 取消 / 跳过均阻止联合 Release**。只有独立 release job 持有 `contents: write`，其他构建 job 是只读仓库权限；build 另有 `actions: read` 查询 tests。

每个 Desktop runner 使用匹配架构的 Temurin 17 和 Node 22，在 `src/desktop` 执行：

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
DESKTOP_VERSION=$(python ../../scripts/release_bundle.py desktop-version)
# 仅执行下表中与当前系统及架构匹配的一条打包命令
# 追加 --config.extraMetadata.version="$DESKTOP_VERSION"
```

CI 的 Desktop 版本由 `package.json` 基础版本追加 `-beta.<GITHUB_RUN_NUMBER>`，通过 extraMetadata 注入打包内的应用元数据及文件名，不修改 package.json / lockfile。本地构建仍使用基础版本。Android 保留 `1.0.0-beta.<运行号>` / `220000000 + 运行号`；双端版本号不强行相同，靠同 SHA / run 关联。Windows 数字文件版本与 macOS bundle 字段仍由 electron-builder 处理，不把 SemVer 注入当成所有 OS 版本字段已验证。

使用干净签出，保留 `src/desktop/gradle/wrapper`、锁文件及已生成的 PNG/ICO/ICNS。Windows 用 Git Bash；Ubuntu 24.04 需要 `libgtk-3-0t64 libfuse2t64 xz-utils`。`runtime` 用当前 JDK 的 jlink 生成，不能复用其他平台的目录。`dist` 先检查服务和图标，再以 `--publish never` 调用 electron-builder。

共享 JVM 离线入口优先使用上述 wrapper 步骤已缓存的 **项目固定 Gradle 分发**，不能被 runner 自带的 `GRADLE_HOME` 覆盖。仅当该变量指向同版本、且包含完整 compiler / serialization / JUnit / Hamcrest JAR 时才可作为备用；不下载依赖、不静默借其他版本。`test_shared_regression_inputs.py` 覆盖全局版本错配、缺 JUnit、含空格路径及多个缓存候选。

| Runner | 命令 | Artifact 后缀 | 包格式 |
| --- | --- | --- | --- |
| `windows-2022` | `npm run dist -- --win nsis zip --x64` | `win-x64-unsigned` | NSIS `.exe`、ZIP |
| `ubuntu-24.04` | `npm run dist -- --linux AppImage deb zip --x64` | `linux-x64-unsigned` | AppImage、deb、ZIP |
| `macos-15` | `npm run dist -- --mac dmg zip --arm64` | `mac-arm64-unsigned` | DMG、ZIP |

每个平台打包后、上传前执行 `python tests/package_smoke.py --unpacked <matrix.unpacked> --output package-check --static-only`，检查 `app.asar` 的生产入口、服务主类与 shared-core JAR，并要求应用和内置 Java 的二进制格式都匹配包布局（Linux ELF、Windows PE、macOS Mach-O），且 Java 架构覆盖应用架构。对应目录分别为 `dist/win-unpacked`、`dist/linux-unpacked`、`dist/mac-arm64/RikkaMinis.app`。仅用标准库，不安装 GUI 自动化依赖、不关闭沙箱，也**不表示运行过窗口或安装程序**。离线布局反例测试在 `workflow-check` 执行。

## 下载与复核

从 [统一 Release](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest) 下载，或从具体运行的 **Artifacts** 下载 `RikkaMinis-apk` / `RikkaMinis-desktop-<后缀>` 并解开外层压缩包。四个 artifact 各有 `BUILD-METADATA.json` 和 `SHA256SUMS`；每种格式必须恰好有一个符合版本 / 平台 / 架构的非空文件。Linux AppImage 的架构名为 `x86_64`，deb 为 `amd64`，ZIP 为 `x64`。不上传 unpacked、blockmap 或更新配置。在完整下载 / 解压目录运行：

```bash
sha256sum -c SHA256SUMS       # Linux / Windows Git Bash
shasum -a 256 -c SHA256SUMS   # macOS
```

只下载部分 Release 包时，Linux / Git Bash 使用 `sha256sum --ignore-missing -c SHA256SUMS`；macOS 可用 `shasum -a 256 <文件>` 与对应清单行比较。

### 联合 Release 契约

1. release job 用四次精确 artifact 名下载当前 run，分别放入子目录，不使用 pattern / merge-multiple 或跨 run 输入。
2. `scripts/release_bundle.py assemble` 用标准库先逐一校验文件集合、摘要、版本、SHA、repository、runId / runNumber，再合并 **1 APK + 7 Desktop 包**。缺件、额外文件、空文件、重复清单、越界路径、链接和来源不符全部拒绝，不产生半成品发布目录。
3. 输出 `assets/` 内八个包、统一 `BUILD-INFO.json` 与总 `SHA256SUMS`，另有不上传的 `RELEASE-NOTES.md`；APK 保持 `RikkaMinis-arm64-v8a.apk`，桌面包保留版本名。Android 暂存还会核对 AGP `output-metadata.json` 的真实 versionName / versionCode。
4. `publish` 只允许 main + all + push / workflow_dispatch，再次校验本地 bundle 后才调用 GitHub。保留 **android-latest** URL，Release 名称改为 Mobile + Desktop。首次发布可创建 draft，校验后公开；已有公开 Release 不主动转 draft。
5. 先上传版本化桌面包，再替换稳定 APK、BUILD-INFO 和总摘要。必须取得全部远端资产的 `uploaded` 状态、精确长度与 GitHub SHA-256 digest，并读回 BUILD-INFO；缺少 digest 失败关闭，不降级为仅比较大小。检查后只删除匹配本工作流命名规则的旧 Desktop 包，保留未知手工资产，最后更新发布说明。
6. 防旧 run 回滚：比较上次 BUILD-INFO 的 runNumber 和现存 `-beta.<运行号>` 桌面资产水位；更旧 run 拒绝，同 run 重试必须保持 runId / SHA。现存 Git tag **不强制移动**，避免破坏旧标签引用；自动 Source code 归档不是当次二进制源码凭据，使用 BUILD-INFO 的 SHA 或对应 commit 页面获取源码。

**发布不是原子事务。** 对已有公开 Release，API 请求之间存在混合状态；取消 / 网络失败也可能留下部分资产，不能拿旧发布说明当作新包已发布完成的证明。成功结束并且总摘要 / BUILD-INFO 一致才算收口。若需要不可变版本，可后续另行设计正式 tag 发布，此流程不擅自改标签策略。

### 失败与重跑

- 构建失败可重跑失败 job：`upload-artifact overwrite: true` 只替换当前 run 的对应 artifact；其他成功 job 保留，BUILD-METADATA 允许实际 buildAttempt 小于等于当前发布 attempt，来源必须仍是同 run / SHA，BUILD-INFO 逐项记录，不谎称全都来自当前 attempt。
- 发布失败通常重跑失败的 release job 即可，不必重编成功包；如已存在同批桌面包，脚本幂等覆盖并继续检查 / 清旧包。若 GitHub 留下零字节 `state=starter` 的 BUILD-INFO，只有可用桌面版本水位才允许同批或更新批修复，旧批仍被拒绝。
- **已标 uploaded 但损坏 / 无法读取的 BUILD-INFO 不自动删除。** 需维护者核对运行与已有资产后人工修复；无有效水位的 starter 也需人工处理。403、缺摘要或远端字节不符必须先排障，不能绕过校验。
- Desktop 无 Windows 发布者签名、Apple Developer ID 签名或公证；macOS 可能含本地 ad-hoc 签名。Android 保留固定 debug 签名以兼容升级，并非生产签名。摘要不证明发布者身份，打包不等于真机安装 / GUI 验收，联合发布不代表功能完全对齐。

失败时查看对应 job 日志及 `desktop-tests-<平台>-<架构>-<尝试次数>`（保留 7 天），含当时已有的 Gradle / Node 测试日志和 XML、HTML 报告。若在测试启动前失败，可能没有报告。

离线检查：从仓库根目录执行：

```bash
python3 scripts/test_unified_build_workflow.py -v
python3 scripts/test_release_bundle.py -v
python3 scripts/test_shared_regression_inputs.py -v
python3 -m unittest discover -s scripts -p 'test_android_learning_verification.py' -v
python3 -m unittest discover -s scripts -p 'test_android_learning_processes.py' -v
python3 verification/fullchat/test_check_apks.py
python3 verification/fullchat/test_guards.py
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
