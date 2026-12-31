# V31 实验：两类本地任务指向同一项检查

当本机运行测试程序出现 `Exec format error`，而这个项目只在构建 APK、运行 CLI 时积累过相同主机架构、相同错误的成对反馈，可以提示：核对实际主机与可执行文件的格式和架构，不要只看目标 ABI。提示给出两个历史任务族各自的配对数、标签总数与确认数。它不展示方法、原文、标签或确认 ID，不证明执行顺序或因果，也不授予任何权限。

## 封闭主题

| 任务 | ARM64 本机短主题 | 精确输入示例 |
| --- | --- | --- |
| 构建 APK | `apk arm64 host-arch` | `ARM64 本机构建APK报错 Exec format error` |
| 运行 CLI | `cli arm64 local-exec` | `ARM64 本机运行CLI出现 Exec format error` |
| 运行测试程序 | `test arm64 local-exec` | `ARM64 本机运行测试程序出现 Exec format error` |

短主题本身声明本地主机及执行格式错误；不要用它代表一般构建失败。另一种主机把表中架构统一换成 `x86_64`。当前请求用无标签短主题或表中整句；也可用“本地”代替“本机”、“报错”代替“出现”。不从设备或前文补条件。CLI 与测试故意不用 `host-arch`，避免命中 [V27](v27-paired-recovery.md) 的 APK 歧义否决词。

## 在隔离项目中复核

以下是假数据，只在测试项目中逐条确认。实际反馈必须来自不同任务，不能拆分同一次排查凑数。

```text
/learn fail apk arm64 host-arch t1 = file_glob
/learn ok apk arm64 host-arch t1 = file_read
/learn fail apk arm64 host-arch t2 = file_glob
/learn ok apk arm64 host-arch t2 = file_read
/learn fail apk arm64 host-arch t3 = file_glob
/learn ok apk arm64 host-arch t3 = file_read
/learn fail cli arm64 local-exec t4 = file_glob
/learn ok cli arm64 local-exec t4 = file_read
/learn fail cli arm64 local-exec t5 = file_glob
/learn ok cli arm64 local-exec t5 = file_read
/learn fail cli arm64 local-exec t6 = file_glob
/learn ok cli arm64 local-exec t6 = file_read
```

只有项目和会话开启记忆、主动选择反馈试用，且当前请求允许两端工具时，表中第三行的普通请求副本才可能出现一条 `Cross-family check`（3 + 3 对，6 个不同标签，12 次确认）。普通聊天会发送给所选模型；只做离线验证可看 `ProjectTransferTest`，无需发送。任意一族都可作为无直接反馈的第三族。

## 什么会阻止提示

- 按项目当前快照逐个核对全局标签 `t1`–`t999`。每个标签恰好同主题先失败后成功，允许交错。两族各至少三对，所有配对的两个不同方法及方向完全相同。仅接受 `file_read`、`file_glob`、`grep_search` 中当前可用的两端。标签由用户声明，不是经核验的执行次数。
- 不筛掉反例再凑数。确认必须全局唯一、有效且未撤销；不接受带来源、追踪或绑定的票。当前族的一票、同义写法、混合架构或失败、缺半、无标签、竞争方向、相关别名或撤销痕迹都会阻止归纳。未知方法反馈主题也保守阻止；仅明确不相关的 V27 网页与 Python 条件可忽略，仍检查标签碰撞。其他纠正类型不计票。
- 只在没有已有提示证据、未绑定且允许恢复时尝试。基线、影子、只读、计划、受限任务、附件、改写、续写或回放不产生新检查。复用原始历史与请求末行一致性和发送前快照重验；撤销、忘记、清空和切换模式后重新计算，不缓存结果，无法撤回已发请求。
- 不增加 V27 的条件、工具推荐、得分或排序范围，也不取代原有直接反馈。没有新的数据库字段、默认开关、网络请求或权限。
