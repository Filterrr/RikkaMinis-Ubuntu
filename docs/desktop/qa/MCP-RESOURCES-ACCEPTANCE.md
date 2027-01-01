# MCP 资源 · 冻结构建与新包验收

日期：2027-01-01。分支 `feat/desktop-shared-build`，源码基准 `f69814e`。本轮修改未提交、未推送、未触发远端 Actions；`main` 未改。上轮三平台 CI 仅属于旧提交，不替本轮背书。

## 当前结论

**本轮修复后的冻结四阶段和归档前独立再复查全部通过。** 唯一最终构建证据为 `mcp-resources/final-fixed-20270101/`。初次 `mcp-resources/final-20270101/` 在 Kotlin 阶段中断，保留 `passed=false`，不是交付来源。新交付目标是项目 `deliveries/mcp-resources-20270101/`；只有实际存在且标准库 verifier 通过才算创建完成。

独立解包是之后单独的验收步骤，不由本段暗示已执行。必须查看项目 `continuation-evidence/mcp-resources-extracted-20270101/EXTRACTED-VERIFICATION.json`：`passed=true`、9 步完整、源码无原工程构建和依赖目录、包内两次冷启动与清理全部通过，才算闭环。不可变归档不事后回写文档；归档之后的准确状态看仓库 [CONTINUATION.md](../CONTINUATION.md) 与项目闭环报告。

## 已实现的能力

- 同一 `src/shared/core` 承载 MCP 资源工具定义、严格参数、资源 URI 和 UTF-8 边界；Desktop 只适配 HTTP/JSON-RPC、Store 生命周期与逐次审批。不复制另一套 Mobile/Desktop 业务规则，也不声称 Android MCP 执行器已替换为此适配器。
- 仅无认证 Streamable HTTP 的 `resources/list` / `resources/read`。配置保存、加载、预览和范围确认不联网；每次发送显式选择并二次确认固定 endpoint；每个模型调用另行审批完整身份与参数。
- 只向模型声明已选服务 ID；配置 revision 在 admission、审批和每次 HTTP 提交复查。最多 4 服务、4 响应轮、8 调用；先校验整批再创建审批。
- 单次已批准调用共享 15 秒截止；每跳请求/响应 256 KiB、有界严格 JSON/SSE、无重定向/宿主代理继承；列表首屏 100 项、读取总文本 64 KiB。停止取消活动 future/网络/订阅且阻止后续提交，但不能撤回已发请求或保证远端无副作用。
- 历史保留原始首 LF、CRLF、Unicode、HTML 字面文本及不透明工具数据；导入清端点/运行绑定、重建审批身份、打断活动历史并停用恢复的 MCP 配置，不恢复草稿 refs 或权限。

准确边界见 [MCP-RESOURCES.md](../MCP-RESOURCES.md)。

## 独立复核发现并修复

1. **设置页备份数据损坏**：服务端已正确保留工具参数/结果，renderer 二次递归过滤又删业务键。仅对精确 `state.sessions[i].messages[j].toolInvocations/toolTranscript` 路径视为不透明已验证数据；其他配置与伪同名路径仍清理。新增修前失败/修后成功下载处理回归，并明确分享工具原文需检查敏感内容。
2. **审批终态不刷新输入区**：审批后的 GET 已完成时，原先只刷新消息，残留停止按钮。现在立即同步 composer/header/workspace，保留草稿与焦点边界。
3. **停止后迟到响应复活运行状态**：按 assistant 消息 ID 识别轮次，防止同轮终态倒退或旧轮快照删除新消息。poll、审批 GET、reload 共用保护；同会话下一次真实发送仍可正常开始/完成。
4. **MCP 验收假绿**：旧夹具只在 hasTools 为真时验证 schema，缺失全部工具定义也能跳过。现在按任务强制严格布尔、恰好两工具、精确已选 server enum；原生合成模型在发出调用之前就检查，请求无工具时定义也必须为空。新增缺失/false/类型伪造/重复定义/同错枚举等反例。

原始复核、红绿日志和修复增量保存在项目 `continuation-work/mcp-close-20270101/`；离线复核不替代真实窗口验收。

## 实际验证

| 项目 | 实际结果 |
| --- | --- |
| 强制源码重编 | `--offline --no-daemon --rerun-tasks :shared-core:test :service:test :service:installDist` |
| JVM | shared-core **87** + service **139** = **226**；25 份新 JUnit XML，失败/错误/跳过 0 |
| 冻结回归 | **15/15**：共库、令牌、workflow、输入清单、包/交付反例、监督器、Node、Android 共库/P1 等 |
| Node MCP UI | **121/121**；工具 UI 73、HTML5 原文 28、草稿 30、焦点 6、host 12，其他聚合脚本 PASS |
| 交付负例 / 监督器 | **41 / 21** 通过 |
| 源码真实窗口 | Electron **2 次冷启动**，模型组/文本子任务/显式上下文/文件工具/MCP 五线同跑 |
| 全新包真实窗口 | 包内 Electron + Java **2 次冷启动**，同五线同跑 |
| MCP 网络证据 | 每种模式 **10 次本地合成模型请求、7 次 MCP 请求**；两枚举绑定 selectedServerId；拒绝 0 请求；初始化中停止后无后续请求 |
| 包输入一致性 | **28 项** + 全 runtime **75 成员**内容和链接一致，允许的 0644/0755 归一化逐项记录 |
| 来源绑定 | 编译前冻结 **61** 项生产输入及验收输入，阶段前后均一致；新 JAR/app.asar/Java/Electron 哈希关联 |
| 命令清理 | 所有步骤 exitCode=0、timedOut=false、cleanupComplete=true、remainingPIDs=[]、cleanupErrors=[]、无清理超时 |
| 归档前再复查 | 项目 `continuation-evidence/mcp-resources-delivery-recheck-20270101/`，**15/15** |

MCP 原生覆盖：默认关闭、保存预览零网络、MCP-only 无本地目录、端点逐次审批、列表/读取原生往返、拒绝零 MCP 请求、原文 HTML 安全、初始化中停止、普通后续对话不复权、可携历史清端点、冷启不恢复待办权限。截图是辅助，原文由 Chromium text_content 精确比较，不靠 OCR 猜测。

来源：[BUILD-PROVENANCE](mcp-resources/final-fixed-20270101/BUILD-PROVENANCE.json) · [原生报告](mcp-resources/final-fixed-20270101/native/report.json) · [包报告](mcp-resources/final-fixed-20270101/package/report.json) · [输入一致性](mcp-resources/final-fixed-20270101/package-input-equality.json)。

## 复现

Node >=22.12 / JDK 17 / Python Playwright / Xvfb；本地离线缓存须事先具备。每轮使用全新输出目录，阶段之间禁止改生产或验收源码。

```sh
python3 scripts/desktop_acceptance.py kotlin --no-sandbox --output docs/desktop/qa/mcp-resources/reproduced-new
python3 scripts/desktop_acceptance.py regression --no-sandbox --output docs/desktop/qa/mcp-resources/reproduced-new
python3 scripts/desktop_acceptance.py native --no-sandbox --output docs/desktop/qa/mcp-resources/reproduced-new
python3 scripts/desktop_acceptance.py package --no-sandbox --output docs/desktop/qa/mcp-resources/reproduced-new
python3 scripts/desktop_delivery.py audit --evidence docs/desktop/qa/mcp-resources/reproduced-new --unpacked src/desktop/dist/linux-arm64-unpacked
python3 scripts/desktop_delivery.py verify ../deliveries/mcp-resources-20270101
python3 scripts/desktop_extracted.py --delivery ../deliveries/mcp-resources-20270101 --output ../continuation-evidence/mcp-resources-extracted-reproduced-new
```

## 不声称已完成的部分

仅 **Ubuntu 24.04 / Linux ARM64 / Android PRoot / Xvfb / 显式 no-sandbox**。不是 deb/AppImage 安装验收、OS sandbox、外部真实 TLS、Windows/macOS/Linux x64 真机、完整 APK、签名/公证或发布者认证。早先三平台 CI 是旧提交结果。共享库不等于同时写同一数据目录。

认证/OAuth、stdio、任意远端 tools/call、写权限、工作流/定时执行、子任务工具循环、自动记忆召回/项目作用域、技能自动执行仍未完成。Mobile/Desktop 未全功能等价。第三方许可证和源码分发义务、签名与宿主安装仍需单独履行。
