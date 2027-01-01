# 显式技能 / 记忆上下文 · 最终接续验收

日期：2027-01-01（Asia/Shanghai）。分支 `feat/desktop-shared-build`，基准 `4bd4bbd`。这是当前未提交工作区快照，不是新 Git commit；未推送、未操作 main、未触发远端 Actions。

**结论：共享库和桌面服务已强制重编，Linux ARM64 unpacked 包已重打。最终离线回归、源码两次真实冷启动、新包两次真实冷启动及 28 项包内输入对照全部通过。**

## 本轮完成

- 本次接续修复弹窗初始焦点及 `newChat` 迟到完成抢走预算输入框的问题；有表单 / 命令弹窗时不聚焦背后的聊天框。
- 子任务运行记录用代次拒绝陈旧 poll / reload；迟到的 start POST 不把终态改回 running。新建父会话及普通新建 / 首条发送均记录创建代次，旧 state 只补请求发出后确认创建而响应缺失的会话；后续真实删除和服务端新版本仍权威。新增父会话与草稿不会因旧快照失去入口。
- 有界验收命令使用独立 Linux subreaper 跟踪跨 session 后代；PID 在同树复用时关闭旧 pidfd、重新跟踪新身份。Linux 启动前要求 pidfd 能力，后代不回退数字 PID 信号；扫描异常继续应急回收但记失败，截止或强制结束 reaper 不得报成功。属于有界 best-effort，不保证清空恶意无限 fork 树。
- 验收阶段从开始到最终输入与包产物复核完成前均默认失败；runner 异常、输入漂移落盘为失败并保留日志。交付复查采用同一监督器，审计严格要求无超时、清理完整且无残留 / 错误。
- 仓库内新增正式 `scripts/desktop_extracted.py`，从新目录解包应用及无缓存源码，按成员字节 / 权限 / 链接核对，并使用解包源码入口回归、解包应用两次冷启动；这项结果只有单独的 `EXTRACTED-VERIFICATION.json` 才能证明，归档静态通过不代表已实跑。

- 补完上轮显式上下文功能验收：界面选择 → 服务端完整预览 → 明确确认 → revision 复核 → 同一冻结正文落盘并发给模型。默认空、不自动召回、不授予工具、不自动继承到子任务。
- 删除会话不再把旧正文、附件、已确认上下文写入新会话；恢复项目原有新草稿，没有才恢复空草稿。删除 / 重命名冻结目标 ID，不因表单、确认或请求期间切会话而误操作别的会话。
- 首条隐式创建的消息成功后，较新编辑跟随已创建会话；切走后后台迁移，不抢当前导航。失败保留输入和 pending target；已有独立目标草稿发生冲突时保留双方，后续显式续发仍沿用该会话，不能覆盖目标草稿。
- `reload` 发现会话或项目失效时统一恢复目标草稿；显式新建与发送互斥，旧新建响应不抢后续导航或重绘未保存密钥的设置页。
- 附件批次先读入局部数组，完成时核对草稿及导航代次；切会话、进入只读子会话或 A→B→A 后取消整批，不能拆批串入别的草稿。
- 真窗口揭示 HTML 解析会吞掉 `<textarea>` 开头首个 LF。表单现通过 `.value` 恢复精确原文；真实 DOM 文本与服务端预览、可见消息、回环模型请求逐字节相等。
- Android 与 Desktop 真正调用同一 `PromptContext.append`。Android 原 assembler API、片段顺序、null/空/Unicode/CRLF 和记忆开关语义保留。

## 最终实跑

证据路径均相对本目录 `explicit-context/continuation-verified-20270101/`（交付目录中为 `evidence/`）。旧 `final/`、`delivery-final/` 为上轮记录，`continuation-final-20270101/` 的后台回归中断后仍为失败，均不与本轮完整前台验收混用。各组测试有重复输入，不将下列数字简单相加成去重总数。

编译前由仓库内 `scripts/desktop_acceptance.py` 留存生产源码和测试输入指纹；强制重编后记录安装分发 JAR，逐阶段比较源码不漂移，包报告核对 JAR / app.asar / Java / Electron。`BUILD-PROVENANCE.json` 与阶段结果哈希共同绑定新构建，拒绝事后生成指纹冒充旧包来源。交付复查要求准确的 14 项名称、顺序、命令、目录、独立日志与清理状态；重复成功记录不再能凑数。

| 检查 | 结果 | 证据 |
| --- | --- | --- |
| Kotlin 共享核心 | **41 项，零失败 / 错误 / 跳过** | `kotlin-final.log`、`junit/shared-core/` |
| Desktop service | **61 项，零失败 / 错误 / 跳过** | 同上、`junit/service/` |
| Android 提示组装 / 接线 / 共库兼容 | **22 项通过**；兼容测试在两种记忆模式遍历 2187 种片段组合 | `android-shared-prompt.log` |
| Android 共享执行预算 | **26 项通过** | `android-shared-execution.log` |
| Android / 共享路由与凭据 | **72 项通过** | `android-shared-routing.log` |
| Android P1 | 49 项生产输入校验；Editor / Workflow / Artifact / DraftLifecycle 全部完成 | `android-p1-inputs.log`、`android-p1.log` |
| Node 宿主 / UI | **10 项宿主**；设置、组选取、子任务、上下文回归通过；**30 项草稿隔离、6 项焦点回归全过** | `node-ui.log` |
| 构建流程 / 共享输入 / 包反例 | **12 / 19 / 9 项通过** | `unified-workflow.log`、`shared-inputs.log`、`package-negative.log` |
| 交付反例 | **31 项通过**；另拒绝退出 0 但清理失败、超时或缺清理字段；构建来源缺失 / 漂移、复查缺项 / 重复 / 命令置换、归档篡改 / 权限 / 链接 / 路径逃逸均拒绝 | `delivery-negative.log` |
| 命令监督 / 入口反例 | **21 项通过**；同树 PID 复用、新 pidfd、无关进程存活、不同 session 后代、清理扫描异常、截止不得假绿、runner 异常与输入漂移失败落盘 | `acceptance-process.log` |
| 共库与品牌令牌门禁 | 通过 | `shared-core.log`、`theme-tokens.log` |
| 全量离线驱动 | **14/14 步骤退出码 0，清理完整且无残留 / 错误** | `regression-results.json` |
| 最终源码真实 Electron / JVM | **两次冷启动通过**，均正常关闭、进程组无残留 | `native/report.json` |
| 新包静态格式 / 架构 | 通过；Linux ARM64 应用和内置 JVM | `package/package-static.json` |
| 新包真实 Electron / 包内 JVM | **两次冷启动通过**，均正常关闭、无残留 | `package/report.json` |
| 包与当前生产输入相等 | **28 项通过**：界面 / 宿主 / 资源、全部当前 JAR、Java 逐字节相同；package.json 仅允许 builder 删去 scripts/devDependencies/build | `package-input-equality.json` |

JVM 两模块合计 **102 项**，存为 17 份新 JUnit XML。编译使用 `--offline --no-daemon --rerun-tasks :shared-core:test :service:test :service:installDist`，不是 UP-TO-DATE 冒充重新编译。最终 14 项驱动包含 Android 真实提示组装测试、监督入口与交付反例；未跑完整 APK。

## 原生场景的证据边界

- 基础设置、密钥不回显、空值保留、重启恢复、contextBridge 独立世界、renderer 无 Node、模型组路由、只读文本子任务、显式原文预览 / revision 拒绝 / 冻结可见历史等使用真实 Electron → preload IPC → JVM → 本机 HTTP mock。没有付费外部请求。
- 新增 `native_drafts.py` 对删除恢复、首条创建 / 消息等待编辑、后台迁移和同会话续发使用**响应交付门控**：请求先调用原始 `DesktopApp.request` 完成真实 IPC / JVM 操作，再延迟返回以制造确定性交错；不替换 `window.rikka`，不伪造响应。报告明确 `responseGateInstrumentation: true`、`fullyUninstrumented: false`。
- 新增场景每轮 **2 次 UI 创建 / 4 次 UI 消息**，严格检查模型、项目、会话目标和后端两个会话各两条用户历史；当前停留会话未被修改。加上原文基础两轮，本地上下文 mock 共 **6 次请求**；第二次冷启动仍为 6，没有自动重发。
- 附件原生场景使用合成 `DataTransfer File` 文本 drop，不能等同于真实系统文件选择器权限验收。文件选择 / 拖放异步跨会话、删除请求 pending 导航、目标草稿冲突由 VM 28 项测试覆盖；VM 保留真实 `A.reload/A.render`，请求和 DOM 是测试环境。
- 发现并修正验收脚本的三种错误假设：新建后仅等旧文本框存在；组合场景重启后侧栏一定在原项目；异步后台谓词可能在请求完成前结束。现在分别等待新身份和选中项、显式选项目、await 有界轮询并取满足条件的同一终态快照。没有降低断言来求绿。
- 上轮原生失败和本轮临时失败不算通过；最终报告、XML、日志退出码及哈希才是交付依据。本机后台 PRoot 命令树有过无最终标记退出，最终阶段改用有界前台命令完整重跑。
- 本轮定向独立静态复核确认上述七类已知缺口的修复与回归断言到位，未发现明确可复现的剩余阻断；它不代替真实窗口实测。PID 真实内核换代不易稳定触发，相关交错为快照 / pidfd 夹具，普通不同 session 后代清理则运行真实进程。

## 截图

以下文件相对本轮证据根目录，交付解读时从 `evidence/` 进入：
- `package/subagent-child-complete.png`：新包文本子任务终态与只读子会话。
- `package/context-full-reviewed-preview.png`：完整原文确认。
- `package/context-visible-sent-message.png`：发送后可见正文。
- `package/draft-deleted-session-restores-new-project.png`：删除后恢复原草稿。
- `package/draft-background-created-restores-pending-edit.png`：后台创建后恢复新编辑。
- `package/context-restart-visible-history.png`：冷启动仍保留可见原文历史。

## 重现

从仓库根目录：

```sh
python3 scripts/check_shared_core.py
python3 scripts/generate_desktop_tokens.py --check
python3 scripts/test_unified_build_workflow.py -v
python3 scripts/test_shared_regression_inputs.py -v
python3 -m unittest discover -s src/desktop/tests -p test_package_smoke.py -v
python3 scripts/test_shared_execution.py
python3 scripts/test_shared_group_routing.py
python3 scripts/p1-regression/run.py
# 仓库内正式入口；直接编译 Android 原始 assembler/测试和共库源。
python3 scripts/test_shared_prompt_context.py
cd src/desktop
bash ./gradlew --offline --no-daemon --rerun-tasks :shared-core:test :service:test :service:installDist
npm test
python3 tests/native_smoke.py --groups --subagents --context --output ../../docs/desktop/qa/explicit-context/reproduced-native
npm run pack -- --linux --arm64
python3 tests/package_smoke.py --unpacked dist/linux-arm64-unpacked --groups --subagents --context --output ../../docs/desktop/qa/explicit-context/reproduced-package
```

Node 22.12+、JDK 17。仅 PRoot 启动验收显式追加 `--no-sandbox`；生产配置不关闭 sandbox/contextIsolation/CSP。普通 x64 宿主必须原生重构为相应架构。

## 交付与下一步

- 本轮交付目标为项目 `deliveries/explicit-context-extracted-20270101/`；是否生成并通过以实际 `DELIVERY.json`、校验结果为准。旧 `deliveries/explicit-context-20270101/` 未覆盖，不含本轮焦点 / 状态 / 监督修复。不是 deb/AppImage 安装程序，也不是 Git commit。
- **仅验证 Android 上 Ubuntu 24.04 / aarch64 PRoot / Xvfb / 显式 no-sandbox。**不声称验证 OS sandbox、Windows、macOS、Linux x64、签名、公证或安装。
- 技能和记忆现在可显式附加原文；**不是自动执行技能或自动记忆召回**，原文进入历史和备份后会在后续轮重发。记忆尚无项目隔离 / 后台读写。
- 文本子任务不具宿主工具循环；MCP、定时任务、工作流仍为配置存储。桌面与 mobile 尚未全功能等价。下一条功能线应先设计受控工具 / 审批 / 执行边界，不将现有配置冒充执行能力。
- 下一会话先读取本记录、`CONTINUATION.md`、`DELIVERY.json` 和生产源码状态；无须再次追查本轮已完成验收。
