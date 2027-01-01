#!/bin/sh
set -eu
HERE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
REPO=$(CDPATH= cd -- "$HERE/../.." && pwd)
SRC=$REPO/src/android/app/src/main/java/com/openminis/app
KOTLIN_HOME=${KOTLIN_HOME:-/tmp/kotlinc}
JAVA_HOME=${JAVA_HOME:-/tmp/rma/jre}
export JAVA_HOME
PATH="$JAVA_HOME/bin:$PATH"; export PATH
OUT=$(mktemp -d "$HERE/.build.XXXXXX")
trap 'rm -rf "$OUT"' EXIT HUP INT TERM
CP=$(find /tmp/jars -maxdepth 1 -name '*.jar' | sort | paste -sd: -)
CP="$CP:/tmp/androidjar/android.jar:$KOTLIN_HOME/lib/kotlin-stdlib.jar:$KOTLIN_HOME/lib/kotlin-stdlib-jdk8.jar"
PROD="$REPO/src/shared/core/src/main/kotlin/com/openminis/app/data/model/LLMModel.kt $REPO/src/shared/core/src/main/kotlin/com/openminis/app/data/model/ThinkingLevel.kt
$REPO/src/shared/core/src/main/kotlin/com/openminis/app/tools/SubagentBudgetClock.kt
$REPO/src/shared/core/src/main/kotlin/com/openminis/app/tools/SubagentRoleLimits.kt"
for f in "$SRC"/tools/Subagent*.kt; do
  case "$f" in */SubagentRoleTransfer.kt|*/SubagentRoleDiagnostics.kt) continue ;; esac
  PROD="$PROD $f"
done
for f in data/TokenEstimator.kt data/EnvVarRedactor.kt data/EnvVarPrivacyStore.kt \
  data/model/AgentContentPart.kt data/model/AgentToolDefinition.kt data/model/LLMMessage.kt \
  data/model/LLMUsage.kt data/model/LLMStreamChunk.kt data/model/LLMError.kt \
  data/model/LLMMediaAttachment.kt agent/ToolLoopDetector.kt \
  tools/AgentProfile.kt tools/AgentCapabilities.kt tools/SkillWriteGuard.kt tools/ToolExecutionResult.kt \
  tools/ToolBatchExecutor.kt tools/ToolConcurrencyPolicy.kt tools/ToolOutputRedaction.kt tools/PatchEngine.kt \
  tools/ToolCallPreflight.kt notification/NotificationDecisionRouter.kt \
  provider/RequestSanitizers.kt sandbox/offload/ModelExecutionStreamException.kt; do
  if [ -f "$SRC/$f" ]; then PROD="$PROD $SRC/$f"; fi
done
"$KOTLIN_HOME/bin/kotlinc" -J-Xmx2g -nowarn -classpath "$CP" -d "$OUT" \
  -Xplugin="$KOTLIN_HOME/lib/kotlinx-serialization-compiler-plugin.jar" \
  $PROD "$REPO/scripts/test-stubs/AppLoggerStub.kt" "$REPO/scripts/test-stubs/EnvVarRepositoryStub.kt" "$HERE"/*.kt
java -Dharness.workDir="$OUT" -cp "$OUT:$CP" com.openminis.app.tools.SubagentNoTokenRunnerHarnessKt
