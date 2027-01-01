# Desktop 接续入口 · 受控只读工具交付

## 最新里程碑（覆盖下方旧交接结论）

日期：2027-01-01。分支 `feat/desktop-shared-build`、基准 `4bd4bbd`；仍未 commit/push、未触发远端 Actions、未动 main。

- 最新验收说明：[受控只读工具最终验收](qa/CONTROLLED-TOOLS-ACCEPTANCE.md)；准确权限边界：[CONTROLLED-TOOLS.md](CONTROLLED-TOOLS.md)。下方显式上下文段落只是旧里程碑，不能再把“没有宿主工具循环”当最新状态。
- 新能力：每次发送确认开启只读工具、每次 `file_list/file_read` 单独审批、安全目录句柄访问、三协议原生回合、可见持久化历史、严格备份恢复不复权。规则在 shared-core 单一来源，Desktop 平台适配执行。
- 本次补齐：ToolHistory 与保真备份；按 revision 消费单次 opt-in；Anthropic 孤立工具增量禁止 fallback；原文首 LF/CRLF 无零宽前缀；生成/历史共用 UTF-16 文本和不透明签名限额。
- 冻结后四阶段已全部通过：shared-core **77** + service **108** = **185**，22 XML，零失败/错误/跳过；**15** 道回归；工具 UI **73**、HTML5 原文 **28**（锁定 parse5，统一 npm 门禁）、交付反例 **35**、监督器 **21**。真实源码版 **2** 次、全新包 **2** 次冷启动，四功能线同跑；原生清理无残留。
- 唯一当前来源证据：`docs/desktop/qa/controlled-tools/final-20270101/BUILD-PROVENANCE.json`；编译前冻结生产和验收源码，再强制重编，不为旧 JAR 事后补证。包内 28 项输入与 runtime 75 成员匹配，模式归一化明确记录。此前 controlled-tools preflight 目录不是最终交付依据。
- 最新交付目标：项目 `deliveries/controlled-tools-20270101/`；以 `DELIVERY.json`、`SHA256SUMS` 与 verifier 实际结果为准。旧 `explicit-context-extracted-20270101` 等交付不覆盖。
- 独立归档解包已完成：项目 `continuation-evidence/controlled-tools-extracted-final-20270101/EXTRACTED-VERIFICATION.json` **passed=true、9/9**；归档独立核对 155 程序成员、2521 源码成员，全部日志哈希与监督清理通过。解包程序另 **2 次**真实冷启动四功能线通过，无残留。源码自身无 `.git`、node_modules、service/build；旁路 verification-node-deps 从宿主 npm cache 真正离线 ci，不借原 node_modules。
- 注意目录名：早先 `continuation-evidence/controlled-tools-extracted-20270101/` 是宿主 npm 缓存缺 yocto-queue 的失败记录，保留、不算通过。之后单独联网补齐宿主缓存，再换上述全新目录完整离线重跑；未改生产源码/测试/包、未放宽离线门禁。不可变交付内文档仍保留归档时的条件说明和旧目标路径，最新实际结果以本入口及项目 `continuation-evidence/CONTROLLED-TOOLS-CLOSED-20270101.md` 为准；不回写归档。
- 当前 MCP / 定时任务 / 工作流仍只保存配置；自动记忆召回/项目隔离、技能自动执行、子任务工具循环仍未做，Mobile/Desktop 尚未全功能等价。下一功能线可在现有逐次审批/停止/备份边界上接只读 MCP 执行器，再扩展写权限；先定义传输、能力与授权，别复制业务规则或直接开放宿主命令。
- 只验证 Linux ARM64 / Ubuntu 24.04 Android PRoot / Xvfb / 显式 no-sandbox；不是安装程序、跨平台或 OS sandbox 通过。完整 APK、签名、公证、三平台真机和分发许可义务仍需另外验证。

```sh
python3 scripts/desktop_delivery.py verify ../deliveries/controlled-tools-20270101
python3 scripts/desktop_delivery.py audit --evidence docs/desktop/qa/controlled-tools/final-20270101 --unpacked src/desktop/dist/linux-arm64-unpacked
# 必须全新输出目录；不覆盖原结果。
python3 scripts/desktop_extracted.py --delivery ../deliveries/controlled-tools-20270101 --output ../continuation-evidence/controlled-tools-extracted-reproduced
```

---

# 历史里程碑 · 显式上下文交付（以下不是最新工具状态）

日期：2027-01-01。仓库分支 `feat/desktop-shared-build`，基准 `4bd4bbd`，本地未提交工作区；未 push、未触发远端 Actions、未动 main。

## 先看这里，不要再从聊天里猜进度

1. [显式上下文最终验收](qa/EXPLICIT-CONTEXT-ACCEPTANCE.md)：本轮编译前指纹冻结、真实 JVM 重编、新包、源码及包各两次冷启动的准确边界。
2. 项目目录 `deliveries/explicit-context-extracted-20270101/README.md`、`DELIVERY.json`、`SHA256SUMS`：本轮交付入口。以文件实际存在且校验通过为准，不能把文档路径当作已生成产物。
3. `scripts/desktop_delivery.py verify <交付目录>`：只需 Python 标准库，核对外层所有文件、归档成员原始字节 / 权限 / 符号链接、日志哈希、JUnit 计数和本轮复查记录。不解包、不联网、不运行模型，也不证明发布者身份。
4. 项目 `continuation-evidence/explicit-context-final-extracted-20270101/EXTRACTED-VERIFICATION.json`：单独的独立解包验收结果；须 `passed=true` 且 8 步完整。归档元数据不暗示这一项已执行。解包过程不向不可变交付目录内写额外文件。

`deliveries/explicit-context-20270101/` 和 `text-subagents-20270101/` 都是旧快照，未覆盖；不含本轮焦点 / 陈旧状态 / 监督器补强。

## 当前功能基线

- Mobile / Desktop 共享 `src/shared/core`：模型定义、ThinkingLevel、品牌令牌、组排序、单调预算时钟、角色上限和 `PromptContext`。两端是同一份库，不是共用一个正在写入的数据目录。
- Desktop 已有真实服务商 / 模型管理、三协议流式聊天、会话持久化、模型组路由、只读文本子任务、文件 / 显式命令控制台、事务备份，以及显式技能 / 记忆原文预览确认。
- 本轮交付不新增宿主工具循环。MCP、定时任务、工作流仍是配置；自动记忆召回 / 项目隔离、技能自动执行、自动唤醒父模型均未实现。
- 草稿隔离、首条建会话期间编辑 / 后台迁移、附件异步读取、预览首个 LF 原样保留已修。不要因测试文件仍含旧 bug 的反例就判断尚未修复。

## 本次归档收尾变更

- 将仓库外的 Android 提示兼容入口收回 `scripts/test_shared_prompt_context.py`；源码解包后从任意工作目录可定位真实 Android assembler 与共享核心；统一构建会执行它。
- 增加标准库交付工具与反例：归档读取不能只看字节数，必须匹配每个文件的 SHA-256、权限与链接；拒绝重复成员、越界路径、特权位、源码漂移和未通过的日志。
- 独立复核指出“当前源码指纹不能证明旧 JAR 来源”和“十条重复成功日志可凑数”，均已修。新增 `desktop_acceptance.py` 先冻结生产 / 验收源码，再 `--rerun-tasks` 重编；记录新 JAR，重新打包并连接包内 JAR、app.asar、Java、Electron 哈希。源码版和新包本轮各两次真实冷启动通过。
- 本次接续另补：同步表单焦点、异步 `newChat` 不抢弹窗预算；子任务 GET / POST 双向陈旧响应不使终态倒退；旧 reload 不丢新建父会话及草稿，真实后续删除仍权威。
- 监督器修复同树 PID 重用，Linux 要求 pidfd 且不回退数字 PID 信号；异常继续应急清理，截止和强制退出不报绿。入口 runner 异常 / 输入漂移失败落盘，交付审计要求清理状态完整。属于有界 best-effort，不声称敌意无限 fork 树也能全清。
- 共享核心 41、Desktop service 61，合计 102 项，17 份新生成 JUnit XML，零失败 / 错误 / 跳过。14 项离线驱动全部通过；交付反例 31、监督 / 入口 21、草稿隔离 30、焦点 6、构建契约 12。规定步骤身份 / 命令 / 顺序 / cwd / 日志与清理状态精确校验，不能重复凑数。
- 新一轮原 28 项包输入一致，并额外核对运行时全部 75 个成员。electron-builder 对普通复制文件可能由 0600 / 0400 → 0644、0711 → 0755；内容和链接仍必须相同，执行状态不可改变；每处权限归一化列入 `AUDIT.json`，不虚称权限完全相等。
- 最新完整证据为 `docs/desktop/qa/explicit-context/continuation-verified-20270101/`，含 `BUILD-PROVENANCE.json`。旧 `final/`、`delivery-final/` 只作历史；`continuation-final-20270101/` 后台回归中断、保留失败报告，不算通过。本轮改以前台有界命令从强制重编起完整重跑。交付 `evidence/` 来自这一新构建，`delivery-checks/` 为独立 14 项再复查。定向独立静态复核确认七类已知缺口已修，不将它当作独立 GUI 实跑。

## 复查与复现

仓库根目录，Node 22.12+、JDK 17；离线 Java 回归要求已有 wrapper / 编译依赖缓存。新环境需先按 `src/desktop/README.md` 获取依赖，交付不包含 node_modules、SDK 或 Gradle 缓存。

```sh
python3 -m unittest discover -s tests -p 'test_desktop_delivery.py' -v
python3 scripts/test_shared_prompt_context.py
python3 scripts/test_unified_build_workflow.py -v
python3 scripts/test_shared_regression_inputs.py -v
python3 scripts/check_shared_core.py
python3 scripts/desktop_delivery.py audit \
  --evidence docs/desktop/qa/explicit-context/continuation-verified-20270101 \
  --unpacked src/desktop/dist/linux-arm64-unpacked
# 新结果目录必须尚不存在，避免覆盖旧验收。
python3 scripts/desktop_delivery.py recheck --output ../continuation-evidence/recheck-new
python3 scripts/desktop_delivery.py verify ../deliveries/explicit-context-extracted-20270101
python3 scripts/desktop_extracted.py \
  --delivery ../deliveries/explicit-context-extracted-20270101 \
  --output ../continuation-evidence/extracted-reproduced-new
```

## 再现带来源绑定的新构建

必须依次执行四阶段；第一条目录必须不存在，后续不能改生产源码或测试。PRoot 本机显式带 `--no-sandbox`，普通宿主不要默认加它。

Linux 监督 / 回归入口要求 Python 提供且内核允许 `pidfd_open` / `pidfd_send_signal`；不可用时不启动受监督命令，不能绕过为数字 PID 信号。非 Linux 仅明确记录 direct-child-only，未声称同等级后代回收。

```sh
python3 scripts/desktop_acceptance.py kotlin --no-sandbox --output docs/desktop/qa/explicit-context/reproduced
python3 scripts/desktop_acceptance.py regression --no-sandbox --output docs/desktop/qa/explicit-context/reproduced
python3 scripts/desktop_acceptance.py native --no-sandbox --output docs/desktop/qa/explicit-context/reproduced
python3 scripts/desktop_acceptance.py package --no-sandbox --output docs/desktop/qa/explicit-context/reproduced
```

真窗口仍调用 `native_smoke.py` 和 `package_smoke.py` 的 `--groups --subagents --context`。不通过追加事后源码指纹为旧包“补证”，缺来源时必须重新构建验收。

## 下一条功能线

先定义受控工具调用 / 审批 / 执行边界，再接 MCP 或工作流执行器；沿用单一共享核心与平台适配，不再复制业务规则。若先验证跨平台，使用现有统一 workflow 的原生矩阵；未实际跑过 Windows / macOS / Linux x64，不能写成通过。完整 APK 构建也未在本机验收。

对外分发前仍需核对第三方源码与许可证获取义务、发布签名及宿主 OS sandbox；本轮交付是 Linux ARM64 便携本机测试包，不是成品多平台安装包。
