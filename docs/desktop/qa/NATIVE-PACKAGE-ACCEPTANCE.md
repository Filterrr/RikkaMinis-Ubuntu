# 原生 Electron 与内置 JVM 安装包验收

日期：2026-12-31（Asia/Shanghai）。基于功能分支 `feat/desktop-shared-build`，原实施基准 `4bd4bbd`。本记录针对本轮接续修复，不扩大为移动端与桌面端全功能等价。

## 本轮修复

1. `electron/policy.cjs`：同文档 `#settings` / `#files` 片段导航后不再误拒绝 IPC。仍要求相同 WebContents、相同主帧，并严格比较协议、host、文件路径与 query。
2. `scripts/p1-regression/run.py`：修复共享 `ThinkingLevel.kt` 迁移后的失效旧路径。49 项当前生产源码输入在下载/编译前校验；新增 `--check-sources` 离线模式。
3. 另外三个纯 JVM 回归入口改用共享模型源码。没有把模型复制回 Android；双端继续共用 `src/shared/core`。
4. `build-apk.yml` 仍是唯一入口：`all / mobile / desktop` 不变，Android 原有签名、检查、上传与 Release 门禁不绕过；新增共享迁移反例测试及三平台 unpacked 内容静态检查。
5. 恢复可复用的 `native_smoke.py` / `package_smoke.py`，删除原工具对其他会话路径、固定调试端口和固定显示号的依赖；沙箱例外必须显式传入。
6. `package_smoke.py` 的 `inspect()` 现在先比较目录布局、应用、包内 Java 三者的平台格式（ELF / PE / Mach-O），再检查 JVM 是否覆盖应用全部 CPU 架构。报告新增 `appBinaryPlatform` 和 `javaBinaryPlatform`。格式检查不证明 ABI、系统库或安装程序可用。

## 实跑结果

| 项目 | 本轮结果 | 证据 |
| --- | --- | --- |
| Kotlin shared-core + Desktop service | 强制重跑 `--rerun-tasks`，11 个测试、0 失败；安装分发成功 | `kotlin-gradle.txt` |
| Android P1 | 真实生产逻辑编译，Editor / Workflow / Artifact / DraftLifecycle 四个 main 全部完成 | `p1-regression.txt` |
| 移动端原预构建检查 | scan 6/6、下载工具测试 22、项目试验脚本 52 + 59 通过；翻译缺失仅保留原警告 | 本轮命令结果，非 APK 编译证明 |
| 唯一构建工作流契约 | 9 个离线测试通过 | `offline-checks.txt` |
| 共享迁移路径反例 | 6 个测试通过，含旧路径、源码缺失、离线模式不创建工具目录 | `offline-checks.txt` |
| 包布局、平台与架构 | 9 个测试通过；含 12 种跨系统错配及两个未知格式反例，均为合成样本 | `offline-checks.txt` |
| Node 22 宿主 | 9 个 host tests + settings 检查通过 | `host-checks.txt` |
| Linux ARM64 打包 | electron-builder 26.18.0，Electron 45.8.3，`--dir` unpacked 成功，约 359 MiB | `src/desktop/dist/linux-arm64-unpacked/`（忽略的本地产物） |
| 真实源码桌面 | 两次独立 Electron/JVM 冷启动通过 | `native/report.json` |
| 真实打包桌面 | 静态完整性 + 两次独立冷启动通过；确认使用包内 Java | `package-native/report.json`、`package-native/package-static.json` |

### 接续复验（2026-12-31 21:03–21:09）

- 修复前新增测试复现了 12 次未抛错：只替换同架构 JVM 的 6 个有向组合，以及应用和 JVM 同时换成另一平台、二者仍互相匹配的 6 个组合。修复后全部被预期的平台断言拒绝。另有两个未知格式用例验证错误来源。
- 本次重新执行 9 + 6 + 9 个离线测试、共享源与令牌检查、Gradle 强制重编译（3 + 3 + 5 个 JVM 测试，零跳过和失败）、Android P1 四组。Gradle 与 P1 子命令退出码均为 0；PRoot 外层在两个长命令结束时返回 -1，已另行核对新生成的 XML、构建成功标记及四组 P1 结束标记。
- 对先前生成的 Linux ARM64 unpacked 包重新执行 `python3 -S` 静态验收及两次原生冷启动，三项平台字段均为 `linux`，两项架构均为 `arm64`。重新编译的源码版也完成两次冷启动，退出后均无残留。没有重新制作安装器；Node 22 宿主测试和移动端预构建扫描保留前轮结果。

### 原生断言

源码与打包路径均验证：

- 实际 Electron 文件页面，经真实 preload IPC 访问 JVM；未替换桥接、未连接付费模型。
- 独立 Electron preload 执行上下文、冻结 contextBridge；renderer 无 `require/process/module`。
- 设置 UI 创建提供商，保存后密钥输入为空；`/api/state`、`/api/export` 与 DOM 不回显合成测试密钥。
- 空密钥保存仍保留凭据；第二次冷启动保留提供商与 `hasKey`。
- 设置页及显式 `#settings` 导航后 IPC 仍可用。
- 内容视口 1600×1000；截图保存在各自报告目录。
- 窗口正常关闭后 Electron/JVM 退出，先检查没有遗留进程，再做失败兜底清理；不会靠强杀把退出泄漏涂成成功。
- 包路径通过 `/proc/<pid>/exe` 确认 JVM 是 `dist/linux-arm64-unpacked/resources/runtime/bin/java`，不是 PATH 或外部覆盖值。

### 沙箱与环境

本机为 Android 上的 Ubuntu 24.04 / aarch64 PRoot，Xvfb 无头显示，JDK 17、官方 Node 22.24.0（下载文件已对官方 SHASUMS256 校验）。原生验收显式使用 `--no-sandbox`，没有改变生产 `sandbox: true`、contextIsolation 或 CSP。报告 `preloadSandboxed: null`；**不声称已验证 OS 沙箱隔离**。日志中的 DBus / udev / inotify 警告来自该环境，不能当成桌面系统实机证明。

## 可复现命令

从仓库根目录执行离线门禁：

```bash
python3 scripts/test_unified_build_workflow.py -v
python3 scripts/test_shared_regression_inputs.py -v
python3 -m unittest discover -s src/desktop/tests -p 'test_package_smoke.py' -v
python3 scripts/check_shared_core.py
python3 scripts/generate_desktop_tokens.py --check
python3 scripts/p1-regression/run.py --check-sources
# 下条会使用 Kotlin 工具链编译并执行真实 P1 回归：
python3 scripts/p1-regression/run.py
```

在匹配架构的 Linux、JDK 17、Node 22.12+ 下：

```bash
cd src/desktop
bash ./gradlew --no-daemon --rerun-tasks :shared-core:test :service:test :service:installDist
npm ci
npm test
npm run runtime      # 已存在 runtime 时不要重复生成
npm run pack -- --linux --arm64
python3 tests/native_smoke.py --output ../../docs/desktop/qa/native
python3 tests/package_smoke.py --unpacked dist/linux-arm64-unpacked --output ../../docs/desktop/qa/package-native
```

动态验收需 Python Playwright、Xvfb、xdpyinfo；它连接现有 Electron，不下载 Playwright 浏览器。仅在 PRoot / 无沙箱测试环境显式追加 `--no-sandbox`。普通 x64 Linux 应使用 `--x64` 与 `dist/linux-unpacked`，不要执行 ARM64 二进制。

## 未验证与下一步

- **未推送、未触发远端 Actions、未合并 main。** 本地离线测试不能证明 GitHub runner 三平台实际打包成功。
- 未构建完整 Android APK；当前环境没有匹配项目 compileSdk 36 的 Android SDK / 原生输入。P1 与静态扫描通过不是 APK 编译、签名或安装通过。
- Windows x64 / Linux x64 / macOS ARM64 的正式矩阵需要在对应原生 runner 跑 `build-apk.yml`；Windows/macOS 当前只有校验器合成布局测试，不是实包或 GUI 测试。
- 本轮 Linux ARM64 是 unpacked 测试包，不是 `.deb` / AppImage / NSIS / DMG，也没有发布者签名或公证。
- 子智能体 / MCP / 技能 / 定时任务 / 工作流的执行器与自动记忆召回仍未达到移动端能力，详见 `src/desktop/README.md`；下一阶段应继续抽取平台接口与共享执行核心，而非复制两套实现。
