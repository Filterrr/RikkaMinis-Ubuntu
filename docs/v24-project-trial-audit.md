# V22 原始记录与导出审计

Linux、Python 3.10+ 标准库。只在私有、无链接、无人并发写入的静态目录操作。只读，不安装 APK，不接触对话、模型或网络。

## 合成复现

先按 [V22 手册](v22-local-trial-notebook.md) 的最小演示运行到 `export`，在同一 shell 接着执行。这里的 a、b 来自 `example(1)` 的虚构构建常量，不代表任何实际文件。

```sh
python3 -B scripts/audit_project_trials.py "$DIR/demo" "$DIR/demo-export" \
  --plan "$PIN" --source-commit "$(printf '%040d' 0 | tr 0 a)" \
  --apk-sha256 "$(printf '%064d' 0 | tr 0 b)"
python3 -B -m unittest discover -s scripts -p 'test_audit_project_trials.py' -v
```

应得 `locally_consistent_only`、`last: null`、`approved: false`。测试还包括：重算全部导出摘要但与原始行不符、相同 CSV 不同轮次、重算票据后时间重叠、异常缺行，以及故意声明为 `real` 的纯合成样本。

## 获准后核对独立材料

登记时把 `plan_sha256` 收据在记录目录外另行固定保管；从独立构建记录取得完整提交号（40 或 64 位小写十六进制）和待核对的同一 APK。**不要**从 plan、labels、manifest、report 反取期望值。示例变量均须由操作者提供：

```sh
python3 -B scripts/audit_project_trials.py "$BOOK" "$BOOK-export" \
  --plan "$RETAINED_PIN" --source-commit "$BUILD_COMMIT" --apk "$LOCAL_APK"
```

`--apk` 流式测量非空普通文件（上限 1 GiB）；也可改为 `--apk-sha256 "$INDEPENDENT_SHA256"`，传入独立实测值。工具先对原登记字节和构建声明，再按计划回放开跑顺序、唯一轮次、时间窗、票据与九列实录。从实录重算并逐字节核对 V22 的 labels、raw、manifest、report，再沿用原有审查口径。改格式或版本不一致也会失败。

- 退出 0 只表示本地一致；1 表示缺失、异常或不可读，查看 `stage` 与已检查目录的槽位计数；2 为参数错误。保留原目录和失败结果，不补造、不删异常、不择优重测。未通过不出指标。
- `metrics` 为全量，`first` / `last` 按登记顺序分前后半（奇数前半多一对）。看答复中纠正率、明确任务误追问率、有目标任务召回标记命中率、双答复配对首字 p50/p95，并核对分母、未答和必要追问。差值为反馈减基线；无分母为 null。分期可能混入任务构成差异，仅作描述，不是稳定性证明。小样本汇总也应限制分享。
- 外部来源独立性、提交与 APK 的生成关系、实际运行版本、时间、人员、模型、条件和判分均无法认证。原始行也是人工输入，整体重写仍可能自洽。`synthetic` 与声明 `real` 均不批准，不改变 `evidence_ok`、策略或推广门槛。
