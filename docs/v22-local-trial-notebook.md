# V22 配对测量记录本（独立离线工具）

用途：把应用 `/learn` →「测量下一条回复」**由操作者主动导出的九列 CSV**，按预先登记的任务和条件逐条保存。记录本不访问应用、剪贴板、消息或网络，不启用任何策略。它只比较**同一 APK** 上的基线排序和反馈试用排序，不用于比较两个 APK。运行环境为 Linux、Python 3.10+ 标准库。

## 先用合成数据检查安装

在含 `scripts` 子目录的根目录执行。两项均不调用模型、不需要移动设备。

```sh
python3 -B -m unittest discover -s scripts -p 'test_collect_project_trials.py' -v
python3 -B -m unittest discover -s scripts -p 'test_*project_trial*.py'
```

14 个新增测试包括 40 个刻意构造的理想配对。即使这些数字很好，结论仍为 `collect_verified_conditions`，不是用户效果，更不自动切换策略。

下面是一种最小演示。只在临时目录写合成数据，不将笔记本放在仓库或同步目录。两个 0 毫秒是演示占位，不是实测时延。

```sh
set -eu
DIR=$(mktemp -d)
TOOL=scripts/collect_project_trials.py
python3 -B - "$DIR/spec.json" <<'PY'
import json,sys
sys.path.insert(0,'scripts')
from test_collect_project_trials import example
with open(sys.argv[1],'x') as f: json.dump(example(1), f)
PY
python3 -B "$TOOL" register "$DIR/demo" "$DIR/spec.json" > "$DIR/receipt.json"
PIN=$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["plan_sha256"])' "$DIR/receipt.json")
for ARM in baseline feedback; do
  python3 -B "$TOOL" status "$DIR/demo" --plan "$PIN"
  python3 -B "$TOOL" start "$DIR/demo" --plan "$PIN"
  printf '1,%s,0,0,1,0,1,1,0\n' "$ARM" | python3 -B "$TOOL" record "$DIR/demo" --plan "$PIN"
done
python3 -B "$TOOL" export "$DIR/demo" --plan "$PIN"
python3 -B scripts/verify_project_trial_records.py "$DIR/demo-export/labels.csv" --manifest "$DIR/demo-export/manifest.json"
```

## 后续获准的设备试验

1. **先登记，后测量**。只在隔离的测试设备和临时项目操作，不覆盖生产安装或拿真实对话做素材。先独立确定任务文本、歧义、是否有目标、结果定义、测试顺序、标注者和异常中止标准。把非敏感、匿名化的任务版本和条件摘要写入 `spec.json`。不要对低熵隐私内容直接散列。示例生成器只用于 synthetic；不要把示例改称真实观测。
2. 规格字段必须恰好是：`data_kind`（`synthetic` 或操作者声明的 `real`）、`build`（`source_commit` 和 `apk_sha256`）、`conditions`（`provider` 如 p1、`model` 如 m1、`device` 如 d1，以及 `prompt_sha256`、`sampling_sha256`、`tools_sha256`）、`rater` 如 r1、`outcome_definition_sha256`、`tasks`。每个任务只有 `task_sha256`（唯一）、`ambiguous`、`has_target`（整数 0/1）；编号从 1 起按列表次序。最多 400 对。标识符仅前缀加 1–6 位数字。摘要为 64 位小写十六进制，提交为 40 或 64 位。不要放真实设备编号、任务和回答正文、项目/会话 ID、令牌或文件名。
3. 在自有、非共享、非链接的私有父目录下选一个尚不存在的子目录。`register` 创建登记，单独保管 `plan_sha256` 和原始规格。声明 `real` 还须显式传 `--ack-manual-real`，这不等于身份认证或真实使用许可。评估只比排序，模型、工具、设备、基础提示、采样、初始日志和已确认样本必须保持一致。不要把软件升级和排序开关混作一个因素。
4. `status` 检查下一项，奇数对先 baseline、偶数对先 feedback。`start` **在手动发送之前**记录一次独立运行编号与开始时间。应用中应核实开关、测量编号和预标注，无排队、无附件。完成后由人评定实际结果，主动复制单条 CSV，用 `record` 从标准输入读入。不能带表头或多行；答复才允许首字延迟，时延来自应用的单调时钟，不能用记录本的外部计时替代。未发生的运行不要补造，遇中断保留原记录并按预定规则报告；不通过选择性重测去掉失败。试验结束后由人明确恢复基线。
5. `export` 仅在全部配对齐全时创建新同级 `目录名-export`，含 `labels.csv`、`raw/`、`manifest.json`、`report.json`，不覆写。保留原始 `plan.json`、`*-start.json`、`*-row.json` 和独立收据。以 `report.json` 写出且命令成功为准。单次不得超过 24 小时，整个登记窗口 90 日。若写入失败保留原目录，不重复覆盖。CLI 不回显行数据。
6. 查看 `metrics` 的纠正率、误追问率、召回标记命中率与双方都有答复的首字 p50/p95；也看未答与必要追问。现有脚本的最低覆盖是 30 个明确任务、10 个需追问任务、10 个有目标任务、20 对有时延任务；交叉计数，不代表样本有代表性。详细定义见 `docs/project-feedback-trials.md`。

**证据界限**：`raw/` 是手动提交的原始九列行加声明条件派生的 schema 2 记录，并非设备独立签发的原始事件。标签和条件复核只能发现不一致，不能证明是谁、何时、在何设备用哪个模型做过测试；本地有写权限的人仍可重写记录。本工具不提供第三方可信时间、盲标认证或恶意并发写防护，不更改原审查器的 `evidence_ok=False`。这套工具与 Android APK 分离，不能宣称已完成真实用户收益验证。
