# 模型组共享路由 · 接续验收

日期：2027-01-01（Asia/Shanghai）。仓库 `RikkaMinis-Ubuntu`，分支 `feat/desktop-shared-build`，基准 HEAD `4bd4bbd` + 保留的本地未提交变更。本轮接续上轮最后修正后的重新编译、回归与新包验收；没有提交、推送、触发远端 Actions 或修改 `main`。

## 结论

**本轮最新源码的模型组路由与本机 Linux ARM64 unpacked 包验收通过。** 双端调用同一个 `src/shared/core/GroupRouting` 组选取 / 回退排序核心，不是各复制一份。仍未达到移动端全功能等价；不把本地测试扩大为完整 APK、三平台安装器或 OS sandbox 验证。

## 本轮落实与修复

1. 合入此前未落进仓库的服务 / 备份集成测试，补齐接纳推进、400/409 不推进、内部回退不推进、重启重置、成员筛选、同名提供商、协议完成标记、正文后不切换、停止持久化、逐 attempt usage、组 thinking 等；另补低成本策略 / 三处模型目标、本地事件大小限制不触发回退。
2. `renderer/app.js`：先解析完整身份，再判断可用性；停用 / 非文本完整引用不能变成另一提供商的同名裸模型。保留 `group:` 前缀，不存在的组不降级成裸模型。已用新增 Node 断言先复现、再验证修复。
3. `WorkspaceTransfer.kt`：源内唯一裸模型名导入目标已有同名模型时，按源提供商映射到新完整身份。成员、成本键、会话 / 消息 / 请求 / 用量引用一致。源内歧义仍原子拒绝，已有未知 / 已删引用兼容语义保留。
4. 最终独立复核发现合法裸名 / 完整名别名回导会撞成重复成员。本轮新增测试先复现导入 400，再修复：先验证源组，再按成员顺序合并等价身份，严格保留首个成员的有效成本（包括未设置成本），不按 JSON map 最后一个键覆盖。返回 `group-aliases-collapsed` / `costPolicy:first-member` 警告，设置页明确提示；真实 IPC + 设置导入界面已验证。
5. Android `GroupRouter` / `ChatViewModel`：修复 key0 失效误排仍有健康 key1 的成员；传实际凭证数，fallback / 预热用相同可用性检查。端点 5xx 使用独立健康记录，不覆盖 key0，也不能靠换 key 绕过熔断。切换前捕获失败凭证序号，避免把旧成员失败记到新成员的索引。更正旧测试手写 `e#0` 为实际 `routeId(e,0)`。
6. 保留上轮取消终态锁修复：终态、可见正文和最终持久化共用 Store 生命周期锁；停止不再打断最终保存。组默认 thinking 的 UI / 请求链和全局继承已重新验证。

## 最新实跑结果

证据目录：[model-groups-final/](model-groups-final/)。所有模型调用使用本地 HTTP mock，无付费推理 / 外部模型请求。

| 验证 | 结果 | 证据 |
| --- | --- | --- |
| Gradle 强制重编 + shared-core / service | **34 tests，0 failure / error / skipped**；installDist 成功 | `gradle-final.txt`、`jvm-results.json`、`jvm-xml/` |
| shared-core 构成 | Core 3 + GroupRouting 6 + StreamCompletion 2 | 同上 |
| Desktop service 构成 | Service 3 + Backup 5 + GroupRoutingService 8 + GroupBackup 7 | 同上 |
| Android 适配器 + 共享排序 | **72 tests 通过**，含新增 8 个注入 clock 的多凭证反例 | `routing.txt` |
| Android P1 生产方法 | Editor / Workflow / Artifact / DraftLifecycle 四组完成（生命周期含 7 组） | `p1.txt` |
| Android 预构建 | scan 6/6、下载工具 22 tests 通过；翻译缺失是原有警告 | `mobile-prebuild-final.txt` |
| 构建入口 / 共享输入 / 包门禁 | 9 + 6 + 9 离线用例通过；源码 / 品牌令牌单一来源通过 | `offline.txt` |
| Node 22.24.0 | host 9 + settings + group-picker 通过（含别名提示） | `node.txt` |
| 裸名导入身份反例 | 最终分发导入成功、member/default/cost 全部限定到源映射后的提供商 | `import-identity.json` |
| 别名导入反例 | 修前 1 test / 1 failure，实际 400 原因是规范化重复；修后纳入全量通过 | `alias-before.txt`、`alias-reproduction.xml`、最终 GroupBackup XML |
| 原生源码窗口 | 真实 Electron → preload → JVM，**2 次冷启动通过**，正常关闭无残留 | `native/report.json` |
| 最新包 | 重建 Linux ARM64 unpacked；全部 6 个 JAR 与当前 installDist 哈希一致 | `package-build-final.txt`、`package-native/package-static.json`、`build-evidence.json` |
| 包原生窗口 | 使用包内 Java，**2 次冷启动通过**，正常关闭无残留 | `package-native/report.json` |
| 三参考界面 | 3200×2000；排除已批准图标矩形后，各自 **0 像素差异**；4 种桌面视口与真实本地服务交互通过 | `visual.txt`、`visual-report.json` |

### 原生模型组场景

源码与最新包均验证：

- 从设置页创建有序组、组默认 thinking 与通用默认目标；通过真实 preload，不替换 bridge。
- 两轮 alpha → beta 轮询；保留会话 `group:id`；显示实际命中和 attempt。
- alpha HTTP 503 → beta 成功；正文后协议错误只保留当前模型，不启动后续服务商。
- 组 thinking UI 修改只改组、不改全局；真实 mock 收到 `reasoning_effort:medium`。
- 正文输出后点击停止，单 attempt、无回退，第二次冷启动仍为 stopped 且无假 running。
- 不存在的显式组选取拒发，不新增消息、不发送 upstream。
- 设置页原生备份导入正确合并别名并显示首成员成本提示。
- 密钥写入后不回显；空值保存不清除；hash 导航后 IPC 保持；renderer 无 Node globals。

截图：

- [真实包回退结果](model-groups-final/package-native/group-fallback.png)
- [真实包停止结果](model-groups-final/package-native/group-cancel.png)
- [真实包别名导入提示](model-groups-final/package-native/group-import-alias-warning.png)

## 运行环境与异常记录

Ubuntu 24.04 aarch64 / Android PRoot，JDK 17、Node 22.24.0、Electron 45.8.3、electron-builder 26.18.0、Xvfb。验收显式使用 `--no-sandbox`；生产仍保持隔离配置，**不声称 OS sandbox 已验证**。

- 初次后台 Gradle 作业日志中途停止且无成功标记，未计为通过。随后前台强制重编和最终全量均有 `BUILD SUCCESSFUL`、子命令 `GRADLE_EXIT=0`，并独立核对新 XML。
- PRoot 在部分成功 shell 退出时外层返回 `-1` 并附 talloc 报告；以子命令退出码、成功标记、最新 XML / JSON 交叉确认，而非仅凭外层状态或旧日志。
- 新增原生导入脚本曾把自定义 form 当原生 `<dialog open>` 等待，导致验收超时。已改为等待确认表单标题；最终源码与包均完整重跑通过。没有放宽产品断言或假设旧包能代表最终源码。
- `gradle-initial.txt` / `alias-before.txt` 等保留为失败 / 复现证据，不是最终验收。

## 可复现命令

仓库根目录：

```bash
python3 scripts/test_shared_group_routing.py
python3 scripts/p1-regression/run.py
python3 scripts/test_unified_build_workflow.py -v
python3 scripts/test_shared_regression_inputs.py -v
python3 -m unittest discover -s src/desktop/tests -p 'test_package_smoke.py' -v
python3 scripts/check_shared_core.py
python3 scripts/generate_desktop_tokens.py --check
```

匹配 Linux 架构的 JDK 17 / Node 22.12+，从 `src/desktop`：

```bash
bash ./gradlew --no-daemon --rerun-tasks :shared-core:test :service:test :service:installDist
npm test
python3 tests/native_smoke.py --groups --output ../../docs/desktop/qa/model-groups-final/native
npm run pack -- --linux --arm64
python3 tests/package_smoke.py --unpacked dist/linux-arm64-unpacked --groups \
  --output ../../docs/desktop/qa/model-groups-final/package-native
```

本机依赖均已有缓存，因此 Gradle 使用 `--offline`；干净宿主先正常解析依赖。仅 PRoot / 无沙箱验收环境显式追加 `--no-sandbox`。x64 Linux 应改 `--x64` 与对应 unpacked 目录。

## 未验证与下一步

- **未构建完整 Android APK，未进行设备真实多凭证请求验证。** 72 项回归编译真实共享算法和 Android router，模型元数据为最小 fixture，不编译完整 ChatViewModel；实际 VM 接线已静态核对，P1 不能替代完整 APK / 多进程验证。
- 未推送、未运行远端 Windows x64 / Linux x64 / macOS ARM64 Actions 矩阵；未构建 / 安装 `.deb`、AppImage、NSIS 或 DMG，也未发布者签名 / 公证。本机是 unpacked 包验收。
- Desktop 不含移动端多 key 轮换、同凭据退避、健康熔断；本轮只复用组选取 / 回退排序。子智能体 / MCP / 技能 / 定时任务 / 工作流执行与自动记忆召回仍待按平台接口迁移。
- 下一工作项应从真实执行器抽象和对应测试推进，不再重复本轮已关闭的包平台 / 模型身份 / 取消落盘问题。任何新提交推送前保留并审查当前多轮未提交变更，不得 `reset --hard` 覆盖。
