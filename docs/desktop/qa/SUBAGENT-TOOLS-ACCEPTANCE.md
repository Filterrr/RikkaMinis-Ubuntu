# 显式子任务只读工具验收契约（2027-01-02）

本文件是冻结前约定，不是测试完成声明。新功能基于origin/main `bda2e2c`，保留历史host-tools/automation未提交改动；使用同一shared-core。准确功能见 [SUBAGENT-TOOLS.md](../SUBAGENT-TOOLS.md)。旧交付和旧provenance不重写、不挪作本轮来源。

## 必须通过

1. 缺省与显式off是纯文本子任务，旧body兼容，无父历史/Soul/附件/工具权限继承；递归与生成会话续发/改写仍拒绝。
2. read_only必须显式workspaceTools、严格MCP refs与scopeRevision；拒绝任何host、假boolean、空范围、额外继承字段。schema和dispatch共用Android原`SubagentAllowedTools`，权限类搬迁前后字节相同。
3. 无网络scope preview显示真实父项目/安全目录身份及完整MCP版本；准入后同一Binding用于执行。目录/父项目/MCP配置变动不复用旧scope；幂等已提交retry不重投、不新增ghost。
4. 三协议loopback集成逐次审批、批内非法调用整体拒绝、拒绝不读/不连、跨父子/跨run不可批准，默认子任务不接受provider伪造工具。
5. 停止/超时、审批暂停预算、重启/备份/import只读历史不复权。实际文件执行同一Store锁内再次完整verify，不能只重验目录却漏父项目/MCP scope。
6. 二次范围确认全部默认off，导航A→B→A与目录/MCP漂移拒绝；取消未提交preview后可重新审阅；只有已提交未知结果保持旧requestId/scope，明确本地4xx拒绝后才允许新审阅。传输未知/5xx不能误当已拒绝。
7. 原七线默认npm/JVM回归不降级，新UI反例进入npm test；新增共库harness真实编译canonical选择策略与Android原权限/接线测试，统一build-apk.yml与独立解包强制执行。
8. 新原生fixture用真实Electron窗口/preload/本地JVM/临时项目与loopback合成服务，源码版2冷启动、新包2冷启动、独立归档解包2冷启动；子审批参数、首LF/CRLF/Unicode/HTML原文、拒绝/停止/冷启不复权可核对。实际覆盖以报告为准，不把VM测试当GUI。

## 来源与交付

四阶段依次冻结→强制JVM重编→监督回归→真窗口→全新打包及真窗口；`BUILD-PROVENANCE.json`在编译前记录生产/验收输入，后续源码或测试变更必须全新来源重跑，禁止事后给旧JAR补证。

唯一最终来源目标：`subagent-tools/final-delivery-20270102/`。此路径在实际生成且机器passed=true之前不代表完成。预检/失败/中断目录保留原状态，不补绿。

预期交付目标为项目`deliveries/subagent-tools-20270102/`，独立解包目标`continuation-evidence/subagent-tools-extracted-20270102/`。程序与源码归档都核对字节/权限/符号链接；源码无.git/node_modules/service/build；解包测试依赖独立旁路离线npm，程序用包内Java，不能借原构建。完成后的准确计数/路径/哈希写最新CONTINUATION和项目闭环报告；归档内保留归档时态，不回写。

## 准确限制

仅Linux ARM64 / Ubuntu24.04 Android PRoot / Xvfb / 显式--no-sandbox、本机loopback合成文本、graceful close。非SIGKILL/crash或敌意无限fork测试；非Windows/macOS安装器、跨平台GUI、OS沙箱、OS唤醒、完整Android APK、签名/公证验收。无真实付费请求。共享权限谓词不等于Android执行器/审批策略迁移，不代表两端功能全等价或共写数据目录。
