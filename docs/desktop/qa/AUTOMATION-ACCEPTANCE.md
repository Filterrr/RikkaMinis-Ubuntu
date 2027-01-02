# 自动化本地验收 · 2027-01-02

**只有下列机器证据实际全部通过，才能认领本轮交付。** 文档预先记录契约，不用文档自身替代运行结果，不为旧包补来源。

## 唯一冻结来源

`automation/final-delivery-20270102/BUILD-PROVENANCE.json`：在强制编译之前冻结生产/验收输入，包含真实 Android app/src、wrapper 和 Gradle 配置、共享策略与跨端实际消费、所有 GUI/协议夹具和交付审计。四阶段固定顺序 kotlin → regression → native → package；任一步失败不能完成 provenance，历史失败不得回写。

`automation/final-20270102/` 为首次后台通道中断记录，JVM completed=0/passed=false，不是来源。换全新目录，从强制重编前重新冻结，不复用中断构建。

`automation/final-complete-20270102/` 四阶段真实通过（shared129 + service211、17回归、源码2 + 新包2次七线冷启），随后发现归档器仍硬编码首次失败目录的 Markdown 链接替换，交付文档会产生死链。本轮修复为按真实目标校验再搬移，新增4项链接正/负例；由于验收输入改变，该轮保留为修复前通过记录，不作为最终交付来源。最终必须在上述新目录从编译前重冻开始再跑四阶段，不回写旧 provenance。

批准 JVM 基线来自本轮实际完整 `--rerun-tasks` 预检：shared 129、service 211，33 份 XML，零失败/错误/跳过。最终来源仍须再强制重编；不能把预检或其他 feature 的 JAR 当最终来源。

- [构建来源](automation/final-delivery-20270102/BUILD-PROVENANCE.json)
- [JVM 阶段](automation/final-delivery-20270102/kotlin-results.json)
- [完整回归](automation/final-delivery-20270102/regression-results.json)
- [源码双冷启](automation/final-delivery-20270102/native/report.json)
- [新包双冷启](automation/final-delivery-20270102/package/report.json)

## 真实窗口必须通过

源码与全新 Linux ARM64 包各两次冷启动，在既有组路由/文本子任务/显式上下文/只读工具/MCP资源/宿主工具六线同时执行新增 automation：实际设置导航配置与原文预览、首LF/CRLF/中文/HTML字面文本、取消与未勾选零请求、过期 revision 拒绝、两步精确 input/previous 及活动模型快照、停止/HTTP错误阻断后续、未布防真正到期零请求、one-shot 实际到期且消费、Cron 下一真实分钟触发后 UI 撤防、未保存服务商表单不被轮询覆盖、只读 transcript 与 API 拒绝变更、跨进程 graceful 重启后 interrupted/skipped、不恢复 arm、不重放。

每种模式 automation 恰好 7 个经过严格校验的合成请求、14 个检查点、6 张具有 SHA/字节数的有效 PNG。交付审计逐字段/类型/顺序/关联/时序验证，不只信 `passed:true`；独立合成正例和变异负例不 import 原生夹具生成期望。

ABA 修复独立 HTTP/JVM 反例：服务商 enabled/endpoint/key、模型组 enabled、defaultModel/thinking 的 A→B→A 不依赖 status 采样恢复旧 arm；保留旧实现失败记录在项目 `continuation-work/automation-finish-20270101/aba-before/`，修后全量预检在 `aba-after-full-jvm/`。

## 交付与解包仍分开验

新不可变目录目标 `deliveries/automation-20270102/`：源码+便携包、逐文件 bytehash/权限/链接清单、四阶段证据、独立监督回归、standalone 标准库 verifier。历史 host-tools/MCP/controlled-tools 交付不覆盖。

归档内验收文档的5个本地链接必须搬移到实际存在的 `evidence/` 成员；不硬编码某个 build 目录，缺失/越界/逃逸符号链接均在归档前拒绝。正例覆盖旧名、新名与任意 build 名，外部网页链接保持不变。

归档创建不等于解包通过。另在 `continuation-evidence/automation-extracted-20270102/` 从新归档独立解包，执行 11 步：标准库 verifier、交付负例、监督器、搬移 Android prompt/automation 实编译、夹具负例、工作流/共库、独立离线 npm 依赖、Node UI、解包程序再两次七线冷启动。准确步骤以 EXTRACTED-VERIFICATION.json 为准。

## 不作出的声明

仅本机 Linux ARM64 / Ubuntu24.04 Android PRoot / Xvfb / 显式 no-sandbox。仅 literal-loopback 合成文本，无真实凭据/付费推理。Graceful close 不是 SIGKILL/crash 测试；不证明 OS sandbox/进程树 containment、OS 唤醒、通知、Windows/macOS/Linux x64 GUI、安装器、签名公证或完整 APK。Android 改动只复用预算策略，Mobile/Desktop 未全功能等价。未提交/推送，不修改 main/Release/日用数据。
