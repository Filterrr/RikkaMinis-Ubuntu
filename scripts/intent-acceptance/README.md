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
