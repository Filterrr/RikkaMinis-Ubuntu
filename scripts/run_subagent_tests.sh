#!/bin/sh
# Compile and run the sub-agent JVM unit tests WITHOUT Gradle.
#
# Why this exists: the sub-agent subsystem's pure-logic classes are the
# guard rail for every runtime fix, but the full Android build is slow and
# CI is the only feedback loop for the Android-dependent files. This script
# compiles the PURE classes (no Context / no provider gateway) plus their
# tests, and runs them on the plain JVM — fast enough to iterate.
#
# The Android-dependent files (SubagentRunner.kt, ChatViewModel.kt) are NOT
# compilable here; they are covered by CI's "Run unit tests (full suite)"
# and by the source-grep wiring guards — which is exactly why the pure
# logic was moved out of them in the first place.
#
# Usage:  sh scripts/run_subagent_tests.sh [TestClass ...]
#         (no args = run every *Subagent*Test / Subagent*Test)

set -e

REPO=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
SRC=$REPO/src/android/app/src/main/java/com/openminis/app
TEST=$REPO/src/android/app/src/test/java/com/openminis/app
# The resolver walks from the PACKAGE root so it can read the package
# declaration out of each file.
TEST_ROOT=$REPO/src/android/app/src/test/java
OUT=$(mktemp -d /tmp/subagent-tests-out.XXXXXX)
trap 'rm -rf "$OUT"' EXIT HUP INT TERM

KOTLINC=/tmp/kotlinc/bin/kotlinc
if [ ! -x "$KOTLINC" ]; then
  echo "kotlinc not found at $KOTLINC" >&2
  exit 1
fi

# Searched in the Gradle cache first, then /tmp/jars — the sandbox's
# pre-seeded copy used by other harnesses. A cleaned Gradle cache must not
# turn a logic test into "unresolved reference: Test" noise.
jar1() {
  found=$(rg --files -uuu /root/.gradle/caches -g "$1" 2>/dev/null | head -1)
  if [ -z "$found" ] && [ -d /tmp/jars ]; then
    found=$(find /tmp/jars -maxdepth 1 -name "$1" 2>/dev/null | head -1)
  fi
  printf '%s' "$found"
}

RE2J=$(jar1 're2j-1.8.jar')
if [ -z "$RE2J" ]; then echo 'Missing re2j-1.8.jar: run Gradle dependency resolution or place it under /tmp/jars' >&2; exit 1; fi
JSON=$(jar1 'json-20231013.jar')
COR=$(jar1 'kotlinx-coroutines-core-jvm-1.9.0.jar')
SER=$(jar1 'kotlinx-serialization-core-jvm-*.jar')
SERJ=$(jar1 'kotlinx-serialization-json-jvm-*.jar')
JUNIT=$(jar1 'junit-4.13.2.jar')
HAM=$(jar1 'hamcrest-core-1.3.jar')
# [P0-artifacts] sqlite-jdbc 是 build.gradle.kts 里的 testImplementation；
# 本地 harness 必须带上它，否则 ArtifactMigrationTest 在真 SQLite 上跑的
# 断言会变成 ClassNotFoundException —— 看着像测试写错，其实是 classpath 缺。
SQLITE=$(jar1 'sqlite-jdbc-*.jar')
SLF4J=$(jar1 'slf4j-api-*.jar')

ANDROID=$(rg --files -uuu /opt/android-sdk /root/.gradle/caches /tmp/androidjar -g 'android.jar' 2>/dev/null | sort -V | tail -1)
# Offline fallback for a sandbox without the SDK; CI still resolves the real platform jar above.
if [ -z "$ANDROID" ] && [ -f /tmp/androidjar/android.jar ]; then ANDROID=/tmp/androidjar/android.jar; fi
if [ -z "$ANDROID" ]; then echo "android.jar not found" >&2; exit 1; fi

CP="$RE2J:$JSON:$COR:$SER:$SERJ:$JUNIT:$HAM:$SQLITE:$SLF4J:$ANDROID:/tmp/kotlinc/lib/kotlin-stdlib.jar:/tmp/kotlinc/lib/kotlin-stdlib-jdk8.jar:/tmp/kotlinc/lib/kotlin-stdlib-jdk7.jar"

rm -rf "$OUT"
mkdir -p "$OUT"

# ── Production sources (pure only) ───────────────────────────────────────
# Only files whose whole transitive dependency set is JVM-pure are listed
# here. A file that pulls in android.* is deliberately absent: it is
# covered by CI, not by this script.
PROD="$REPO/src/shared/core/src/main/kotlin/com/openminis/app/data/model/ThinkingLevel.kt
$REPO/src/shared/core/src/main/kotlin/com/openminis/app/tools/SubagentBudgetClock.kt
$REPO/src/shared/core/src/main/kotlin/com/openminis/app/tools/SubagentRoleLimits.kt
$REPO/src/shared/core/src/main/kotlin/com/openminis/app/tools/SubagentAllowedTools.kt
$REPO/src/shared/core/src/main/kotlin/com/openminis/core/PromptContext.kt
$REPO/src/shared/core/src/main/kotlin/com/openminis/core/AutomationPolicy.kt"
for f in \
  sandbox/offload/AccessibilityQueries.kt \
  sandbox/BundledDownloadTools.kt \
  data/TokenEstimator.kt \
  data/model/AgentToolDefinition.kt \
  data/model/LLMUsage.kt \
  data/model/LLMMessage.kt \
  data/model/AgentContentPart.kt \
  provider/RequestSanitizers.kt \
  provider/spoof/ClientSpoofProfile.kt \
  provider/spoof/ClientSpoofSettings.kt \
  tools/SubagentSkill.kt \
  tools/AgentProfile.kt \
  data/repository/SkillRetirement.kt \
  tools/SkillWriteGuard.kt \
  tools/AgentCapabilities.kt \
  tools/GlobCore.kt \
  tools/GrepCore.kt \
  tools/HtmlText.kt \
  tools/AppDataFormat.kt \
  tools/PdfPageRange.kt \
  ui/chat/PagingToolResults.kt \
  ui/chat/ChatPagingMerge.kt \
  ui/chat/ChatRetentionPolicy.kt \
  ui/chat/ProjectPromptCache.kt \
  agent/SoulStore.kt \
  agent/SystemPromptBuilder.kt \
  agent/SystemPromptAssembler.kt \
  agent/PlanModeGate.kt \
  tools/SubagentModelResolver.kt \
  tools/SubagentModelArg.kt \
  tools/SubagentGroupSpread.kt \
  tools/SubagentPlanContract.kt \
  tools/SubagentPlanGate.kt \
  tools/SubagentReportHygiene.kt \
  tools/SubagentReportDecision.kt \
  tools/SubagentReportContract.kt \
  tools/SubagentResultEnvelope.kt \
  tools/SubagentRunAssessment.kt \
  tools/SubagentResult.kt \
  tools/SubagentParentDelivery.kt \
  tools/SubagentStepOutputTrim.kt \
  tools/SubagentToolResultBatch.kt \
  tools/SubagentResume.kt \
  tools/SubagentResumeArchive.kt \
  tools/SubagentResumeArchiveStore.kt \
  tools/SubagentRoleTransfer.kt \
  tools/SubagentRunExport.kt \
  ui/subagent/SubagentDocumentOperation.kt \
  data/model/SubAgentTemplates.kt \
  tools/SubagentBudgetCalibration.kt \
  tools/SubagentHistoryBudget.kt \
  tools/SubagentHistoryRepair.kt \
  tools/SubagentExecutedCallCount.kt \
  tools/SubagentOrchestration.kt \
  tools/SubagentOrchestrationTools.kt \
  tools/SubagentApproval.kt \
  tools/SubagentScheduler.kt \
  tools/SubagentAnsiText.kt \
  tools/SubagentArtifactTruth.kt \
  tools/SubagentArtifactSize.kt \
  tools/SubagentRunRegistry.kt \
  tools/SubagentRunFormat.kt \
  tools/SubagentStackSummary.kt \
  tools/SubagentContextTokens.kt \
  tools/SubagentCheckpointFormat.kt \
  tools/SubagentRosterHint.kt \
  tools/SubagentFrontmatter.kt \
  tools/SubagentCostLedger.kt \
  tools/SubagentToolScope.kt \
  tools/SubagentMcpScope.kt \
  tools/SubagentNameKey.kt \
  tools/SubagentRoleDiagnostics.kt \
  tools/SubagentWorkingMemory.kt \
  tools/SubagentHandoff.kt \
  tools/SubagentGroupMemo.kt \
  tools/SubagentIsolation.kt \
  data/model/SubAgentDefinition.kt \
  data/ScheduledTaskStore.kt \
  scheduled/ScheduledTaskFormat.kt \
  scheduled/ScheduledRunPolicy.kt \
  tools/SubagentSourceText.kt \
  tools/SubagentStatus.kt \
  tools/SubagentSteer.kt \
  tools/SubagentErrorKind.kt \
  tools/SubagentProgress.kt \
  tools/SubagentChildTranscript.kt \
  data/session/SessionTree.kt \
  ui/chat/StopScope.kt \
  ui/sandbox/PdfPreviewMemory.kt \
  ui/sandbox/ByteBudgetLruCache.kt \
  provider/ImageBudget.kt \
  data/SessionTitleSanitizer.kt \
  ui/chat/DrawerSessionFilter.kt \
  ui/chat/DrawerProjectFilter.kt \
  ui/chat/PendingQuestionNavigation.kt \
  agent/SoulRawEdit.kt \
  workspace/MemoryRollupEngine.kt \
  tools/FileTransactions.kt \
  tools/MemoryTools.kt \
  data/repository/MemoryRecall.kt data/repository/RecallCoverage.kt data/repository/RecallLens.kt data/repository/RecallEvidence.kt data/repository/RecallClaim.kt data/repository/RecallGrounding.kt \
  data/repository/MemoryRepository.kt \
  tools/SubagentModelChoice.kt \
  backup/BackupFormat.kt \
  backup/RestoreReview.kt \
  backup/BackupCrypto.kt \
  backup/BackupBlobStore.kt \
  backup/BackupPackageReader.kt \
  backup/BackupRestoreFiles.kt \
  backup/BackupSubAgents.kt \
  backup/BackupExtendedSections.kt \
  tools/SubagentTaskFingerprint.kt \
  tools/SubagentDelegation.kt \
  tools/SubagentPartialRecovery.kt \
  notification/NotificationDecisionRouter.kt \
  notification/NotificationCuePolicy.kt \
  artifacts/ArtifactSchema.kt \
  artifacts/ArtifactModels.kt \
  data/SessionComposerDraft.kt \
  artifacts/ArtifactFileResolver.kt \
  artifacts/ArtifactPathPolicy.kt \
  artifacts/ArtifactBlobGarbageCollector.kt \
  artifacts/ArtifactBlobStore.kt \
  artifacts/ArtifactTreeScan.kt \
  artifacts/VersionDiff.kt \
  artifacts/SelectiveRollback.kt \
  artifacts/EditDraftPolicy.kt \
  artifacts/ArtifactMime.kt \
  project/ProjectSchema.kt \
  project/ProjectPolicy.kt \
  project/ProjectSkillsAllow.kt \
  workflow/WorkflowSchema.kt \
  workflow/WorkflowJsonSchema.kt \
  workflow/WorkflowCommand.kt \
  workflow/AcceptanceEngine.kt \
  workflow/WorkflowModel.kt \
  workflow/WorkflowCodec.kt \
  workflow/WorkflowRunner.kt \
  workflow/WorkflowTemplateDeletion.kt \
  workflow/SubagentStepExecutor.kt \
  data/AutoUpdatePolicy.kt \
  data/UpdateReleaseParser.kt \
  ; do
  if [ -f "$SRC/$f" ]; then PROD="$PROD $SRC/$f"; fi
done

# ── Test sources ─────────────────────────────────────────────────────────
# The SOURCE selection and the CLASS selection must agree. A file may
# declare more than one test class (SubagentRunRegistryTest.kt also
# declares SubagentSchedulerTest), so resolving a class by filename
# silently dropped the extra class from the run — a test the CI failed on
# was GREEN locally. Both sides now go through the same resolver: the
# class name maps to the file that DECLARES it, and the default run
# takes every file that declares a Subagent test class.
RESOLVER="$(dirname "$0")/resolve_test_classes.py"

if [ $# -gt 0 ]; then
  TESTS=""
  for c in "$@"; do
    f=$(python3 "$RESOLVER" --file "$TEST_ROOT" "$c") || {
      echo "test class not found: $c" >&2; exit 1;
    }
    TESTS="$TESTS $f"
  done
else
  # [fix/scheduler-test-api-after-merge] The name filter decides what to
  # RUN — but it must not decide what to COMPILE.
  #
  # The filter was applied to the SOURCE selection as well, so a test
  # file whose class was not called a Subagent test was never compiled
  # locally. `ToolOutputRedactionTest` came in with PR #80 and stayed
  # uncompiled until CI built the whole test source set, where it failed
  # to compile because the scheduler's API had changed under it.
  #
  # Compiling every test file needs the whole production tree, which this
  # script deliberately does not have — so the source selection now takes
  # the union of the Subagent tests and any test file that the CI build
  # would compile, restricted to the ones whose dependencies this script
  # already provides. `ToolOutputRedactionTest` and its wiring guard are
  # pure JVM tests over classes this script already builds, so they
  # belong here.
  TESTS=$(python3 "$RESOLVER" --files "$TEST_ROOT" | sort)
  for extra in \
    "$TEST_ROOT/com/openminis/app/tools/ToolOutputRedactionTest.kt" \
    "$TEST_ROOT/com/openminis/app/tools/ToolOutputRedactionWiringTest.kt" \
    "$TEST_ROOT/com/openminis/app/tools/AssistantQuestionSchemaTest.kt" \
    "$TEST_ROOT/com/openminis/app/ui/chat/AssistantQuestionUiContractTest.kt" \
    "$TEST_ROOT/com/openminis/app/ui/chat/PendingQuestionNavigationTest.kt" \
    "$TEST_ROOT/com/openminis/app/ui/chat/PendingQuestionBadgesContractTest.kt" \
    "$TEST_ROOT/com/openminis/app/ui/chat/AssistantQuestionTimeoutTest.kt" \
    "$REPO/src/android/app/src/test/java/com/openminis/app/tools/MemoryUpstreamGuardTest.kt" \
    "$REPO/src/android/app/src/test/java/com/openminis/app/agent/SoulStoreTest.kt" \
    ; do
    if [ -f "$extra" ]; then TESTS="$TESTS $extra"; fi
  done
fi

# The source-grep drift guards need the production tree on disk, and
# ProductionSources is a TEST helper — it lives beside the tests.
# The Android-dependent pure-ish classes: their logic is pure, but the
# FILES import android.* — so they compile against android.jar. The one
# genuinely Android-only collaborator (EnvVarRepository) is stubbed.
ANDROIDISH=""
for f in \
  data/EnvVarRedactor.kt \
  data/ContextOffload.kt \
  data/EnvVarPrivacyStore.kt \
  tools/SubagentJournalRedaction.kt \
  tools/SubagentJournalIndex.kt \
  tools/ToolOutputRedaction.kt \
  ; do
  if [ -f "$SRC/$f" ]; then ANDROIDISH="$ANDROIDISH $SRC/$f"; fi
done

# The JVM heap for kotlinc matters: adding the scheduler test class
# pushed the compile over the default heap and it died with
# "OutOfMemoryError: Java heap space" mid-analysis. 3g is comfortable on
# a 15g host and leaves room for the test JVM.
"$KOTLINC" -J-Xmx3g -nowarn -classpath "$CP" -d "$OUT" \
  -Xplugin=/tmp/kotlinc/lib/kotlinx-serialization-compiler-plugin.jar \
  $PROD $ANDROIDISH \
  "$REPO/scripts/test-stubs/EnvVarRepositoryStub.kt" \
  "$REPO/scripts/test-stubs/AppLoggerStub.kt" \
  "$REPO/scripts/test-stubs/RStub.kt" $TESTS "$TEST/ProductionSources.kt"

# ── Run ──────────────────────────────────────────────────────────────────
# The class list is derived from the DECLARED class names, not the file
# names. A file may declare more than one test class (SubagentRunRegistryTest.kt
# also declares SubagentSchedulerTest), and resolving by filename silently
# dropped the extra class from the run — so a test the CI failed on was
# GREEN locally. That is the worst kind of gap: it hides a failure exactly
# when the failure is real.
if [ $# -gt 0 ]; then
  CLASSES=""
  for c in "$@"; do
    resolved=$(python3 "$RESOLVER" "$TEST_ROOT" "$c") || {
      echo "test class not found: $c" >&2
      exit 1
    }
    CLASSES="$CLASSES $resolved"
  done
else
  CLASSES=$(python3 "$RESOLVER" --all "$TEST_ROOT")
fi

java -cp "$OUT:$CP" org.junit.runner.JUnitCore $CLASSES
