# P3 验收器 + 工作流（feat/artifacts-p0-foundation 内，v19）

> 本批不加新分支：P0/P1/P2/P3 在同一条 `feat/artifacts-p0-foundation` 上，
> 每批一个（或几个）独立 commit，方便逐批回滚。

## 0. 一句话结论

**执行 SUCCEEDED ≠ 验收 PASS。**

子代理说"我做完了"是模型自述。历史证据：`SubagentRunner` 允许 UNSTARTED 返回
success，`ScheduledAgentRunner` 的 `Outcome.success` 直接取工具成功。所以验收
结论必须由**应用侧**对**本次产物**做确定性检查得出。

## 1. 新的不可变结构

DB v18→v19，纯增量六张表（`workflow/WorkflowSchema` 是 DDL 唯一来源，迁移与
真实 SQLite 测试执行同一份字符串列表）：

| 表 | 作用 |
|---|---|
| `workflow_templates` | 模板身份 + 当前版本号 |
| `workflow_template_versions` | 不可变版本（template_id, version 唯一） |
| `workflow_runs` | 一次运行；`state` 与 `acceptance_state` **两列分开** |
| `workflow_step_attempts` | 每步每次尝试；run+step+attempt 唯一 |
| `acceptance_checks` | 规则（属于模板版本，不是 run） |
| `acceptance_results` | 结论；只由应用侧写 |

## 2. 验收引擎（纯 JVM，`AcceptanceEngine`）

五类规则，都只判"能不能机械判定"：

| 规则 | 语义 | FAIL | ERROR |
|---|---|---|---|
| `file_exists` | 路径存在且是普通文件 | 文件不在 | 路径非法（越界/链接/目录） |
| `sha256_equals` | 内容哈希等于期望 | 哈希不符 | 读不到文件 / spec 不是合法 sha256 |
| `json_assert` | `path=` + `type=`/`equals=`/`min=`/`max=`/`minLen=` | 断言不成立 | JSON 坏 / spec 畸形 |
| `csv_shape` | `header=` 精确匹配 + `rows=` 最少行数 | 表头/行数不符 | 带引号的表头（v1 不猜） |
| `text_contains` | 必需子串 | 不含 | spec 为空 / 解码失败 |

**PASS / FAIL / ERROR 三者必须分开。** ERROR 是"没测成"，FAIL 是"不达标"。
混起来用户会去修一个本来没问题的产物 —— 实现过程中真的因为搞混而红过一次。

另外两条：
- 空检查列表 = **SKIPPED**，不是 PASS（没配检查 ≠ 检查通过）。
- 整份报告：任一必需检查 FAIL 或 ERROR 都挡住下游。

JSON 解析器是自己写的 `JsonLite`（约 150 行）：避免引入 Android 的 org.json 到
纯 JVM 测试，而且这里只需要"读值"。坏 JSON 一律 null = ERROR，不猜。

## 3. 状态机（纯 JVM，`WorkflowModel`）

```
执行：PENDING → READY → RUNNING → SUCCEEDED | FAILED | CANCELLED | INTERRUPTED
                       └→ WAITING_USER（人工节点）
验收：NOT_RUN → CHECKING → PASS | FAIL | ERROR
```

`advance()` 的规则（每条都有测试）：

1. 必需步骤验收 FAIL/ERROR → Blocked。**执行 SUCCEEDED 也不行**。
2. 执行没 SUCCEEDED → Blocked。
3. 人工节点：首次遇到 → WaitUser；已放行 → 视作完成。
4. 非必需步骤失败 → 记录，继续。
5. 全部处理完 → Done。

重启：有副作用的 RUNNING → **INTERRUPTED**，不自动重放。
权限指纹变了 → `canAutoRun` = false，不许静默自动跑。

## 4. 执行与协调分离

`StepExecutor` 接口 + `WorkflowRunner`。

引擎**不** new SubagentRunner：那需要 context + scheduler + registry +
orchestration + Deps 五件套，已经由 ChatViewModel 装配了一份。再装一份等于复制
最易错的部分。所以引擎只认接口，ChatViewModel 侧提供实现。9 项推进逻辑因此能
在纯 JVM 用假执行器测完。

## 5. 模板编解码（`WorkflowCodec`）

行式格式 + 长度前缀，而不是转义：任务模板里有换行和 tab，转义容易写错且难人工
核对。**缺少 `end` 终止标记 = 损坏**，不猜 —— 写一半被杀的文件正好长这样，
猜着用会得到"看起来正常、少了一步"的模板。这条也是测试先红才改对的。

模板版本化：编辑 = 新版本，老版本行一个字节不动，在途 run 固定引用旧版本。
内容哈希没变时不产生新版本。

## 6. UI

- 设置 → 工作流：模板列表（显示步骤数，否则用户只能逐个点进去看）
- 模板详情：每步的任务模板 + **验收规则逐条列出**（`kind → 路径`），
  没配检查的步骤显式写"跑完不等于通过"
- 聊天「...」→ 工作流：产物归当前会话
- 运行页：**执行状态与验收状态并排显示**。合成一个"成功/失败"会让
  "跑完但不合格"彻底消失，而那正是验收存在的意义。

## 7. 测试（+60 项）

```text
AcceptanceEngineTest      14  五类规则 / FAIL vs ERROR / SKIPPED / 越界 / 坏 JSON
WorkflowRunStateTest      23  校验 / 参数 / 推进 / 人工 / 恢复 / 指纹 / 枚举降级
WorkflowCodecTest          5  round-trip / 去重哈希 / 拒绝损坏 / 多行 query
WorkflowMigrationTest      5  真 SQLite：六表 / 唯一约束 / 中断 / 证据不覆盖
WorkflowRunnerTest         9  执行≠验收 / 未 settle 不启动验收 / 异常 / 参数渲染
WorkflowWiringTest         6  迁移注册 / **agent 工具不许碰验收表** / 引擎不看 run 状态
```

接线守卫里有一条**全树扫描**：任何含 `ToolExecutionResult`/`AgentToolDefinition`
的文件都不许出现 `acceptance_results`。模型不能自己给自己发 PASS。

## 8. 明确没做

- 并行 DAG、循环、条件分支、自动修复（并行调度的正确性是另一个量级）
- 命令型检查（可信命令白名单 + 权限审批是独立一块）
- 无人值守 shell
- 备份 v2（新表不进 `minisbak/1`，按拍板结论保持）

## 9. 已知边界

1. `WorkflowRunner` 目前没有接进 ChatViewModel 的实时执行链：run 以 READY 落库，
   执行需要 `StepExecutor` 实现（ChatViewModel 侧）。P4 接。
2. `acceptance_checks.template_version` 存的是版本号而非模板 id，checkId 里带
   模板前缀来避免不同模板同号版本互相污染。P4 若要按模板查规则需要改 schema。
3. 运行页不提供"跳过某步"：串行模板里每步验收输入都是上一步产物，跳步只会
   产出一堆 ERROR。
---

## 10. 产物验证结果（CI 48247364857 @ c0abdf0，27 步全绿）

APK `RikkaMinis-p0-p3-c0abdf0.apk`，68,855,994 B，
SHA256 `bce53ab4…3ece6`，证书 `12242bd0…fbb`（同证书可覆盖装）。

**dex 里查到的**（证明进包）：
四张 v17 表 DDL、v18 projects 表 + `index_sessions_project_id`、
v19 `workflow_runs` / `acceptance_results` / `workflow_step_attempts` 表与索引、
`workflow-def-v1`（编解码 magic）、`WAITING_USER` / `INTERRUPTED` 枚举线值、
`acceptance could not be evaluated`（WorkflowModel 的阻断理由）。
**arsc**：`workflow_templates_title` / `workflow_no_checks_warning` /
`workflow_approve_step` / `settings_workflows` / `chat_menu_workflow` 全部存在。

## 11. 必须说清的一件事：验收引擎这版其实没进 APK

dex 里 `AcceptanceEngine` 的**全部字面量都查不到**
（`missing file: `、`digest matches`、`unknown check kind`、`invalid JSON`、
`quoted CSV headers are not supported` …）。原因和 P0 一模一样：

**`WorkflowRunner` 在生产代码里没有任何调用点。** 它只被测试调用，R8 把
`WorkflowRunner` 和它下游的 `AcceptanceEngine` 整条链裁掉了。

所以这一版 APK 里真实生效的是：
- ✅ v19 六张表 + 迁移（表建出来了，`workflow_runs` 的 DDL 字符串确实在包里）
- ✅ 模板列表/详情/运行页 UI + `WorkflowCodec`（`workflow-def-v1` 在包里，
  模板能存能读）
- ✅ `WorkflowModel` 的状态机常量与阻断理由
- ❌ **验收判定本身**（AcceptanceEngine）—— 被裁，跑起来不会做任何检查
- ❌ `WorkflowRunner` 的推进逻辑

这不是"CI 绿就算完"能覆盖的东西，只能靠 dex 字符串验。**P4 必须做的第一件事
就是把 `StepExecutor` 接到 ChatViewModel 已有的 SubagentRunner 上**，让这条链
真正可达；否则 P3 的验收器只是测试里的代码。

这个坑已经是第三次了（P0 的扫描层、P1 之前的 diff/回滚层、现在的验收器）。
规律很清楚：**没有 UI 入口的业务层，R8 一律连字符串裁掉**。以后每批都要在
交付前跑一次 dex 字符串核对，不能只看 CI。
