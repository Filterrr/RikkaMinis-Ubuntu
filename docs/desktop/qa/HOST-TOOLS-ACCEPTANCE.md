# 宿主工具 · 冻结构建与新包验收

日期：2027-01-01。分支 `feat/desktop-shared-build`，源码基准 `4c5462b`。修改尚未提交、推送或触发远端 Actions；本地/远端 main 未改。既有 workflow 改名兼容修复保留，不重写历史交付。

## 当前阶段

业务代码、共享策略、**最终四阶段冻结构建、不可变归档与独立解包均已通过**。本工作树说明是归档后的闭环更新，归档内旧说明保留当时条件、不回写。本轮独立复核发现并修复 OpenAI/Gemini 首工具事件的畸形外层 choice/candidate index 先于工具观察校验，可能允许 always 模型组透明回退的缺口；共享解析器改为在路由/错误校验前结构化观察，仍严格拒绝非法事件，不选择其他候选/思考块执行。新增共享2项、真实HTTP集成1项（双协议各8类索引）回归。`routing-red-v1` 已在旧实现断言失败，`routing-green-v1` 修后完整通过；后者不是最终来源。

最终目标证据改为 `host-tools/final-complete-20270101/`。`host-tools/final-20270101/` 的首轮后台 JVM 通道中断，`passed=false/completed=0`；`host-tools/final-fixed-20270101/` 已完整通过 JVM 重编与15道回归，但原生阶段的通道中断，未生成完整监督结果，Playwright 自带 Node 报 ResetStdio 断言；两目录均保留、不作为最终交付来源。已用 pidfd 核验并清理该轮的三个孤立 Electron/Java 进程，未杀其他任务。最终改为同一前台有界命令完整执行四阶段，并明确使用已验证 Node22 的 Playwright driver，不修改生产功能或弱化门禁。后续如再发现问题使用全新证据目录。

项目 `continuation-work/host-tools-20270101/` 保存先前预检：有界 JVM、Node/跨端门禁、真实 Electron 六线同跑双冷启。它们不是最终交付来源。首个后台 JVM 通道在产出完整结果前中断；不能因部分 XML、终端文本或重新调用已存在目录的错误推定通过。后续预检必须以监督器 `RESULT.json` 的实际 exit/cleanup 字段为准。

## 能力与限制

- `src/shared/core` 新增 `HostToolPolicy`，严格工具定义/参数与编码限额同源；平台负责安全目录、当前用户 shell、审批队列、持久化与 UI。两端依赖同一核心库，不意味着 Android 执行器已迁移或两端并发打开同一数据库。
- `file_write` 在固定项目中 create-only 或按 SHA-256 替换文本；32 KiB UTF-8、拒绝链接/穿越、无自动建目录。哈希是乐观前置条件，不是对抗同用户进程的 OS 级 compare-and-swap。替换目录项不修改硬链接原 inode。
- `shell_execute` 为完整当前用户宿主命令，16 KiB、1–120 秒、stdin EOF、双流各64 KiB；cwd **不是沙箱**。停止/超时尽力取消，不撤销既有修改、网络发送或保证脱离进程被回收。
- scope 默认不选，范围二次确认，再逐次完整参数审批。停止与实际创建/登记共用生命周期锁，输出等待不持锁。文本子任务不能带工具；导入/重启不复权。
- 高转义正文编码预算：host collector/canonical/history 256 KiB，原有普通/只读64 KiB不变；正文32 KiB/命令16 KiB上限不变。新增最大转义/Unicode/三协议历史回放与跨批次边界回归。

完整契约见 [HOST-TOOLS.md](../HOST-TOOLS.md)。

## 最终验证记录

最终机器来源为 [final-complete-20270101/BUILD-PROVENANCE.json](host-tools/final-complete-20270101/BUILD-PROVENANCE.json)，在编译前冻结生产和测试输入，后续四阶段未改动；本节只报告实际已完成项：

| 项目 | 机器结果 |
|---|---|
| 强制 `--rerun-tasks` JVM | shared-core **104** + service **174** = **278**，零失败/错误/跳过 |
| 冻结监督回归 | **15/15**；交付审计 **55**、监督器 **21**、严格宿主夹具反例均通过 |
| 源码真实 Electron | **2次**冷启动；模型组、文本子任务、显式上下文、只读工具、MCP资源、宿主工具六线同跑 |
| 本轮全新包 | **2次**冷启动六线同跑，使用包内Java；28项输入与runtime75成员匹配 |
| 来源/清理审计 | 全部命令exit=0、timedOut=false、cleanupComplete=true，无残留PID/清理错误 |
| 归档前独立复查 | 项目 `continuation-evidence/host-tools-delivery-recheck-20270101/` **15/15** |
| 不可变交付 | `deliveries/host-tools-20270101/` passed=true；237外层校验文件、155程序/3137源码成员逐字节、模式、链接通过 |
| 独立解包 | `host-tools-extracted-20270101/EXTRACTED-VERIFICATION.json` **9/9、passed=true**；程序另2次真实六线冷启 |

源码/包每种模式的宿主证据都由总审计无条件验证；新增宿主审计14个测试方法实际为**1个基线+13个负向方法**，不称14个纯反例。模型组畸形外层索引新增用例在最终JVM重编中重跑；旧实现红、修后绿记录与独立静态报告另存项目 `continuation-work/host-tools-close-20270101/`。

归档与独立解包已实际执行，最终**6次真实冷启动**（源码2+新包2+解包2），30份JUnit XML。独立解包源码无.git/node_modules/service/build，旁路npm缓存离线ci；解包程序原始字节/权限/链接测试后未变，解包源码63生产/104验收输入与冻结来源一致。项目 `continuation-evidence/host-tools-close-20270101/CLOSED-VERIFICATION.json` passed=true，重新校验全部9步日志哈希/监督清理、严格宿主/MCP/只读工具证据及不可变交付未被改写。最终独立定点只读复核支持原F-01反例关闭、未发现新确定阻断；不是额外运行测试或GUI。归档内旧说明不回写，最新状态以本工作树、接续入口与项目 `continuation-evidence/HOST-TOOLS-CLOSED-20270101.md` 为准。

原生 host 场景使用明确的 loopback 合成模型，共20次请求，调用前精确检查所选工具 schema，而不是有工具时才校验。包含新建/读取哈希/覆盖/命令真输出、拒绝无副作用、pending/运行中停止、原文 LF/CRLF/Unicode/HTML、业务 secret/password 键、冷启无授权。运行中停止只观察本临时目录 gate 的1秒结果，不冒充任意恶意进程树保证。

## 复现

需要 Node22.12+、JDK17、离线依赖缓存、Python Playwright/Xvfb/xdpyinfo；用全新输出目录，四阶段之间禁止改生产或测试。

```sh
python3 scripts/desktop_acceptance.py kotlin --no-sandbox --output docs/desktop/qa/host-tools/reproduced-new
python3 scripts/desktop_acceptance.py regression --no-sandbox --output docs/desktop/qa/host-tools/reproduced-new
python3 scripts/desktop_acceptance.py native --no-sandbox --output docs/desktop/qa/host-tools/reproduced-new
python3 scripts/desktop_acceptance.py package --no-sandbox --output docs/desktop/qa/host-tools/reproduced-new
python3 scripts/desktop_delivery.py audit --evidence docs/desktop/qa/host-tools/reproduced-new --unpacked src/desktop/dist/linux-arm64-unpacked
python3 scripts/desktop_delivery.py verify ../deliveries/host-tools-20270101
python3 scripts/desktop_extracted.py --delivery ../deliveries/host-tools-20270101 --output ../continuation-evidence/host-tools-extracted-reproduced-new
```

## 未声称的成果

仅 Linux ARM64 / Ubuntu24.04 Android PRoot / Xvfb / 显式 `--no-sandbox` 本机范围。不是安装器、OS sandbox、Windows/macOS/Linux x64真机、APK、签名/公证或发布者认证。定时/工作流执行器、子任务工具循环、MCP OAuth/stdio/任意远端工具、技能自动执行、自动记忆召回/项目隔离仍未实现；Mobile/Desktop 未全功能等价。第三方许可证/源码分发义务仍需按准确二进制履行。
