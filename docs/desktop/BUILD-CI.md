# Android 与 Desktop 统一构建

唯一入口：Actions → **Build RikkaMinis Android APK and Desktop**（`.github/workflows/build-apk.yml`）。选择分支后点 Run workflow，`target` 控制构建范围：

| 事件 / target | Android | Desktop |
| --- | --- | --- |
| `main` 命中 push 路径、手动省略输入或 `all` | 是 | 三个平台 |
| `mobile` | 是 | 跳过 |
| `desktop` | 跳过，包括 NDK 和 Go | 三个平台 |

路径过滤只决定是否启动，不按文件分流。`src/android/**`、`src/desktop/**`（含 resources 图标）、`src/shared/**`、`assets/launcher-p2/**`、`deps/**`、统一工作流及列入 paths 的校验脚本均可触发。手动验证桌面时建议选功能分支和 `desktop`，不需要 Android 密钥。桌面专用运行使用独立并发组，不取消同分支正在发布的 APK。

## 依赖与发布边界

`workflow-check` 在两条路径前执行离线契约测试、Kotlin → CSS 令牌一致性与单一模型来源校验（含双端 shared-core 依赖和 wrapper 一致性）。Android-only 的 `checks` 同样运行 `:shared-core:test`。随后 Android `prepare` 一次性生成原生输入，`checks` 和 `build` 并行；构建验证签名、APK 内容并等待同 SHA 的 `checks` 成功后才上传 APK。只有 `main` 能更新 `android-latest`。固定 debug 签名用于升级兼容，并非生产签名。

Desktop 矩阵只依赖 `workflow-check`，不下载 Android 产物。各平台独立失败，不取消其他平台；桌面失败会使整次运行失败，但**不会撤销或阻止**通过 Android 门禁的 APK 发布。每个 runner 使用匹配架构的 Temurin 17 和 Node 22，在 `src/desktop` 执行：

```bash
bash ./gradlew --no-daemon --stacktrace :shared-core:test :service:test :service:installDist
npm ci
npm test
node tests/settings.test.cjs renderer/settings.js
npm run runtime
./runtime/bin/java -version
# 仅执行下表中与当前系统及架构匹配的一条打包命令
```

使用干净签出，保留 `src/desktop/gradle/wrapper`、锁文件及已生成的 PNG/ICO/ICNS。Windows 用 Git Bash；Ubuntu 24.04 需要 `libgtk-3-0t64 libfuse2t64 xz-utils`。`runtime` 用当前 JDK 的 jlink 生成，不能复用其他平台的目录。`dist` 先检查服务和图标，再以 `--publish never` 调用 electron-builder。

| Runner | 命令 | Artifact 后缀 | 包格式 |
| --- | --- | --- | --- |
| `windows-2022` | `npm run dist -- --win nsis zip --x64` | `win-x64-unsigned` | NSIS `.exe`、ZIP |
| `ubuntu-24.04` | `npm run dist -- --linux AppImage deb zip --x64` | `linux-x64-unsigned` | AppImage、deb、ZIP |
| `macos-15` | `npm run dist -- --mac dmg zip --arm64` | `mac-arm64-unsigned` | DMG、ZIP |

## 下载与复核

从对应运行的 **Artifacts** 下载 `RikkaMinis-desktop-<后缀>` 并解开外层压缩包。每种格式必须恰好有一个非空文件；CI 对 `dist` 源文件生成 `SHA256SUMS`，再按清单复核待上传副本。未上传 unpacked 目录、blockmap 或更新元数据。在解压目录运行：

```bash
sha256sum -c SHA256SUMS       # Linux / Windows Git Bash
shasum -a 256 -c SHA256SUMS   # macOS
```

Desktop **仅上传 Actions artifact**，不发 Release，无 Windows 发布者签名、Apple Developer ID 签名或公证；macOS 可能包含本地 ad-hoc 签名。系统可能警告或阻止启动。清单只能检查内容一致性，不能验证发布者身份。打包成功不等同于真机安装或 GUI 验收。

失败时查看对应 job 日志及 `desktop-tests-<平台>-<架构>-<尝试次数>`（保留 7 天），含当时已有的 Gradle / Node 测试日志和 XML、HTML 报告。若在测试启动前失败，可能没有报告。

离线检查：从仓库根目录执行 `python3 scripts/test_unified_build_workflow.py -v`。只需标准库；已安装 PyYAML 时附加 YAML 结构解析。该命令不触发远端任务，也不下载或构建安装包。
