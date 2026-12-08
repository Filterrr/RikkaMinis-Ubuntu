<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/readme/hero-dark.png">
  <img src="assets/readme/hero-light.png" alt="RikkaMinis Ubuntu — A personal AI workspace. On Android." width="100%">
</picture>

# RikkaMinis · Ubuntu

**不止于对话，让手机成为你的 AI 工作台。**

接入你选择的模型，把 Ubuntu、浏览器、子智能体与设备工具放进同一段对话。

[![Android](https://img.shields.io/badge/Android-8.0%2B%20%7C%20arm64--v8a-2E7A82?style=flat-square&logo=android&logoColor=white)](#快速开始) [![Build](https://github.com/Filterrr/RikkaMinis-Ubuntu/actions/workflows/build-apk.yml/badge.svg?branch=main)](https://github.com/Filterrr/RikkaMinis-Ubuntu/actions/workflows/build-apk.yml) [![Ubuntu](https://img.shields.io/badge/Ubuntu-24.04-E95420?style=flat-square&logo=ubuntu&logoColor=white)](#为什么是-ubuntu-版) [![License: GPL v3](https://img.shields.io/badge/License-GPLv3-16343F?style=flat-square)](LICENSE)

**[下载 APK](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest)** · [界面预览](#界面预览) · [快速开始](#快速开始) · [开发构建](BUILDING.md) · [反馈问题](https://github.com/Filterrr/RikkaMinis-Ubuntu/issues)

**简体中文** · [English](README_EN.md)

</div>

---

## 认识 RikkaMinis

RikkaMinis Ubuntu 是一个面向 **Android 的个人 AI 智能体工作台**：聊天是入口，真正的工作由手机上的 Linux 工具环境、浏览器和设备集成完成。你可以让它整理文件、分析资料、编写并运行脚本，也可以把独立任务交给不同的子智能体。

本项目基于 [OpenMinis](https://github.com/OpenMinis/OpenMinis) 演进，聊天界面与交互受 [RikkaHub](https://github.com/rikkahub/rikkahub) 启发，持续打磨 Ubuntu 沙箱、多智能体体验和瓷羽日夜界面。

> **本地运行的是工具环境，不等于模型离线运行。** Claude、GPT、Gemini 等模型通过你配置的提供方访问；需要相应账号、API 密钥或兼容服务，费用和可用性由提供方决定。

## 界面预览

<table>
  <tr>
    <td align="center" width="33%"><b>聊天 · 子任务堆栈</b></td>
    <td align="center" width="33%"><b>会话抽屉</b></td>
    <td align="center" width="33%"><b>设置与工具入口</b></td>
  </tr>
  <tr>
    <td><img src="assets/readme/chat-tasks.jpg" alt="Android 瓷羽聊天与子任务堆栈，个人内容已遮盖" width="100%"></td>
    <td><img src="assets/readme/conversations.jpg" alt="Android 会话抽屉，私人标题、摘要与统计已遮盖" width="100%"></td>
    <td><img src="assets/readme/settings.jpg" alt="Android 设置首页：服务商、模型分组、用量、外观和子智能体" width="100%"></td>
  </tr>
</table>

<sub>Android 真实界面截图，采集于 2026-12-07；个人会话、提供方别名等已用不透明色块遮盖，图片元数据已移除。历史截图不代表最新版逐项验收，界面细节以当前安装版本为准。</sub>

<details>
<summary><b>查看瓷羽夜间设计预览</b></summary>

![瓷羽夜间界面设计预览，非实机截图](assets/readme/porcelain-night-design.jpg)

上图为项目已有 HTML 设计稿的渲染预览，**不是 Android 实机截图**。用于展示日夜视觉方向，不保证与当前版本逐像素一致。设计源见 [瓷羽设计文档](docs/ui-porcelain/README.md)。

</details>


## 从聊天，到真正完成工作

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
| **备份与恢复** | 导出 `.minisbak` 备份，恢复配置、技能、记忆与所选聊天数据；支持本地文件和远端备份目的地。 |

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

前往 **[Releases 下载 APK](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest)**，选择 `RikkaMinis-arm64-v8a.apk`，按 Android 提示允许该来源安装。

- **系统**：Android **8.0+**（API 26）。
- **架构**：仅 **arm64-v8a**，不提供 32 位或 x86 安装包。
- **存储**：预留 Ubuntu 环境解包及后续安装工具所需空间；rootfs 已随 APK 附带。

`android-latest` 指向**最新成功发布的构建**，不保证与主线最新提交同步。纯 README / 图片改动不触发 APK 构建。

### 2 · 接入模型

打开 **设置 → 服务商 / 模型分组**，添加你使用的服务与凭据，选择聊天或智能体模型，然后开始对话。模型服务的网络连接、额度和计费需要自行配置。

### 3 · 按需启用工具

- 首次打开终端时等待 Ubuntu 环境初始化，之后由智能体或你自己安装需要的软件包。
- 在设置中管理 **技能、MCP、记忆与子智能体**；无需一次性配置所有集成。
- 只授予当前任务需要的设备权限。悬浮窗、无障碍和 Shizuku 均是按功能选用，不是普通聊天的前置条件。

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

工具环境采用 **Ubuntu Base 24.04 + PRoot**，与 Android 应用分开管理。它是用户态 Linux 环境，不是虚拟机，也不提供完整系统启动或宿主 root 权限。

- **熟悉的包管理**：使用 `apt` / `dpkg` 和常见 glibc 工具链。
- **镜像自愈**：内置 `minis-mirror`，支持镜像探测、切换及失败回退。
- **环境维护**：内置 `ubuntu-companion` 技能，帮助检查工具、镜像、时区与网络。
- **重建后的包恢复**：记录 apt / pip 安装意图并尝试恢复；不是锁定版本的完整系统快照。
- **应用内终端**：使用 Termux 的 `terminal-view` 引擎处理终端渲染，并不依赖用户安装 Termux 应用。

## 隐私、权限与备份

**对话内容会发送给你选用的模型服务；网页、MCP 和平台工具也会连接对应服务。** “本地工具环境”不代表所有数据都不出设备。运行脚本、访问外部文件夹和设备自动化前，请确认任务范围与授权。

> **备份请当作密码文件保管。** 当前备份流程会携带 API 密钥、环境变量及可导出的 OAuth 等凭据，口令加密默认未开启。导出或上传前建议启用加密，不要把未加密备份提交到公开仓库或分享给他人。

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

**构建需要 JDK 17、Android SDK 36、NDK r28、Go / gomobile 等工具链**，不是只跑一次 Gradle：PRoot、rclone AAR 与 crash handler 需要先生成。完整顺序、签名说明和排障见 **[BUILDING.md](BUILDING.md)**；构建流水线以 [build-apk.yml](.github/workflows/build-apk.yml) 为准。

<details>
<summary><b>仓库导航</b></summary>

```text
src/android/       Kotlin / Jetpack Compose Android 应用
  app/src/main/
    assets/        Ubuntu rootfs、内置技能与资源
    jniLibs/       原生辅助库及构建产物
src/shared/        与上游共享的资源与规则
deps/              PRoot、rclone 及原生组件构建脚本
assets/readme/     首页品牌图与 Android UI 展示素材
docs/              功能说明、设计与接口规范
scripts/           验证、扫描和开发辅助工具
```

- [开发协作流程](docs/DEVELOPMENT_LIFECYCLE.md)
- [上游同步指南](docs/SYNCING_UPSTREAM.md)
- [贡献说明](CONTRIBUTING.md)

</details>

这是以自用为主的个人 fork，欢迎反馈可复现问题或提交改进，不承诺固定维护周期。请将本 fork 的问题提交到 **[本仓库 Issues](https://github.com/Filterrr/RikkaMinis-Ubuntu/issues)**；反馈前请移除日志中的敏感信息。

## 致谢与许可证

- **[OpenMinis](https://github.com/OpenMinis/OpenMinis)**：智能体引擎与代码基础。
- **[RikkaMinis](https://github.com/logicflow-GYW/RikkaMinis)**：本分支的派生基础。
- **[RikkaHub](https://github.com/rikkahub/rikkahub)**：聊天界面与交互设计灵感。
- **[PRoot](https://github.com/OpenMinis/proot)**、[Ubuntu Base](https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/) 与 [Termux terminal-view](https://github.com/termux/termux-app)：工具环境及终端基础。

项目使用 **[GNU GPL v3.0](LICENSE)**，第三方组件遵循各自许可，详见 [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)。感谢所有开源作者与贡献者。

<div align="center">

**你的模型，你的工具，你的工作台。**

[下载体验](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest) ·
[查看源码](https://github.com/Filterrr/RikkaMinis-Ubuntu) ·
[English](README_EN.md)

</div>
