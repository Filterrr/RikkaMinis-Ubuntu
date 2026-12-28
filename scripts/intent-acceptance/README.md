# Upgrade from #776: project lesson storage

`src/android/app/src/androidTest/assets/lessons-776.b64` is a synthetic L2 file produced with the #776 writer (`e51fadab0dc50a3684709afabdb28589e0f047aa`), not an export of anyone's settings. It belongs to the test APK only. To read it in a separate JVM using the original source, run from the repository root (Java 17, Kotlin 2.1, `JARS` as for `scripts/test-turn-intent-jvm.sh`):

```sh
KOTLINC=kotlinc JARS=/tmp/jars sh scripts/intent-acceptance/fixture.sh
```

The old commit must be in local git history. `--generate` is for creating a missing fixture, never for overwriting it. Version and confirmation identifiers are random. On a disposable test device or emulator with the project's Android build dependencies configured, run:

```sh
cd src/android
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.openminis.app.conversation.ProjectLessonStorageInstrumentedTest,com.openminis.app.conversation.ProjectUpgrade776Test
```

Expect 14 tests, none ignored. This command installs debug and test packages; do not point it at a user's everyday device. Both suites use fresh per-test storage. The old writer, test DB, and results are not part of the production APK. Compiling the instrumentation sources alone does not run these tests.

Regression control: run the same tests with only `ProjectLessons.kt` and `ProjectLessonDatabase.kt` taken from `8be280a` (#779) in a separate checkout. `firstImportRolledBackByCallerCanRetryFromOriginalBytes` and `nestedFirstWriteKeepsOldBytesUntilOutermostCommitIsKnown` should expose the premature cleanup. An ordinary committed read must still remove the file, and a subsequent read must prefer committed withdrawals over stale file contents. No new schema version or downgrade support is implied.

## V8 中文问句检索回放

在仓库根目录，使用 JDK 17、Kotlin 2.1 和 `json-20231013.jar`。本地历史须包含 `342e588` (#782)。命令仅在临时目录写虚构日志，不读用户项目，不调用模型，不安装 APK。

```sh
KOTLIN_HOME=/path/to/kotlinc JARS=/path/to/jars CHECKS=/tmp/question-replay \
  sh scripts/intent-acceptance/replay-questions.sh
```

- `ScopeValidation.kt` 和 `FinalHoldout.kt` 都已用于 V8 开发，不能再称为 V8 盲测。`SealedCases.jsonl` 是单独封存的 24 题，在 V8 生产代码冻结后首次打开；后续调整也应另换盲测题。
- 每题 4 条事实：A、B、同主题错误属性、异主题近邻。新题轮换日志位置 4 次，只把第一次的结果用于评分，其余仅检查选择集合是否稳定。四次不是四个独立样本。题型和标签都不输入检索器。
- `retrieval.csv` 中 `required`：明确题需 A，其余需 A+B；`noise`：任一干扰进入正文；`clean`：所需齐、无干扰，且明确题无多余 B。只计标记是否进入正文，不评估答案。只在固定语料上使用子串评分，各值应仅出现在对应事实中。
- 另测生成时，固定双证据只衡量提示效果。用实际检索片段时，空召回保持为空，不能补齐、删噪或调序。分别记录有效提问、明确题和列举题答全、误追问。只有指出不一致而没有请用户确认，不算提问。单模型合成结果不是用户统计或真机首字延迟。
- 当前启发式不做通用语义推理。两条分项描述措辞不一时可能只返回一条；在近义动作和相邻属性上仍可能混入错误记录。请同时看 `required` 和 `clean`，不要仅根据该测试扩大试用。

## V10.2 单行证据对齐（实验分支）

只改中文短问句的自动召回。不把历史日志视为指令。按项目和撤回条件过滤完整条目之后，在一行内验证对象、字面型号、单位和关系。对范围及同条件下的冲突只添加固定的条件式提醒；保留已有双项缺失标注及 UTF-8 总预算。未启用模型时是确定性的启发式，不是通用蕴含模型。换行表格、非标准单位、极短主体、未识别的改写、跨字段引用可能漏召或错配。同主题的其他行可能揭示查询中缺失的限定词，也可能过度过滤。BGE 为可选本地实验，默认关闭。

V10 基准树 `ce6be61143e43169b88c1f3bdb3f9b833dc1fa05` 从 #784 补丁重放并校验；没有可重放的 V10.1 源树，不能在 F 上报告 V10.1 的结果。`replay-hybrid.sh` 也固定读取原始 V10 树，拒绝错标当前源码。两份脚本要求本地 Git 对象库有该树（完整克隆本分支）。

将独立实验材料包内的 `blind/F.jsonl` 复制到空目录 `CHECKS`，从仓库根运行，需 JDK 17、Kotlin 2.1、`json-20231013.jar`、Maven Central 的 ONNX Runtime 1.22.0 JVM 版。Android AAR 不可替代 JVM jar。

```sh
KOTLIN_HOME=/path/to/kotlinc JARS=/path/to/jars ORT_JAR=/path/to/onnxruntime-1.22.0.jar \
  CHECKS=/absolute/path/to/cases sh scripts/intent-acceptance/replay-alignment.sh
```

驱动只把问题和单个混排的合成日志传入召回。四组均使用相同的 75 题；主种子 784、1019 只复核集合稳定。完整记录集合严格相等才算对，明确题取第一条，范围、冲突和列举取前两条，无答案不取。输出 `cases.csv` 和 `summary.json`。默认候选需严格超过基线且至少 45/75，无答案至少 12/15，可答题干净及必要命中不退，集合稳定 75/75。脚本成功只代表实验运行完，须查看 `accepted`。不推断回答质量或真机延迟。开封后的 F 仅作回归使用。
