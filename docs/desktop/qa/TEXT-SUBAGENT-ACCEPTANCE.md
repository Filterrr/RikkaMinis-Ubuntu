# 显式文本子任务 · 最终接续验收

日期：2027-01-01（Asia/Shanghai）。仓库分支 `feat/desktop-shared-build`，原始基准 `4bd4bbd`；本记录覆盖该基准后的本地未提交工作区。**最终生产源码已强制重编译，Linux ARM64 unpacked 包已重新制作并完成真实 Electron/JVM 验收。未提交、未推送、未操作 main 或触发远端 Actions。**

## 本次补齐了什么

- 上轮已落地显式文本子任务，本轮完成最终版本回归、源码真实窗口复测、新包重打与包内 JVM 复测，不沿用 06:18 的旧包。
- 独立复核发现普通 Provider PATCH 仍先写密钥、再写端点/协议。以**本机两个合成端点、合成密钥**注入 `credentials.json` 替换失败，实测旧版 PATCH 返回 500 后，旧端点拿到替换密钥。
- Provider 普通 POST/PATCH/DELETE 现与导入共用 `Store.transaction` 原子日志：提交前失败回滚，提交后镜像失败保留完整版本。导入已有外层事务，Provider helper 不再额外嵌套事务。
- 后续复核进一步发现镜像故障未解除时重启失败。先添加两个持续故障用例，修复前均失败；修复 `Store.save()`：完整日志重写成功后，镜像写入是可重试步骤，故障持续存在仍可恢复一致版本并继续写入日志。
- 模型组与子任务原生验收改为独立服务商 fixture、恢复临时设置、显式选择各自历史会话。组合 `--groups --subagents` 不再依赖恰好选中最近某个会话；断言没有删减为假通过。失败报告仅附文件/行号/函数，不输出局部变量或请求体。
- README、共享库说明、实现契约更新为真实执行能力，不再把文本子任务写成“仅能保存配置”。

## 当前能力边界

显式启动独立文本任务，角色/单次模型和思考强度可覆盖，支持同一模型组路由；独立只读子会话展示流式正文、实际模型、尝试记录与用量。`requestId` 幂等、防双击，最多并发 4 个，无隐藏队列；用户停止、预算超时、进程中断分开记录并保留已输出正文。父子关系、运行记录、用量参与备份映射，活动任务导入/重启后中断留档，不自动重发。

Android 与 Desktop 真实路径调用同一 `src/shared/core` 中的 `SubagentBudgetClock`、`SubagentRoleLimits` 和 `GroupRouting`，不是复制两套实现。子任务不继承父历史、附件、全局 Soul，不授予文件、命令或 MCP 工具，不自动唤醒父模型；这些边界在界面与服务端均有检查。

## 最终实跑结果

所有下列路径均相对于本目录。

| 验证项 | 结果 | 证据 |
| --- | --- | --- |
| 最终共享 Kotlin core | **37 项，零失败/错误/跳过** | `text-subagents/final/kotlin-final.log`、`text-subagents/final/junit/shared-core/` |
| 最终 Desktop service | **49 项，零失败/错误/跳过**，含 7 项 Provider 事务故障测试 | 同上、`text-subagents/final/junit/service/` |
| Android 原预算与执行接线 | **26 项通过**，直接编译原移动端测试与共享实现 | `text-subagents/final/android-shared-execution.log` |
| Android/共享模型组与凭据路由 | **72 项通过**（含共享排序测试，不与上表合并去重计数） | `text-subagents/final/android-shared-routing.log` |
| Android P1 | 49 项生产输入校验；Editor / Workflow / Artifact / DraftLifecycle 四个 main 全部完成 | `text-subagents/final/android-p1-sources.log`、`android-p1.log` |
| 离线构建/输入/包格式反例 | **9 + 12 + 9 项通过** | `unified-workflow.log`、`shared-source-inputs.log`、`package-negative-tests.log`（均在 `text-subagents/final/`） |
| 唯一共享源与主题令牌 | 通过 | `text-subagents/final/shared-core-check.log`、`theme-tokens.log` |
| Node 22 宿主与 UI | **9 项宿主测试**及设置、模型组选择、子任务交互三个回归脚本均通过 | `text-subagents/final/node-host-settings-ui.log` |
| 最终源码真实窗口 | 两次冷启动通过，均正常关闭无残留 | `text-subagents/final/native/report.json` |
| 新制作 Linux ARM64 包 | `electron-builder --dir` 成功，静态布局/平台/架构检查通过 | `text-subagents/final/package-build.log`、`package/package-static.json` |
| 新包真实窗口 | 两次冷启动通过，确认使用**包内 Java**，均正常关闭无残留 | `text-subagents/final/package/report.json` |
| 新包与最终输入一致 | 28 项比较通过：生产代码/资源、6 个 JAR、Java 均逐字节一致；package.json 仅允许构建器移除三个构建期字段 | `text-subagents/final/package-input-equality.json` |
| 全回归驱动 | 12/12 步骤退出码为 0；源码 1/1，新包 3/3 | `regression-results.json`、`native-results.json`、`package-results.json`（均在 `text-subagents/final/`） |

JVM 两模块共 **86 项**；Android 两个独立入口另记，避免与共享测试重复相加。最终编译命令为 `--offline --no-daemon --rerun-tasks :shared-core:test :service:test :service:installDist`；`kotlin-final.log` 有完整 `BUILD SUCCESSFUL` 与子命令退出码 0。

本机 PRoot 曾令后台命令树无最终标记中断，未据此认定成功；后以同一驱动前台完整重跑，取最终日志、最新 XML 和退出码为准。相应驱动仅是本地留证工具，不修改生产构建参数。

## 凭据与恢复反例

- `text-subagents/final/provider-failure-before.json`：合成镜像故障下 PATCH **500**；连接测试命中旧端点，`replacementCredentialReachedOriginalEndpoint: true`。这是修复前反例，`passed` 仅表示成功复现漏洞。
- `text-subagents/final/provider-failure-after.json`：同一故障下 PATCH **200**，完整新版本已提交日志；仅替换端点收到替换合成密钥，旧端点零请求；`replacementCredentialReachedOriginalEndpoint: false`。
- `text-subagents/final/provider-restart-before.log`：新增的两个持续镜像故障重启测试，修复前 **2/2 失败**。
- 最终 `ProviderTransactionTest` **7/7 通过**：日志提交失败下新增/编辑/删除回滚；密钥镜像、工作区镜像失败时一致恢复；显式清密钥与删除不会恢复旧凭据；**镜像仍被目录占位时就重开 Store 和真实 HTTP 服务**，连接只用新端点/新密钥，后续设置可写入日志并再次恢复。

上述恢复测试在原服务正常关闭前重建 Store，并保留故障/旧新镜像组合，覆盖进程重启的加载分支；没有做真实机器断电或文件系统掉电实验，不将原子 rename 等同于 fsync/断电持久性保证。测试与报告没有真实 API 密钥，没有调用外部付费模型。

## 原生窗口断言与截图

源码、新包均在同一轮组合执行：设置 hash 导航后 IPC、contextBridge 独立上下文、renderer 无 Node 全局、保存后密钥输入为空、空密钥保存不清除、状态/导出/DOM 无合成密钥、持久化；模型组轮询/回退、输出后不回退、停止保留、组思考强度、无效目标拦截、导入别名成本提示；文本角色编辑、显式任务、隔离请求、只读子会话、停止/超时、设置未保存密钥输入不被轮询覆盖、重启历史。

每次先验证窗口正常关闭、进程组没有剩余，再做失败兜底清理；不是靠强杀达成通过。包内 Java 由 `/proc/<pid>/exe` 取证。截图均为真实生产窗口，非视觉 fixture。

- [最终包：完成的只读子会话](text-subagents/final/package/subagent-child-complete.png)
- [最终包：停止后的部分输出](text-subagents/final/package/subagent-child-stopped.png)
- [最终包：父会话任务历史](text-subagents/final/package/subagent-parent-task-history.png)
- [最终包：冷启动后的任务历史](text-subagents/final/package/subagent-restart-history.png)

## 可复现命令

仓库根目录，JDK 17、Node 22.12+：

```sh
python3 scripts/check_shared_core.py
python3 scripts/generate_desktop_tokens.py --check
python3 scripts/test_unified_build_workflow.py -v
python3 scripts/test_shared_regression_inputs.py -v
python3 -m unittest discover -s src/desktop/tests -p 'test_package_smoke.py' -v
python3 scripts/test_shared_execution.py
python3 scripts/test_shared_group_routing.py
python3 scripts/p1-regression/run.py
cd src/desktop
bash ./gradlew --no-daemon --rerun-tasks :shared-core:test :service:test :service:installDist
npm test
python3 tests/native_smoke.py --groups --subagents --output ../../docs/desktop/qa/text-subagents/reproduced-native
npm run pack -- --linux --arm64
python3 tests/package_smoke.py --unpacked dist/linux-arm64-unpacked --groups --subagents --output ../../docs/desktop/qa/text-subagents/reproduced-package
```

普通 x64 Linux 改成 `--x64` 和 `dist/linux-unpacked`，必须在匹配宿主重新构建。仅 PRoot 验收显式追加 `--no-sandbox`；生产配置仍保留 sandbox/contextIsolation/CSP，没有全局关闭沙箱。

## 交付与未验证范围

- 项目根 `deliveries/text-subagents-20270101/` 保存便携测试归档、对应工作区源码快照、验收摘要和 `SHA256SUMS`；构建目录 `src/desktop/dist/linux-arm64-unpacked/` 为本轮新产物。便携归档不是安装程序，源码快照不是 Git commit。
- 当前只验证 **Android 上 Ubuntu 24.04 / aarch64 PRoot + Xvfb + 显式 no-sandbox**。`preloadSandboxed: null`，不宣称 OS sandbox 通过。
- 没有 `.deb`/AppImage/NSIS/DMG 安装测试，没有发布者签名或公证。只给内容哈希，不等同发布者身份认证。
- 未跑远端 Windows x64 / Linux x64 / macOS ARM64 原生矩阵，也未构建完整 APK；移动端 JVM/P1 通过不等于 APK、签名、安装通过。
- MCP、技能、定时任务、工作流仍仅配置；自主工具循环、自动唤醒父模型、自动记忆召回未完成，不宣称双端全功能等价。
