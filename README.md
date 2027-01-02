<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/readme/hero-dark.png">
  <img src="assets/readme/hero-light.png" alt="RikkaMinis Ubuntu — A personal AI workspace. On Android." width="100%">
</picture>

# RikkaMinis · Ubuntu

**从手机到桌面，同一套核心，你的 AI 工作台。**

Mobile 承载 Ubuntu 与设备工具，Desktop 提供原生桌面工作区；共用 Kotlin 核心、统一构建发布，持续对齐体验。

[![Android](https://img.shields.io/badge/Android-8.0%2B%20%7C%20arm64--v8a-2E7A82?style=flat-square&logo=android&logoColor=white)](#快速开始) [![Build](https://github.com/Filterrr/RikkaMinis-Ubuntu/actions/workflows/build-apk.yml/badge.svg?branch=main)](https://github.com/Filterrr/RikkaMinis-Ubuntu/actions/workflows/build-apk.yml) [![Ubuntu](https://img.shields.io/badge/Ubuntu-24.04-E95420?style=flat-square&logo=ubuntu&logoColor=white)](#为什么是-ubuntu-版) [![License: GPL v3](https://img.shields.io/badge/License-GPLv3-16343F?style=flat-square)](LICENSE)

**[下载 Mobile / Desktop](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest)** · [平台与能力](#平台与能力) · [界面预览](#界面预览) · [快速开始](#快速开始) · [开发构建](BUILDING.md) · [反馈问题](https://github.com/Filterrr/RikkaMinis-Ubuntu/issues)

**简体中文** · [English](README_EN.md)

</div>

---

## 认识 RikkaMinis

RikkaMinis Ubuntu 是一个覆盖 **Android Mobile 与 Windows / Linux / macOS Desktop 的个人 AI 工作台**。聊天是入口：Mobile 把 Ubuntu、浏览器与设备集成放到手机上；Desktop 将模型、会话、项目文件与子任务放进瓷羽三栏工作区。

本项目基于 [OpenMinis](https://github.com/OpenMinis/OpenMinis)，聊天界面与交互受 [RikkaHub](https://github.com/rikkahub/rikkahub) 启发。双端直接依赖同一份 `src/shared/core` Kotlin 库，共享模型、路由、提示词、预算与工具策略等平台无关逻辑，平台能力分别适配，避免两份业务代码各自漂移。

> **本地运行的是工具环境，不等于模型离线运行。** Claude、GPT、Gemini 等模型通过你配置的提供方访问；需要相应账号、API 密钥或兼容服务，费用和可用性由提供方决定。

## 平台与能力

| 平台 | 安装包 | 工具环境与状态 |
| :--- | :--- | :--- |
| **Mobile · Android 8.0+** | arm64-v8a APK | 内置 Ubuntu Base 24.04 / PRoot、浏览器与按授权使用的设备工具。 |
| **Desktop · Windows x64** | NSIS `.exe`、`.zip` | Electron 窗口 + 本机 JVM 服务，安装包内置 Java；预览版。 |
| **Desktop · Linux x64** | `.AppImage`、`.deb`、`.zip` | 同一桌面应用与本机工具链，不内置 Android 的 Ubuntu rootfs；预览版。 |
| **Desktop · macOS arm64** | `.dmg`、`.zip` | Apple Silicon 原生构建，安装包内置 Java；预览版。 |

Desktop 已有三协议流式文本聊天、服务商 / 模型组、会话持久化与备份、显式技能 / 记忆引用、逐次审批的文件和宿主命令、受控 MCP 资源读取及子任务只读工具；定时与串行工作流仅支持**应用保持运行期间、显式确认的文本执行**。

**共库、同批发布，不等于当前全功能等价或自动同步数据。** Desktop 尚不提供 Android 浏览器 / 设备集成、完整多模态、MCP OAuth / stdio / 任意 tools/call、自动记忆召回或 OS 后台唤醒；两个平台不共写同一数据目录。桌面完整能力、使用步骤与限制见 [Desktop 说明](src/desktop/README.md)。上方品牌图和下方截图展示的是 Android，并非桌面运行证明。

## 界面预览

<table>
  <tr>
    <td align="center" width="33%"><b>聊天 · 子任务堆栈</b></td>
    <td align="center" width="33%"><b>会话抽屉</b></td>
    <td align="center" width="33%"><b>设置与工具入口</b></td>
  </tr>
  <tr>
    <td><img src="assets/readme/chat-tasks.jpg" alt="Android 瓷羽聊天与子任务堆栈" width="100%"></td>
    <td><img src="assets/readme/conversations.jpg" alt="Android 会话抽屉，私人标题、摘要与统计" width="100%"></td>
    <td><img src="assets/readme/settings.jpg" alt="Android 设置首页：服务商、模型分组、用量、外观和子智能体" width="100%"></td>
  </tr>
</table>

<sub>Android 真实界面截图。界面细节以当前安装版本为准。</sub>

<details>
<summary><b>查看瓷羽夜间设计预览</b></summary>

![瓷羽夜间界面设计预览](assets/readme/porcelain-night-design.jpg)

</details>


## Mobile · 从聊天，到真正完成工作

下表为 Android 能力；Desktop 当前支持范围以上方平台说明及其专用文档为准。

| 能力 | 你能做什么 |
| :--- | :--- |
| **自选模型** | 配置提供方、模型和分组，按任务选择合适的模型；支持兼容接口，不绑定单一服务。 |
| **手机上的 Ubuntu** | 在 PRoot 用户态环境中使用 `apt`、Python、Git 与命令行工具，运行脚本、处理文件，无需另装 Termux。 |
| **多智能体协作** | 自定义角色与工具权限，查看运行、排队、成功或失败状态；在详情中查看轨迹、纠偏、停止或导出结果。角色可单独导入、导出。 |
| **先计划，再执行** | 通过 `/plan` 梳理需求、调查与实施步骤，确认后用 `/plan go` 进入执行，减少边想边改。 |
| **浏览器自动化** | 打开网页、提取内容、截图与交互，把网页资料和本地脚本接起来。 |
| **Skills + MCP** | 用技能扩展工作流，用 MCP 连接外部工具；配合 Soul 和持久记忆，形成自己的工作习惯。 |
| **Android 设备工具** | 按授权访问日历、剪贴板、位置、媒体和通知等；部分系统操作需要无障碍或 Shizuku。 |
| **瓷羽日夜与悬浮任务条** | 骨瓷白与青黛夜色、会话抽屉、紧凑任务堆栈；授予悬浮窗权限后，可在其他界面旁查看任务状态。 |
| **备份与恢复** | 导出 `.minisbak` 备份，恢复配置、技能、记忆与所选聊天数据；恢复前可预演新增、覆盖与冲突项，恢复后校验文件与数据库，并可只导出不含凭据的服务商配置；支持本地文件和远端备份目的地。 |

<details>
<summary><b>不知道从哪开始？试试这些任务</b></summary>

- **文件整理**：「按日期整理这个文件夹，先给我方案，不要直接移动文件。」
- **资料研究**：「比较这三个方案，分别核实来源，再给我一页结论。」
- **代码与数据**：「把这份 CSV 清洗成统一字段，跑统计并导出图表。」
- **并行协作**：「让调研角色查资料，数据角色做统计，最后一起交叉检查。」

处理自己的文件时，先在 **设置 → 挂载外部文件夹** 中授权所需目录。

</details>

## 快速开始

### 1 · 安装应用

前往 **[统一 Releases](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest)**，按系统选择安装包。保留 `android-latest` 标签与原 APK 文件名，兼容已有下载链接；首次双端发布前，页面仍可能只有旧 APK。

**Android**：选择 `RikkaMinis-arm64-v8a.apk`，按系统提示允许该来源安装。

- **系统**：Android **8.0+**（API 26）。
- **架构**：仅 **arm64-v8a**，不提供 32 位或 x86 安装包。
- **存储**：预留 Ubuntu 环境解包及后续安装工具所需空间；rootfs 已随 APK 附带。

**Desktop**：Windows 选 `*-win-x64.exe` 或 ZIP；Linux 选 `*-linux-x86_64.AppImage`、`*-linux-amd64.deb` 或 `*-linux-x64.zip`；Apple Silicon 选 `*-mac-arm64.dmg` 或 ZIP。包名包含 `基础版本-beta.<运行号>`，桌面包内置 Java，无需另外安装 JDK。Linux 仍需系统 GTK / Electron 依赖，AppImage 需要 FUSE 2 或先解包；具体要求见 [桌面构建与包说明](src/desktop/resources/BUILD.md)。

> Desktop 暂无 Windows 发布者签名或 Apple 公证，系统可能提示风险或阻止打开。不要为了运行预览包全局关闭系统保护；打包校验通过也不等于所有平台安装器和 GUI 已实机验收。

发布规则：`build-apk.yml` 默认 `target=all`，仅 `main` 上 **APK 与全部三个 Desktop 平台通过**才更新统一 Release；`mobile` / `desktop` 单端验证及功能分支只保留 Actions artifacts，不更新下载页。纯 README / 图片改动不触发构建。Release 是**最近一次成功联合发布**，不保证等于主线最新提交；构建 commit、运行链接、各端版本和实际产物 attempt 见 `BUILD-INFO.json`。

下载 `SHA256SUMS` 与所需包到同一目录，可只校验已下载文件：

```sh
sha256sum --ignore-missing -c SHA256SUMS  # Linux / Windows Git Bash
# macOS 对单个文件运行 shasum -a 256 <文件名>，与清单对应行比对。
```

摘要只证明文件一致性，不证明发布者身份。历史 `android-latest` Git tag 不强制移动，页面自动生成的 Source code 归档不保证对应本次二进制，应使用 `BUILD-INFO.json` 的源码 SHA。滚动资产由多个 API 请求更新，并非原子切换；细节与失败重跑见 [统一构建发布说明](docs/desktop/BUILD-CI.md)。

### 2 · 接入模型

打开 **设置 → 服务商 / 模型分组**，添加你使用的服务与凭据，选择聊天或智能体模型，然后开始对话。模型服务的网络连接、额度和计费需要自行配置。

### 3 · 按需启用工具

- Mobile 首次打开终端时等待 Ubuntu 环境初始化，之后按需安装工具；Desktop 使用本机工具，不运行手机的 PRoot 环境。
- 在设置中管理 **技能、MCP、记忆与子智能体**；无需一次性配置所有集成。
- Mobile 只授予当前任务需要的设备权限；悬浮窗、无障碍和 Shizuku 不是普通聊天前置条件。Desktop 文件 / 宿主命令需要显式选择范围、确认与逐调用审批；项目工作目录不是 OS 沙箱。

<details>
<summary><b>升级与 APK 校验</b></summary>

覆盖安装需要 **相同 applicationId、相同签名证书与兼容的 versionCode**。来自不同 fork 或本地构建的 APK 不一定能直接升级；重要数据请先备份，不要为了处理签名冲突直接卸载应用。

```sh
# 查看下载 APK 的签名证书指纹
python3 scripts/apk_cert_sha256.py RikkaMinis-arm64-v8a.apk
```

如 Release 资产提供 SHA-256 摘要，也可同时校验文件摘要。证书指纹与文件摘要不是同一项校验。

</details>

## 为什么是 Ubuntu 版

工具环境采用 **Ubuntu Base 24.04 + PRoot**，与 Android 应用分开管理。它是用户 Linux 环境，不是虚拟机，也不提供完整系统启动或宿主 root 权限。

- **熟悉的包管理**：使用 `apt` / `dpkg` 和常见 glibc 工具链。
- **下载工具开箱即用**：`curl`、`wget` 与所需 arm64 依赖随 APK 内置，环境初始化、升级补装及重建时从本地安装，不需要先联网执行 apt。
- **镜像自愈**：内置 `minis-mirror`，支持镜像探测、切换及失败回退。
- **环境维护**：内置 `ubuntu-companion` 技能，帮助检查工具、镜像、时区与网络。
- **重建后的包恢复**：记录 apt / pip 安装意图并尝试恢复；不是锁定版本的完整系统快照。
- **应用内终端**：使用 Termux 的 `terminal-view` 引擎处理终端渲染，并不依赖用户安装 Termux 应用。

## 隐私、权限与备份

**对话内容会发送给你选用的模型服务；网页、MCP 和平台工具也会连接对应服务。** 运行脚本、访问外部文件夹和设备自动化前，请确认任务范围与授权。

> **Mobile 备份请当作密码文件保管。** Android 备份流程可能携带 API 密钥、环境变量及可导出的 OAuth 等凭据，口令加密默认未开启；导出前建议启用加密。Desktop 备份采用独立格式，默认不导出凭证或目录绑定，也不等于能完整恢复手机备份。两端的对话、文件与工具结果都可能含敏感信息，不要公开分享。

- 备份并非 Ubuntu 系统整盘镜像；聊天附件是否包含以备份选项和结果摘要为准。
- Android 文件夹授权不能随备份迁移到另一台设备，恢复后需重新授予。
- `/plan` 是规划工作流，不是独立的安全隔离边界；仍需检查工具权限和具体操作。

## 扩展你的工作台

| 入口 | 用途 |
| :--- | :--- |
| [MinisSkills](https://github.com/OpenMinis/MinisSkills) | 查找与安装可复用技能。 |
| [AwesomeMinis](https://github.com/OpenMinis/AwesomeMinis) | 浏览社区用例与工作流。 |
| [子智能体使用说明](docs/subagent-usability-v3.md) | 角色模板、权限、导入导出和运行详情。 |
| [瓷羽设计说明](docs/ui-porcelain/README.md) | 日夜配色、界面设计与落地说明。 |

内置的 GitHub、Cloudflare、Hugging Face 相关技能可按需配置对应 token。可用性提示基于配置是否存在，实际操作仍受账号、token 权限与外部服务限制。

## 开发与贡献

```sh
git clone --recurse-submodules https://github.com/Filterrr/RikkaMinis-Ubuntu.git
cd RikkaMinis-Ubuntu
```

- **Mobile**：JDK 17、Android SDK 36、NDK r28、Go / gomobile；PRoot、rclone AAR 与 crash handler 需要先生成，不能只跑一次 Gradle。详见 **[BUILDING.md](BUILDING.md)**。
- **Desktop**：Node 22.12+、JDK 17 和目标桌面系统；无需 Android SDK。详见 **[Desktop 开发运行](src/desktop/README.md#开发运行)**。
- **共库与发布**：双端直接依赖 `src/shared/core`，只维护一个 [build-apk.yml](.github/workflows/build-apk.yml)；完整矩阵、质量门禁与发布策略见 [统一构建说明](docs/desktop/BUILD-CI.md)。

<details>
<summary><b>仓库导航</b></summary>

```text
src/android/       Kotlin / Jetpack Compose Android 应用
  app/src/main/
    assets/        Ubuntu rootfs、内置技能与资源
    jniLibs/       原生辅助库及构建产物
src/desktop/       Electron 窗口 / IPC、瓷羽三栏 UI、Kotlin JVM 服务
src/shared/core/   Android 与 Desktop 直接依赖的共享 Kotlin 业务库
src/shared/        其他共享资源与规则
deps/              PRoot、rclone 及原生组件构建脚本
assets/readme/     首页品牌图与 Android UI 展示素材
docs/              功能说明、设计与接口规范
scripts/           验证、扫描和开发辅助工具
```

- [开发协作流程](docs/DEVELOPMENT_LIFECYCLE.md)
- [上游同步指南](docs/SYNCING_UPSTREAM.md)
- [贡献说明](CONTRIBUTING.md)

</details>

这是个人 fork，欢迎反馈可复现问题或提交改进，不承诺固定维护周期。请将本 fork 的问题提交到 **[本仓库 Issues](https://github.com/Filterrr/RikkaMinis-Ubuntu/issues)**；反馈前请移除日志中的敏感信息。

## 致谢与许可证

- **[OpenMinis](https://github.com/OpenMinis/OpenMinis)**：智能体引擎与代码基础。
- **[RikkaMinis](https://github.com/logicflow-GYW/RikkaMinis)**：本分支的派生基础。
- **[RikkaHub](https://github.com/rikkahub/rikkahub)**：聊天界面与交互设计灵感。
- **[PRoot](https://github.com/OpenMinis/proot)**、[Ubuntu Base](https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/) 与 [Termux terminal-view](https://github.com/termux/termux-app)：工具环境及终端基础。

项目使用 **[GNU GPL v3.0](LICENSE)**，第三方组件遵循各自许可，详见 [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)。感谢所有开源作者与贡献者。

<div align="center">

**你的模型，你的工具，你的工作台。**

[下载 Mobile / Desktop](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest) ·
[查看源码](https://github.com/Filterrr/RikkaMinis-Ubuntu) ·
[English](README_EN.md)

</div>
