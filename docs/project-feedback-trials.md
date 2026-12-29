# V5 项目反馈试用与回滚

## 真机对照怎么跑

建议先在 A 项目建立两条合成记忆：`架构蓝图 AX91` 和 `架构旧图 ZY55`。先发送「我说的设计思路是指架构蓝图」选择「仅本次」；开新会话检索「设计思路」，不应命中 `AX91`。重新纠正并确认保存后，在 A 的另一会话用同样的问法，应实际召回 `AX91` 而不是 `ZY55`；在 B 和未绑定会话不应得到这条映射。最后在 A 撤销：关联消失，但原始 `架构蓝图` 条目仍可用其原名查找；同时提到旧别名和原名的派生记录不应重新注入。

1. 使用两个临时项目、一组人工编写的中英文任务和合成日志。不要在正式项目上开反馈试用。准备另一份相同的测试数据，避免第一轮对话、缓存或写入影响第二轮。固定 APK、设备、模型、工具、附件、网络条件和数据量；交替执行先后次序。对照组为 `/learn` 的「基线」，试验组为「启用反馈试用」。测版本整体差异时，另开一轮 V4/V5，对照不要与排序开关试验混算。
2. 两组都覆盖：同项目跨会话相关命中、无关内容不注入、跨项目和未绑定隔离、歧义应问／明确不问、纠正仅本次／确认后保留、撤销后旧日志和已有摘要不再自动召回、回滚后排序恢复且所学内容仍可查看。切换项目后，旧面板和延迟操作不得提交配置。原始日志和会话正文不因撤销而删除。
3. 只录匿名二值标签与毫秒数，**不录任务、结果正文、项目/会话 ID、文件名或模型凭据**。可以先用影子模式检查候选位置是否改变；影子只比较顺序、输出仍是基线，不能替代试用组实测。生产首段日志若仅取某个阶段的时间，不要与外部按键计时混用。
4. 把同一个测试任务两次运行标为同一个数字 `pair`。列如下，`0/1` 是否/是，`first_text_ms` 是提交至第一段非空回复正文的毫秒数，澄清、超时、失败及仅有工具事件不记时延。`ambiguous` 和 `has_target` 必须事先标注；`hit` 表示事先指定的记忆条目进入本轮上下文（不是模型碰巧答对）。`corrected` 表示当前答复真的需要用户纠正。

```csv
pair,arm,ambiguous,asked,answered,corrected,has_target,hit,first_text_ms
1,baseline,0,0,1,1,1,0,240
1,feedback,0,0,1,0,1,1,260
2,baseline,1,1,0,0,0,0,
2,feedback,1,1,0,0,0,0,
```

```sh
python3 scripts/test_compare_project_trials.py
python3 scripts/compare_project_trials.py trial-labels.csv
```

脚本报告纠正率、误追问率、歧义捕获率、召回命中率、答复覆盖率和配对首段 p50/p95。`n=0` 返回 `null`，单侧答复的配对不参与时延对比，但仍计入覆盖率。百分点为试验减基线。样例只验算，不是效果证据。先看隔离、撤销、误执行是否 **零回归**，再看纠正率和命中率；数据不足不扩大试用。

## V6 反馈排序回归（合成数据）

`ProjectFeedbackReplayTest` 用临时目录、独立的 Room 库、生产记忆检索和排序代码，验证 6 类场景 × 4 种输入（单行、多行、汉字、补充平面字符）。正向反馈和负向反馈都应能找回预设目标；过时反馈不得把撤销过滤后、按相关性和时间排在最前的一条挤出预算。其余场景覆盖无关反馈、样本不足和全部结果都能容纳的短列表。每组还检查跨项目隔离、无关请求、影子输出、切回基线及撤销。只使用临时项目，不读取用户项目。

实际渲染同时限制正文行数和 UTF-8 字节数（包含标签、间隔和截断标记预留）。如果试排会截断或丢失基线首条，保留它在首位，只对余下同分候选排序。首条本身超长时保留原来可见的前缀。影子统计只比较两边最终可见的文本，不将预算外的换序记成改变。这并不保证所有次要记录都留下，也不判断一条记录是否属实。

在已经按 `BUILDING.md` 配好依赖的独立测试设备或模拟器上，从 `src/android` 运行：

```sh
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.openminis.app.conversation.ProjectFeedbackReplayTest
```

日志 `REPLAY,编号,场景,基线命中,反馈命中,基线首条仍在,可见内容变化` 不含项目或消息正文。它衡量的是进入上下文的合成记录，不是用户纠正率、答复正确率或首字延迟，不能混入上面的真机 CSV。仅编译 Android 测试不代表运行过这些用例。

## V17：本地实验清单只能清点，不能证明改善

`review_project_trials.py --manifest` 会检查 schema 1 清单的精确字段、文件摘要、配对编号及**声明的**任务、模型、设备、提示词与工具条件是否一致，并拒绝缺失、重复、越界路径或摘要不符。它只返回 `inventory_only`、`metric_binding_verified=false`：没有解析原始观测，不能证明 CSV 指标属于那些运行，不能证明 APK/提交真实用于运行，也不能证明任务、结果定义、标注者或预注册时间真实。

因此，**当前没有任何清单能够通过效果证据门禁**。样本不够返回 `collect_more_pairs`；样本够也只能返回 `collect_verified_conditions`。即便统计显著、标为 `real` 或手填“已验证”标记，也不会返回 `review_for_limited_trial`，更不会改排序策略。下面的 schema 2 只补本地逐条关联，不补来源认证；不要把清单校验通过写成真实效果验收通过。

```sh
python3 -m unittest discover -s scripts -p 'test_*project_trial*.py'
python3 scripts/review_project_trials.py trial-labels.csv --manifest trial-manifest.json
```

清单和原始文件只留在操作者指定的本地目录，不自动上传；如需留存原始答卷，使用合成任务并自行去除隐私。清单中的摘要并非来源认证。回归覆盖 80 个空文件、原始记录与 CSV 矛盾、错误 pair/arm、重复内容、错模型/设备/提示词/任务、伪造验证状态，均不得给出试用建议。

## V17 补充：schema 2 匿名原始观测关联契约

`verify_project_trial_records.py`（仅 Python 标准库，Linux/Python 3.9+）实际解析每份**非空 JSON 对象**；成功只返回 `status=raw_metric_linkage_verified`。它既不是 `inventory_only`，也不是认证真实研究。schema 1 仍返回原有 `inventory_only`、`metric_binding_verified=false`；schema 2 不输出可以被误当认证的 `metric_binding_verified=true`。`review_project_trials.py` 的 `evidence_ok = False` 没有改动：即使 schema 2 自报 `real` 且全部关联一致，样本足够仍只能 `collect_verified_conditions`。

### 数据契约（所有对象精确字段，禁止正文）

清单 schema 2 保留 schema 1 的顶层字段：

- `schema`：整数 `2`（布尔值不算整数）。
- `study_id`：匿名、无语义的本地研究代号；`data_kind`：`synthetic` 或操作者声明的 `real`。
- `registered_at`：声明时间，严格 `YYYY-MM-DDTHH:MM:SSZ`；**不表示已预注册**。
- `labels_sha256`：同目录内 CSV 完整字节的 SHA-256。
- `outcome_definition_sha256`：操作者冻结的指标定义版本摘要；**不是验证器检查过定义正文或定义科学有效的证明**。本工具不读取指标定义或任务正文；同一清单及各条 raw 必须声明同一个定义摘要。
- `builds`：精确 `baseline`、`feedback` 两个对象，各含 `source_commit`（40 或 64 位小写十六进制）、`apk_sha256`（64 位小写十六进制）。raw 中逐条声明实际 arm 的同一 build；不能据此证明真机实际安装/使用过该 APK。
- `observations`：每个 CSV `(pair, arm)` 恰好一条，不少、不多、不重复。

每条 observation 精确字段如下；除 `evidence_file`、`evidence_sha256` 外，每项均由 raw 逐字段重复并校验：

| 字段 | 约束 |
| --- | --- |
| `pair`、`arm` | `pair` 为 1–999999 的整数，`arm` 为 `baseline`/`feedback`，必须命中 CSV |
| `run_id` | 本次完整输入集唯一的匿名运行代号；不能用项目、会话、账户、任务正文或设备序列号代替 |
| `task_sha256` | 同一 pair 两组相同的任务版本摘要；不读取任务正文、不证明确实执行过该任务 |
| `started_at`、`finished_at` | 严格 UTC 秒；注册声明 ≤ 开始 ≤ 完成，单次最长 24 小时，完成距声明注册最多 90 天；不校验实际时钟真实性 |
| `conditions` | 精确 `provider, model, device, prompt_sha256, sampling_sha256, tools_sha256`；前 3 项为匿名代号，后 3 项为摘要；同 pair 全部相同 |
| `rater` | 匿名标注者代号，不接受姓名、邮箱或备注正文；不认证身份 |
| `evidence_file` | scope 内无语义相对路径，例如 `raw/1-baseline.json`，不是用户文件名或远程 URL |
| `evidence_sha256` | raw 完整字节摘要，不是签名、可信时间戳或采集来源认证 |

每份 raw 精确字段集合为：

```text
schema, study_id, data_kind, registered_at, labels_sha256,
outcome_definition_sha256, pair, arm, run_id, task_sha256,
started_at, finished_at, conditions, rater, build, metrics
```

raw 的 `schema` 必须是整数 `2`；前述 header/observation 字段须等于清单，`build` 须等于 `builds[arm]`。`metrics` 精确为 CSV 的全部七项：

```json
{"ambiguous":0,"asked":0,"answered":1,"corrected":1,"has_target":1,"hit":1,"first_text_ms":210}
```

六个二值项严格为 JSON 整数 `0/1`，不是 `true/false`、字符串或小数；有答复时 `first_text_ms` 为 0–86400000 整数，且不超过声明运行时长；无答复时必须是 JSON `null`，对应 CSV 的空单元格。所有指标逐项等于本地 CSV，仍遵守原 CSV 的追问/作答互斥、纠正需作答、命中需目标、配对 ground truth 一致等规则。标注含义沿用上文，**不判答案对错**。

除上述字段外一律拒绝：不能添加 prompt、answer、消息/日志/截图正文、私有路径、凭据或项目/会话 ID。匿名代号只允许 `[A-Za-z0-9][A-Za-z0-9_.-]{0,79}`；调用者仍须保证代号没有个人信息，字符白名单不可能自动识别伪装成代号的隐私。所有摘要严格为小写十六进制 SHA-256。不可把敏感低熵值简单哈希当匿名化，真实材料应在采集端先做脱敏和最小化；这里不读取或上传那些正文。

### 本地边界与防重放范围

- scope 是清单所在的本地目录；schema 2 的 labels 和 raw 必须在其中。目录通过文件描述符固定；逐层 `O_NOFOLLOW`，不跟随 raw/labels/清单文件或相对路径中的 symlink；拒绝 FIFO、设备、目录等非普通文件。分派入口也先做有界 no-follow 读取，因此旧清单的 manifest 文件不再允许 symlink/特殊文件；schema 1 的观测清点和返回语义不变。
- 路径最多 160 字符、8 层，每层同匿名代号规则；拒绝绝对路径、`.`、`..`、空路径段、URL 和转义别名。使用不含用户信息的文件名，不将路径写入结果。
- 清单 ≤ 2 MiB，CSV ≤ 2 MiB，单 raw ≤ 16 KiB，一次完整 schema 2 校验累计读取 ≤ 32 MiB，最多 10000 observations，JSON 最大嵌套 12 层。超限直接拒绝，不截断后放行。分派预读还会额外读取至多 2 MiB 清单。
- 拒绝重复 JSON 键（包括嵌套对象）、额外/缺失字段、NaN/Infinity、非 UTF-8、空文件和非法 JSON；不将原始解析器错误、路径或数据正文回显到 CLI。
- 本批按 `(device,inode)` 拒绝重复文件/硬链接，按字节摘要拒绝重复内容，按 `run_id` 拒绝重复运行。每条 raw 绑定研究、标签文件摘要、注册声明、任务、arm、build、conditions、定义、时间与指标；旧研究/旧标签/错 build 的未改写 raw 重放会失败。
- **没有持久全局运行登记、来源签名、可信时间戳或采集认证**。同一完整集合再次校验可以通过；操作者若同步改写所有声明并重新算哈希，也可能通过。这不是防伪协议，不能声称检测了跨批次所有重放，更不能证明真实使用、答案正确或预注册。本补丁不接触 Kotlin，不启动网络、不上传数据、不扫描用户目录或 I。

### 可运行操作样例（仅 synthetic，不是真实研究）

先跑完整回归：

```sh
python3 -m unittest discover -s scripts -p 'test_*project_trial*.py'
python3 -m unittest discover -s tests -p 'test_*project_trial*.py'
```

在仓库根执行以下样例，使用测试夹具写入**新建本地临时目录**。`synthetic_fixture` 只是合成测试模板，不是自动采集器；输出永远标 `synthetic`，不得改口称真实效果证据：

```sh
DEMO_DIR="$(mktemp -d)"
export DEMO_DIR
python3 - <<'PY'
import os
import sys
from pathlib import Path
sys.path.insert(0, 'tests')
from test_verify_project_trial_records import synthetic_fixture
synthetic_fixture(Path(os.environ['DEMO_DIR']), count=40)
print('SYNTHETIC demonstration only; no real-use evidence')
PY
python3 scripts/verify_project_trial_records.py "$DEMO_DIR/labels.csv" \
  --manifest "$DEMO_DIR/manifest.json"
python3 scripts/review_project_trials.py "$DEMO_DIR/labels.csv" \
  --manifest "$DEMO_DIR/manifest.json"
```

第一个命令的成功结果仅 `raw_metric_linkage_verified`、80 observations、`policy_changed=false`；第二个即使其余统计门禁全过也只能 `collect_verified_conditions`、证据门禁 false、`changed_policy=false`。CLI 校验失败以非零退出且无 JSON 结果，不要把文件存在、哈希吻合或 synthetic 样例成功当实际效果数据。

如果在真实的本地匿名采集流程中使用此格式，应由采集端每次分配不复用的 run_id、同步写出每条 raw 与 CSV，并冻结一致的条件/定义版本；本工具只核对声明之间一致，**不提供或假装已经存在可信采集链路**。schema 2 独立 CLI 在解析 CSV 前先检查 scope、文件类型与大小；原 review CLI 为保持兼容仍先走原 CSV 读取流程，只应对已由独立 CLI 校验过的本地匿名输入使用，不能视作不可信文件的通用沙箱。

## 回滚

在目标临时项目输入 `/learn`，选择「基线（回滚）」并确认。用另一个测试会话重跑排序探针：原顺序恢复、其他项目不变、已有学习记录仍可撤销。若问题是单条误学，使用条目撤销而不是回滚排序。两项操作不是一回事。

## V7：一次只测一个手动回合

1. 在临时项目准备固定的合成日志。在要追踪的目标正文中放一个唯一的、完整的 ASCII 词，例如 `AX91`，不要把它放在文件名、用户问题或其他记录中。不要填真实标识或敏感数据。目标为空表示该题不评召回。
2. 打开 `/learn`，选择「基线」或「反馈试用」并确认，再打开 `/learn` →「测量下一条回复」。影子不算第三个测试组。预先填入配对编号、是否应该澄清和可选标记。启用只对当前会话下一次手动发送的纯文字生效，不修改排序、学习、工具统计或模型设置。30 分钟后失效，不跨进程保留。排队插话、自动发送、编辑重发、附件、关闭记忆及换绑不会被自动归为本题。
3. 发测试问题。结束后**不要先发另一条普通消息**，打开 `/learn`，核实目标命中、选择真实结果，复制一行 CSV 到本地表格。只在主动点选时写剪贴板。文本追问也应选「追问」；成功入库的主会话 `ask_user` 强制归为追问，不统计作答时延。工具失败未向用户展示的问题不算。可随时丢弃。
4. CSV 只有上面的九列，复制的行不含表头。`hit` 指本次请求组装的自动召回片段中出现独立标记，不包括后续手动 `memory_get`、用户原文或最终答案。它不是答对率，也不是服务端实际阅读的证明。`first_text_ms` 使用单调时钟，从手动提交（有确认框时从最后确认）到首个保留的非空正文片段，含存储和并发槽等待；不含思考流和工具参数，不把失败尝试、被丢弃的截断片段算作首字，非正常完成不导出时延。只反映应用接收正文，不是屏幕绘制时刻。未发出请求的样本重测，不当作超时。
5. 在相同任务和固定条件下交替切换两组，每组重新启用一次。不要让第一组写入的新记忆影响第二组。用 `scripts/compare_project_trials.py` 检查标签完整性、两组覆盖率和差异。若需退出试用，**另行**将排序改回基线；丢弃测量不改变排序。

`ScopeValidation.kt` 是开发题，`FinalHoldout.kt` 是另一套盲测题，均为临时合成数据。可在仓库根用 `kotlinc -classpath "$JARS/json-20231013.jar" src/android/app/src/main/java/com/openminis/app/data/repository/MemoryRecall.kt scripts/intent-acceptance/FinalHoldout.kt -d /tmp/holdout.jar`，再用 `kotlin -classpath "/tmp/holdout.jar:$JARS/json-20231013.jar" com.openminis.app.conversation.FinalHoldoutKt` 输出 JSONL。明确范围题只要求 a，其他题要求 a 和 b，另计混入任一 noise 的题数。模型消歧对照应另测，固定两条证据、同一模型、交替两组顺序，不能把补齐了证据的结果称为实际检索效果。
