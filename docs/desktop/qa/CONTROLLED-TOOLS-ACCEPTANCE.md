# 受控只读工具 · 最终构建与新包验收

日期：2027-01-01。工作区基于 `feat/desktop-shared-build` / `4bd4bbd`；本地未提交、未推送，未触发远端 Actions。

## 当前结论

本轮工具历史/备份实现已合入；生成端、共享协议、UI 与备份契约一并收口。**冻结源码后的四阶段验收全部通过**，不是复用上轮预验收给旧 JAR 补来源。独立归档解包是后续单独一步：仅以项目 `continuation-evidence/controlled-tools-extracted-20270101/EXTRACTED-VERIFICATION.json` 的 `passed=true`、9 步完整且清理通过为完成依据，不由本文件暗示已执行。

## 新增能力与修复

- 默认关闭模型工具。每次发送显式确认只启用本次 `read_only`；每次原生 `file_list` / `file_read` 另需审批，完整参数、固定目录与身份可见。没有永久放行、命令、写文件或 MCP。
- 同一共享库 `src/shared/core` 承载只读工具定义、路径参数策略、状态转换、三协议原生调用/结果组装；Desktop 负责 Store 生命周期、HTTP、审批和安全文件 I/O。Android 继续依赖同库，但没有虚称其执行器已切换到桌面审批模式。
- 工具历史严格验证角色、字段白名单、ID/名称/参数/结果配对、顺序、最多 4 轮/8 调用及最终文本。保存前和后续回放前均验证，不接受 provider 私有 payload。
- 备份逐字保留工具结果字符串、结构化数据与原生 transcript；数据里的 `token/path/sessionId/providerId/apiKey` 等字面键不是配置凭据，不递归删除或 remap。只清空目录/运行身份、重建审批 ID；pending/approved/running 导入为 interrupted，不创建授权、内存待办或自动请求。晚期坏历史/设置错误整事务回滚。
- 一次发送成功后按冻结 revision 消费工具 opt-in；即使等待期间改正文/附件/上下文、创建后迁移、切会话、草稿冲突或成功后的 reload 失败也不沿用授权。新的显式确认 revision 保留。HTTP 失败仍保留重试草稿。
- Anthropic 孤立 `input_json_delta` 先记为已观察工具，再验证 index/start/payload；即使第一片畸形也不透明回退到另一服务商。核心反例在修复前真实失败，修复后服务集成确认第二候选请求数为零，无审批/文件数据。
- 工具卡片使用 `<pre><span>` 和 CR 字符引用保留首 LF、CRLF、HTML 字面文本及零宽原字符，无人为零宽前缀。HTML5 测试使用锁定 `parse5@7.3.0`，已纳入 npm 门禁，不依赖恰好安装的 Python html5lib。
- 回答限额统一为 4,194,304 个 authored UTF-16 文本单元，不把平台轮间分隔符计入；兼容旧生成器接受的长中文。Gemini 不透明签名在 collector/canonical/history 共用 2,097,152 UTF-16 单元上限，超限在审批前拒绝，不解码/截断。真实本地 SSE 集成覆盖 1,398,102 个中文字符及超过旧 1 MiB 历史阈值的签名；不是连接真实 Gemini 服务。

## 冻结构建与证据

仓库内唯一最终证据：`docs/desktop/qa/controlled-tools/final-20270101/`。

1. `BUILD-PROVENANCE.json` 在编译**之前**登记生产与验收输入；四阶段每步前后复查相同指纹。`kotlin-final` 明确 `--offline --no-daemon --rerun-tasks :shared-core:test :service:test :service:installDist`。
2. 22 份新生成 JUnit XML：共享核心 **77**、Desktop service **108**，共 **185**；失败、错误、跳过均为 **0**。其中 ToolProtocol **31**、ToolService **18**、ToolBackup **25**。
3. 冻结后的 **15 道**回归全部退出 0 且监督清理完整：单一共享源、品牌令牌、统一 workflow、迁移输入、包反例、交付反例、监督器反例、全部 Node UI、Android 共库预算/组路由/提示词、工具可移植性、P1 输入/真实 P1、diff-whitespace。
4. Node 中工具 UI **73/73**、HTML5 原文 **28/28**、草稿隔离 **30/30**、焦点 **6/6**；host **11**，其余设置/组选取/文本子任务/上下文门禁全部通过。交付反例 **35**，监督器/验收入口 **21**。
5. 新编译源码版真实 Electron **2 次冷启动**，打包后的实际 Electron + 包内 Java **2 次冷启动**。每次合并运行模型组、文本子任务、显式上下文和工具审批；真实冻结 preload IPC，不替换模型工具桥接。
6. 每种模式工具 mock **12 次**本地请求；批准读取的文件在可见 pending 后才创建；拒绝/停止不泄露文件；跨会话/错误 run/额外参数/重复决策拒绝；第二次冷启动不自动重发、不恢复审批权限。
7. 原文真实 Chromium `text_content()` 精确比较包含首 LF、CRLF、中文与 HTML 的文件；截图只作辅助，非仅 OCR/像素判断。
8. 包内 app.asar、JAR、Java、Electron 哈希绑定同一新构建；**28 项**生产输入一致，runtime 全部 **75 个**成员内容/链接一致。electron-builder 允许的 0644/0755 模式归一化逐处列明，不虚称权限完全一致。
9. 命令监督使用 Linux pidfd/subreaper；所有最终阶段 `timedOut=false`、`remainingPIDs=[]`、`cleanupErrors=[]`、`cleanupComplete=true`、`cleanupDeadlineExceeded=false`。没有把后台命令无最终标记当成功。

静态独立复核最初建立两项 P2 并修复；最终只读复核未发现可举证的新 P0/P1/P2。静态复核不替代以上实跑。

## 复现

仓库根目录，Node 22.12+ / JDK 17 / 已缓存 Gradle 依赖 / Python Playwright / Xvfb；PRoot 显式关闭 sandbox，仅为此本机验收例外。结果目录必须全新，不能覆盖已通过记录。

```sh
python3 scripts/desktop_acceptance.py kotlin --no-sandbox --output docs/desktop/qa/controlled-tools/reproduced
python3 scripts/desktop_acceptance.py regression --no-sandbox --output docs/desktop/qa/controlled-tools/reproduced
python3 scripts/desktop_acceptance.py native --no-sandbox --output docs/desktop/qa/controlled-tools/reproduced
python3 scripts/desktop_acceptance.py package --no-sandbox --output docs/desktop/qa/controlled-tools/reproduced
python3 scripts/desktop_delivery.py audit --evidence docs/desktop/qa/controlled-tools/reproduced --unpacked src/desktop/dist/linux-arm64-unpacked
```

交付目录为项目 `deliveries/controlled-tools-20270101/`，以实际文件及标准库 verifier 校验为准；旧显式上下文交付未覆盖。独立解包入口会在源码旁单独的 `verification-node-deps` 从宿主 npm 缓存执行离线 `npm ci --ignore-scripts`，通过 NODE_PATH 使用锁定测试依赖；不借原仓库 node_modules，解包源码保持无 `.git`、node_modules、service/build。缓存缺失应失败，不能在线偷偷补齐。

## 准确边界

仅验证 **Ubuntu 24.04 / Linux ARM64 / Android PRoot / Xvfb / 显式 no-sandbox**。这是便携本机测试包，不是 deb/AppImage 安装验收；未验证 Windows/macOS/Linux x64、宿主 OS sandbox、发布者签名、公证或完整 APK。

工具需要安全目录句柄与 fileKey，不支持的平台 fail closed；拒绝链接与越界，不是针对恶意同用户进程、硬链接或内核的 OS 沙箱。审批批准相对路径，不冻结尚未读取的内容；停止不能撤销已完成读取或已发出的网络数据。历史/备份里的原文以后可再次发给所选服务商，分享前需自行检查敏感内容。

MCP、定时任务、工作流仍只保存配置；自动记忆召回/项目隔离、技能自动执行、子任务宿主工具循环未实现。Desktop 与 Mobile 尚未全功能等价；共库不是并发共用一个数据目录。第三方许可、分发源码义务、签名与宿主平台安装仍需单独履行。
