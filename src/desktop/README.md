# RikkaMinis Desktop

同一仓库、同一 `src/shared/core` Kotlin 库、同一 [build-apk.yml](../../.github/workflows/build-apk.yml) 构建入口。桌面界面采用已确认的瓷羽设计，使用 Electron 提供窗口与受控 IPC，JVM 服务处理持久化和模型请求。不是把移动端截图套进窗口。

## 开发运行

需要 Node 22.12+、JDK 17；不需要 Android SDK。

```bash
cd src/desktop
bash ./gradlew :shared-core:test :service:test :service:installDist
npm ci
npm test
npm start
```

Windows 可用 Git Bash，或将 `bash ./gradlew` 换成 `gradlew.bat`。本机没有 Java 在 PATH 时，设置 `JAVA_HOME` 并把其 `bin` 加到 PATH，或指定 `RIKKA_JAVA` 为 Java 可执行文件。服务数据默认在 Electron 用户数据目录的 `service/`，不会读写移动端数据。

```bash
npm run runtime  # 用当前原生 JDK 生成内置 Java，不下载第三方 runtime
npm run dist    # 当前平台的安装包；其他平台需对应原生宿主
```

CI 默认 `target=all` 同时构建 mobile 和 Desktop，**仅 main 且两端及全部三平台通过后联合发布**到 [统一 Release](https://github.com/Filterrr/RikkaMinis-Ubuntu/releases/tag/android-latest)，保留旧标签和 APK 链接。Windows x64、Linux x64、macOS ARM64 原生矩阵包含七个桌面包，并与 APK 一起生成总 `SHA256SUMS` 和 `BUILD-INFO.json`；桌面 CI 版本为 `package.json` 基础版本追加 `-beta.<运行号>`，本地版本不变。单选 `mobile` / `desktop` 或功能分支仅留 Actions artifacts，不更新 Release。详见 [统一构建发布说明](../../docs/desktop/BUILD-CI.md)。桌面包未配置发布者签名或 Apple 公证，不能把产物哈希当成发布者身份证明；旧 Git tag 不强移，源码以 BUILD-INFO 的 SHA 为准。

## 已实现与边界

| 模块 | 当前状态 |
| --- | --- |
| 主题 / 图标 / 三栏界面 | 日夜主题；使用移动端当前 B1 帆影图标。固定参考数据场景可做像素对照 |
| 共享库 | 模型定义、ThinkingLevel、品牌令牌、模型组排序、子任务单调预算时钟与角色上限单一来源；desktop wire codec 为平台无关模块 |
| 服务商与模型 | 真实增删改查、写入式密钥、读取模型列表的连接测试；完整 `provider:model` 身份优先，失效目标不静默改选 |
| 对话 | OpenAI-compatible / Anthropic / Gemini 流式文本，会话持久化，用户停止 |
| 文件与命令 | 显式选择项目目录；文本读取和保存；显式命令控制台（不是 PTY） |
| 模型受控只读工具 | 默认关闭、每次发送显式 opt-in、每个 `file_list` / `file_read` 调用单独审批；安全目录句柄拒绝链接与越界，停止/重启/导入不复权；宿主写入/命令和 MCP 均为独立范围 |
| 高风险宿主工具 | 默认不选、范围二次确认、逐次审批；`file_write` 创建/匹配内容哈希替换文本，`shell_execute` 有界非交互执行；cwd 不是沙箱，停止不能撤销副作用；详见 [边界](../../docs/desktop/HOST-TOOLS.md) |
| 备份 | 原子合并、失败回滚、提交日志恢复；保留设置、正文与用量；凭证和目录绑定不默认导出 |
| Android ProviderConfig | 支持 API-key 类型模型与分组引用映射；不静默转换 OAuth / Azure / Responses 配置 |
| 显式子智能体 | 默认文本，最多并发 4 个，幂等、停止及预算超时；本次启动可另审固定目录 / MCP 资源只读工具，逐调用审批，不授予写入 / 命令或自动唤醒父模型；见 [子任务工具](../../docs/desktop/SUBAGENT-TOOLS.md) |
| MCP 资源执行 | 无认证 Streamable HTTP；显式选服务/预览/二次确认，再逐次审批 `resources/list` / `resources/read`；无自动连接、不执行远端 tools/call；详见 [执行边界](../../docs/desktop/MCP-RESOURCES.md) |
| 定时任务 / 工作流 | 显式预览 / 付费确认的串行文本执行；定时仅应用打开且另行布防时生效，重启 / 导入不续权，无 OS 后台唤醒；见 [自动化边界](../../docs/desktop/AUTOMATION.md) |
| 技能 / 记忆上下文 | 输入框显式勾选工作区原文、完整预览确认后才发送；预览后变更拒绝、失败保留草稿；不自动召回、不授予工具权限，正文进入历史后会重发 |
| 模型分组路由 | 已执行顺序回退 / 轮询 / 低成本优先；聊天及通用默认模型支持 `group:id`，保留请求目标并记录实际命中与尝试；组默认思考强度优先全局 |
| 记忆 | 工作区手工条目管理与显式引用；自动召回、项目作用域和后台读写尚未接入 |
| Android 专有能力 | Shizuku、无障碍、设备权限不在 Desktop 伪造提供 |

移动端和桌面端当前并非全功能等价。共库不等于两个平台共享同一个正在写入的数据目录；数据导入合并有独立校验，不能把手机私有数据库直接交给桌面并发打开。

### 模型组执行契约

- `group:id` 可作聊天选择、会话目标和通用默认模型。组选取与回退排序直接调用双端共享 `GroupRouting`；Desktop 轮询游标按接纳推进，重启重置，不因 400/409 或内部 fallback 额外推进。
- 默认对 HTTP / 连接错误 / 空响应切换，`always` 另含协议错误；停止、本地大小限制及已输出文本后都不切换。fallback 可能向多个已配置服务商发送本轮上下文和附件，界面明确提示。
- 请求保留组选取目标，消息与用量额外记录 `requestedModelId` / `groupId`，并显示实际命中模型及各次尝试。思考强度按显式请求 → 组默认 → 全局继承。
- 不包含移动端多密钥轮换、同凭据退避与健康熔断。文本子任务也使用同一模型组路由，记忆自动召回未执行。
- 桌面备份中的唯一裸模型名按源提供商规范映射，源内歧义原子拒绝。裸名 / 完整名指向同一模型时按原运行语义保留首个成员及其成本，导入响应与界面明确提示；不会静默覆盖成本。

### 显式文本子任务

- 在右侧任务页选择已启用角色，填写独立任务后启动；不自动附带父会话历史、附件或全局 Soul。默认只发送角色提示和显式任务，不授予宿主工具；可另经预览 / 二次确认选择本次只读文件 / MCP 资源范围，具体见 [子任务工具](../../docs/desktop/SUBAGENT-TOOLS.md)。
- 目标模型按请求覆盖 → 角色 → 父会话 → 通用默认继承，支持 `group:id`；思考强度按请求 → 角色 → 组 → 全局继承。失效目标不会静默换成其他模型。
- 请求必须带幂等 `requestId`；相同父会话、相同选项重试复用原任务，不同选项冲突。最多 4 个活动任务，不提供隐藏队列。
- 请求预算为 1–7200 秒并受角色上限约束。共享 `SubagentBudgetClock` 使用单调时钟；停止与超时分别记录，保留已输出正文及用量。停止父会话不会顺带停止子任务。
- 子会话本身只读，终态、父子关系与运行记录持久化。导入 / 重启的活动任务标为中断历史，绝不自动重发或恢复审批。未显式启用只读工具时仍不执行工具；启用后仅在已确认范围内、逐调用批准运行，不支持递归子任务、任意 MCP tools/call 或自动唤醒父模型。
- 服务商新增、编辑、删除与凭据更新共用原子提交日志。提交前失败回滚；提交后的镜像写盘失败保留日志供恢复。已接纳的任务若发现端点/协议变更，不把替换密钥发送给旧端点。

### 显式技能 / 记忆原文上下文

- 在聊天输入框点“上下文”，勾选启用的 `skills` / `memory` 工作区条目；默认不选择，不因导入或启用自动发送。它们不是按项目自动隔离的记忆。
- 服务端返回完整原文预览，明确确认后才附加。最多 8 项、每项正文 32 KiB，含标题与 JSON 转义的完整预览最多 128 KiB，均按 UTF-8 字节计数；超限拒绝，不暗中截断。
- 发送只带条目身份与版本指纹，由服务端重新验证。预览后更改正文/标题、停用或删除都会在消息落盘前拒绝；草稿与选择保留，重新预览确认后再发。
- 同一份冻结文本写进可见用户消息，也发给三个协议及模型组的每次尝试。**该原文成为历史与备份的一部分，后续轮会重发**；删除源条目不等于撤回历史。分享前自己检查敏感内容。
- 不把引用提升为 Soul，不运行其中的代码，不授权文件、命令或 MCP 工具，不自动加载父记忆给文本子任务。提示注入文本仍可能影响模型回答，不宣称模型绝对免疫。
- 选择只存内存草稿，按会话 / 新项目隔离，重启不自动恢复。发送中切会话不改发送目标、不清其他会话草稿；切设置不重绘尚未保存的密钥表单。
- 双端实际调用共享 `PromptContext.append`；Android 既有 API、片段顺序和记忆关闸语义保留，Desktop 不引入移动端工具运行时文案。

### 逐次审批的受控只读工具

- 输入框“工具 · 关闭”默认关闭。阅读风险说明并明确勾选后，仅当前草稿的本次发送启用；不继承到其他会话或重启，目录变化需重新确认。子任务不继承此开关，必须另行预览、选择并确认只读范围。
- 模型只能请求原生 `file_list` / `file_read`。完整参数、固定目录、会话/消息/运行/审批身份出现在工具卡片；每次调用再次审阅、勾选后才批准，也可拒绝，不存在会话级永久放行。
- 列表最多 200 项/64 KiB，UTF-8 文本最多 64 KiB；安全目录流逐级拒绝链接和越界。无安全目录句柄/fileKey 的平台拒绝此能力，不降级到字符串检查。并非对抗同用户进程、硬链接或内核的 OS 沙箱。
- 人工等待不消耗执行预算，每审批最多 300 秒；每次完整运行最多 4 个工具响应轮、8 次调用。半包、截断和非法参数整批拒绝；观察到工具调用后不透明切换服务商重放。
- 读取后原文作为普通工具数据回到原模型，保存于可见历史与备份，后续普通聊天可再次发送完整历史。结果可能包含敏感信息或提示注入；后续读取仍需独立审批。停止不撤销已读取/已发送内容；重启/导入只恢复历史，不恢复执行权限。
- Anthropic / Claude 工具启用及带工具历史续轮关闭 thinking；不采集或重建私有思考块。其他协议及普通无工具历史不变。详见 [执行边界](../../docs/desktop/CONTROLLED-TOOLS.md)。

### 单独确认的宿主写入 / 命令

- 工具范围页新增写入和宿主命令，均默认不选；选择后必须二次确认精确项目、目录与 scope，仅本次发送有效。每个实际调用还需完整参数审阅和独立批准，不能一键永久授权。
- `file_write` 正文最多 UTF-8 32 KiB；空 `expectedSha256` 只新建，替换需使用 `file_read` 返回的匹配哈希；不自动创建目录、不提供删除工具。
- `shell_execute` 命令最多 UTF-8 16 KiB、超时 1–120 整数秒，stdout/stderr 各 64 KiB；stdin 关闭，不是 PTY。**项目 cwd 不是沙箱**，命令可以访问项目外数据、联网及产生不可逆副作用。
- Stop/超时仅尽力终止当前可发现的进程，不撤销写入、删除或网络发送；导入/重启不恢复执行授权。调用与结果成为可见历史/备份，之后可能重发给服务商。具体平台限制和覆盖语义见 [HOST-TOOLS.md](../../docs/desktop/HOST-TOOLS.md)。

## 质量门禁

从仓库根目录运行：

```bash
python3 scripts/check_shared_core.py
python3 scripts/generate_desktop_tokens.py --check
python3 scripts/test_unified_build_workflow.py -v
python3 scripts/test_release_bundle.py -v
python3 scripts/test_shared_regression_inputs.py -v
python3 -m unittest discover -s src/desktop/tests -p 'test_package_smoke.py' -v
python3 scripts/test_shared_execution.py      # JDK 17 + 缓存的项目 wrapper
python3 scripts/test_shared_group_routing.py  # 同上；不编译完整 APK
python3 scripts/test_shared_prompt_context.py # Android assembler 与共享 PromptContext，22 项
python3 scripts/test_shared_tools.py          # 无平台源码的工具策略/协议兼容，不等于 Android 执行器迁移
python3 -m unittest discover -s tests -p 'test_desktop_delivery.py' -v
```

`npm test` 覆盖宿主边界与设置交互。JVM 测试不连接付费模型，使用本地 mock 断言协议与存储语义。`tests/acceptance.py` 使用 Playwright、Pillow、NumPy 做设计对照和本地服务联调，像素对照需要项目旁原始 `desktop-design/renders/`；原生 Electron 验收与浏览器测试分开记录，后者不能代替 IPC 或安装包运行证明。

Linux 真实窗口与包内 JVM 双冷启动验收，需要 Python Playwright、Xvfb、xdpyinfo；不需要下载 Playwright 浏览器。从 `src/desktop` 运行：

```bash
python3 tests/native_smoke.py --groups --subagents --context --tools --mcp-resources --host-tools --output ../../docs/desktop/qa/native
npm run pack -- --linux --arm64  # 本机为 ARM64 时；x64 宿主应改 --x64
python3 tests/package_smoke.py --unpacked dist/linux-arm64-unpacked --groups --subagents --context --tools --mcp-resources --host-tools --output ../../docs/desktop/qa/package-native
```

PRoot 测试启动需显式追加 `--no-sandbox`；这是验收环境例外，不能据此宣称 OS sandbox 已验证，也不能写入生产配置或 CI 打包命令。工具验证设置页 hash 导航后的 IPC、密钥不回显、重启持久化、真实 JVM 路径和不靠强杀的正常退出。

仓库根目录的 `scripts/desktop_acceptance.py` 按 kotlin → regression → native → package 冻结输入并生成来源证据；`scripts/desktop_delivery.py` 创建不可变交付后，用 `scripts/desktop_extracted.py --delivery <交付目录> --output <全新目录>` 独立解包复查。解包目录无 `.git`、`node_modules`、service/build；宿主仍需 Node/JDK 缓存、Python Playwright、Xvfb 和系统依赖，不能把它说成无依赖安装测试。

本地 Linux 监督器要求可用的 `pidfd_open` / `pidfd_send_signal`，否则拒绝启动；扫描失败、超时、截止或清理错误一律不能通过。非 Linux 仅提供 direct-child-only 清理并显式记录限制。`python3 -m unittest discover -s tests -p test_acceptance_process.py -v` 在仓库根目录运行相关反例。

Windows / macOS 可对相应 unpacked 目录使用 `package_smoke.py --static-only`。此模式只用标准库验证 asar、JAR、应用及 JVM 的平台格式与 CPU 架构，不运行 GUI；统一 CI 已配置为在三平台上传安装包前执行，不能当成真机启动通过。包校验器的合成布局单测也不等于真实跨平台打包。

本轮宿主工具构建及新包结果见 [宿主工具验收](../../docs/desktop/qa/HOST-TOOLS-ACCEPTANCE.md)，交付与下一步见 [持久接续入口](../../docs/desktop/CONTINUATION.md)；是否通过以本轮实际机器报告为准，不拿旧数量替代。HTML5 原文测试使用锁定 parse5 并进入 npm test。独立解包在源码旁单独依赖目录从宿主 npm cache 离线 ci，不借原 node_modules，源码自身仍保持干净。历史里程碑：[MCP 资源](../../docs/desktop/qa/MCP-RESOURCES-ACCEPTANCE.md)、[受控只读工具](../../docs/desktop/qa/CONTROLLED-TOOLS-ACCEPTANCE.md)、[显式上下文](../../docs/desktop/qa/EXPLICIT-CONTEXT-ACCEPTANCE.md)、[文本子任务](../../docs/desktop/qa/TEXT-SUBAGENT-ACCEPTANCE.md)、[模型组](../../docs/desktop/qa/MODEL-GROUP-ACCEPTANCE.md)、[原生包](../../docs/desktop/qa/NATIVE-PACKAGE-ACCEPTANCE.md)。

`?fixture=reference` 是开发视觉 fixture，不写工作区、不调用模型。正常启动使用真实状态；不要用 fixture 的示例运行数据冒充真实服务能力。

接口与安全约定见 [IMPLEMENTATION-CONTRACT.md](../../docs/desktop/IMPLEMENTATION-CONTRACT.md)，打包和许可证说明见 [resources/BUILD.md](resources/BUILD.md)。
