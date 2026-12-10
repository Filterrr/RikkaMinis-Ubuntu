<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="assets/readme/hero-dark.png">
  <img src="assets/readme/hero-light.png" alt="RikkaMinis Ubuntu — A personal AI workspace. On Android." width="100%">
</picture>

# RikkaMinis · Ubuntu

**More than a conversation. A workspace that gets things done.**

Bring your own models. Put Ubuntu, a browser, sub-agents and device tools in the same conversation.

[![Android](https://img.shields.io/badge/Android-8.0%2B%20%7C%20arm64--v8a-2E7A82?style=flat-square&logo=android&logoColor=white)](#quick-start) [![Build](https://github.com/Filterrr/RikkaMinis-Ubuntu/actions/workflows/build-apk.yml/badge.svg?branch=main)](https://github.com/Filterrr/RikkaMinis-Ubuntu/actions/workflows/build-apk.yml) [![Ubuntu](https://img.shields.io/badge/Ubuntu-24.04-E95420?style=flat-square&logo=ubuntu&logoColor=white)](#why-the-ubuntu-edition) [![License: GPL v3](https://img.shields.io/badge/License-GPLv3-16343F?style=flat-square)](LICENSE)

**[Download APK](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest)** · [UI preview](#ui-preview) · [Quick start](#quick-start) · [Build guide](BUILDING.md) · [Report an issue](https://github.com/Filterrr/RikkaMinis-Ubuntu/issues)

[简体中文](README.md) · **English**

</div>

---

## Meet RikkaMinis

RikkaMinis Ubuntu is a **personal AI workspace for Android**. Chat is the entry point; a Linux tool environment, browser and device integrations do the work on your phone. Organize files, research topics, write and run scripts, or hand independent tasks to specialized sub-agents.

Built on [OpenMinis](https://github.com/OpenMinis/OpenMinis), with chat interactions inspired by [RikkaHub](https://github.com/rikkahub/rikkahub), this fork focuses on its Ubuntu sandbox, multi-agent workflows and Porcelain light/dark interface.

> **Local tools do not mean offline model inference.** Claude, GPT, Gemini and other models are accessed through the providers you configure. Bring the required account, API key or compatible endpoint; availability and charges depend on that provider.

## UI preview

<table>
  <tr>
    <td align="center" width="33%"><b>Chat & task stack</b></td>
    <td align="center" width="33%"><b>Conversations</b></td>
    <td align="center" width="33%"><b>Settings & tools</b></td>
  </tr>
  <tr>
    <td><img src="assets/readme/chat-tasks.jpg" alt="Android Porcelain chat and sub-agent stack; personal content redacted" width="100%"></td>
    <td><img src="assets/readme/conversations.jpg" alt="Android conversation drawer; private titles, previews and counts redacted" width="100%"></td>
    <td><img src="assets/readme/settings.jpg" alt="Android settings with providers, model groups, usage, appearance and sub-agents" width="100%"></td>
  </tr>
</table>

<sub>Real Android captures from 2026-12-07. Personal conversations and provider aliases are covered with opaque masks; image metadata has been removed. These historical captures are not verification of the latest build. Details may differ in your installed version.</sub>

<details>
<summary><b>Porcelain dark design preview</b></summary>

![Porcelain dark UI design preview — not an Android screenshot](assets/readme/porcelain-night-design.jpg)

Rendered from the project's existing HTML design study, **not captured from the Android app**. This illustrates the visual direction, not pixel-for-pixel parity with the current build. See the [design notes](docs/ui-porcelain/README.md) for sources.

</details>


## From a conversation to a finished task

| Capability | What you can do |
| :--- | :--- |
| **Your choice of model** | Configure providers, models and groups. Choose a model for the job, including compatible API services, without being tied to one provider. |
| **Ubuntu on your phone** | Use `apt`, Python, Git and command-line tools inside a PRoot user-space environment. Run scripts and work with real files; no separate Termux installation required. |
| **Multi-agent collaboration** | Define roles and tool permissions, see running/queued/success/failed states, inspect traces, steer or stop a run, and export its result. Import and export individual roles. |
| **Plan before acting** | Use `/plan` to clarify requirements and investigate an approach, then `/plan go` to move into execution after review. |
| **Browser automation** | Open pages, extract content, capture screenshots and interact with sites, connecting web research with local scripts. |
| **Skills + MCP** | Extend workflows with skills and connect tools through MCP. Soul and persistent memory help personalize the workspace. |
| **Android tools** | Use calendar, clipboard, location, media and notifications with permission. Some system actions need Accessibility or Shizuku. |
| **Porcelain UI and task overlay** | Warm light and deep teal dark modes, a conversation drawer and compact sub-agent stack. With overlay permission, see task status alongside other screens. |
| **Backup and restore** | Export `.minisbak` packages for configuration, skills, memory and selected conversation data. Local files and remote backup destinations are supported. |

<details>
<summary><b>Try a first task</b></summary>

- **Organize files:** “Group this folder by date. Show me a plan before moving anything.”
- **Research:** “Compare these three options, verify the sources and give me a one-page conclusion.”
- **Code and data:** “Clean this CSV, calculate a summary and export the charts.”
- **Parallel work:** “Have a research role find sources and a data role run the statistics, then cross-check the results.”

To work on your files, grant access to the relevant directory in **Settings → Mount External Folders** first.

</details>

## Quick start

### 1 · Install

Go to **[Releases](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest)**, download `RikkaMinis-arm64-v8a.apk`, and allow installation from that source when Android asks.

- **OS:** Android **8.0+** (API 26).
- **Architecture:** **arm64-v8a** only; no 32-bit or x86 APK.
- **Storage:** Leave room for the bundled Ubuntu rootfs to unpack and for additional tools.

`android-latest` is the **latest successfully published build**, not necessarily the newest source commit. README and image-only changes do not trigger an APK build.

### 2 · Connect a model

Open **Settings → Providers / Model Groups**, configure your service and credentials, choose a chat or agent model, and start a conversation. Network access, service quotas and model charges are managed through your provider.

### 3 · Enable the tools you need

- Let the Ubuntu environment initialize when you first open the terminal, then install tools as needed.
- Manage **Skills, MCP, Memory and Sub-agents** in settings; you do not have to configure every integration at once.
- Grant only the device access a task needs. Overlay, Accessibility and Shizuku are optional features, not prerequisites for ordinary chat.

<details>
<summary><b>Upgrades and APK verification</b></summary>

An in-place upgrade needs the **same applicationId and signing certificate, with a compatible versionCode**. Builds from another fork or a local machine may not be upgrade-compatible. Back up important data first; do not immediately uninstall to work around a signature mismatch.

```sh
# Inspect the APK signing-certificate fingerprint.
python3 scripts/apk_cert_sha256.py RikkaMinis-arm64-v8a.apk
```

If the release asset provides a SHA-256 digest, verify that too. The certificate fingerprint and the file digest are different checks.

</details>

## Why the Ubuntu edition?

The tool environment uses **Ubuntu Base 24.04 + PRoot**, managed separately from the Android app. This is user-space Linux, not a virtual machine, full system boot or host root access.

- **Familiar packages:** `apt` / `dpkg` and common glibc-based tooling.
- **Downloads out of the box:** `curl`, `wget` and their arm64 dependencies ship in the APK and install locally on initialization, upgrade repair and rebuild; no initial apt download is required.
- **Mirror recovery:** `minis-mirror` probes and switches mirrors, with fallback on failures.
- **Environment maintenance:** The bundled `ubuntu-companion` skill helps check tools, mirrors, time zone and networking.
- **Package recovery after rebuilds:** Tracks apt / pip installation intent and attempts restoration; it is not a version-pinned system snapshot.
- **An integrated terminal:** Uses Termux's `terminal-view` rendering engine without requiring the Termux app.

## Privacy, permissions and backups

**Conversation content goes to your selected model service. Websites, MCP servers and platform tools connect to their respective services too.** Local tools do not imply that all data stays on-device. Review task scope and authorization before running scripts, accessing external folders or automating device actions.

> **Treat a backup like a password file.** The current backup flow carries credentials such as API keys, environment variables and exportable OAuth data. Passphrase encryption is off by default. Enable encryption before exporting or uploading, and never publish an unencrypted backup in a public repository.

- A backup is not a whole Ubuntu system image. Check backup options and the result summary for attachment coverage.
- Android folder-access grants cannot move to another device with a backup; grant access again after restoring.
- `/plan` is a planning workflow, not an independent security boundary. Review tool permissions and proposed actions.

## Extend your workspace

| Resource | Use it for |
| :--- | :--- |
| [MinisSkills](https://github.com/OpenMinis/MinisSkills) | Discover reusable skills. |
| [AwesomeMinis](https://github.com/OpenMinis/AwesomeMinis) | Explore community examples and workflows. |
| [Sub-agent guide](docs/subagent-usability-v3.md) | Role templates, permissions, import/export and run details. |
| [Porcelain design notes](docs/ui-porcelain/README.md) | Light/dark colors, UI design and implementation notes. |

Bundled GitHub, Cloudflare and Hugging Face skills can use the corresponding tokens when configured. Availability hints reflect configuration presence, not validated token scopes; actual operations depend on account permissions and service limits.

## Development

```sh
git clone --recurse-submodules https://github.com/Filterrr/RikkaMinis-Ubuntu.git
cd RikkaMinis-Ubuntu
```

**Building requires JDK 17, Android SDK 36, NDK r28, Go / gomobile and the supporting toolchain.** A plain Gradle invocation is not enough: build PRoot, the rclone AAR and the crash handler first. See **[BUILDING.md](BUILDING.md)** for the full sequence, signing and troubleshooting. The [APK workflow](.github/workflows/build-apk.yml) is the source of truth for CI.

<details>
<summary><b>Repository map</b></summary>

```text
src/android/       Kotlin / Jetpack Compose Android app
  app/src/main/
    assets/        Ubuntu rootfs, bundled skills and resources
    jniLibs/       Native helpers and build outputs
src/shared/        Resources and rules shared with upstream
deps/              PRoot, rclone and native build scripts
assets/readme/     Homepage artwork and Android UI gallery
docs/              Features, design and interface specifications
scripts/           Validation, scans and developer utilities
```

- [Development workflow](docs/DEVELOPMENT_LIFECYCLE.md)
- [Syncing upstream](docs/SYNCING_UPSTREAM.md)
- [Contributing](CONTRIBUTING.md)

</details>

This is a personal fork, primarily for self-use, without a promised maintenance schedule. Reproducible reports and improvements are welcome. Report fork-specific issues in **[this repository](https://github.com/Filterrr/RikkaMinis-Ubuntu/issues)**, and remove sensitive information from logs first.

## Credits and license

- **[OpenMinis](https://github.com/OpenMinis/OpenMinis):** Agent engine and codebase.
- **[RikkaMinis](https://github.com/logicflow-GYW/RikkaMinis):** The fork this edition builds upon.
- **[RikkaHub](https://github.com/rikkahub/rikkahub):** Chat interface and interaction inspiration.
- **[PRoot](https://github.com/OpenMinis/proot)**, [Ubuntu Base](https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/) and [Termux terminal-view](https://github.com/termux/termux-app): Tool environment and terminal foundations.

Released under **[GNU GPL v3.0](LICENSE)**. Third-party components retain their respective licenses; see [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md). Thanks to every open-source author and contributor.

<div align="center">

**Your models. Your tools. Your workspace.**

[Download](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest) ·
[Source](https://github.com/Filterrr/RikkaMinis-Ubuntu) ·
[简体中文](README.md)

</div>
