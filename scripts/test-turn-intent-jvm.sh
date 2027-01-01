#!/bin/sh
# Run from the repository root. JARS contains JUnit 4.13.2, Hamcrest 1.3,
# JSON 20231013, kotlinx serialization core/json 1.7.3 and coroutines-core-jvm 1.9.0.
set -eu
KOTLINC=${KOTLINC:-kotlinc}
JARS=${JARS:-/tmp/jars}
KOTLIN_HOME=$(CDPATH='' cd -- "$(dirname "$(command -v "$KOTLINC")")/.." && pwd)
BUILD=$(mktemp -d)
trap 'rm -r "$BUILD"' EXIT
P=src/android/app/src/main/java/com/openminis/app
T=src/android/app/src/test/java/com/openminis/app
CP="$JARS/junit-4.13.2.jar:$JARS/hamcrest-core-1.3.jar:$JARS/json-20231013.jar:$JARS/kotlinx-serialization-core-jvm-1.7.3.jar:$JARS/kotlinx-serialization-json-jvm-1.7.3.jar"
CP="$CP:$JARS/kotlinx-coroutines-core-jvm-1.9.0.jar"
CP="$CP:$JARS/sqlite-jdbc-3.45.1.0.jar:$JARS/slf4j-api-2.0.13.jar:$JARS/slf4j-nop-2.0.13.jar"
# Platform annotations/logging and unrelated OAuth/model catalogue dependencies
# are stubbed. The policy, prompt cache and message codecs are production code.
cat > "$BUILD/Room.kt" <<'EOF'
package androidx.room
annotation class Dao
annotation class Query(val value: String)
annotation class Insert(val onConflict: Int)
object OnConflictStrategy { const val ABORT = 3 }
annotation class Entity(val tableName: String, val foreignKeys: Array<ForeignKey> = [], val indices: Array<Index> = [])
annotation class Index(val value: Array<String>, val unique: Boolean = false, val name: String = "")
annotation class ColumnInfo(val name: String)
annotation class PrimaryKey
annotation class ForeignKey(val entity: kotlin.reflect.KClass<*>, val parentColumns: Array<String>, val childColumns: Array<String>, val onDelete: Int) {
    companion object { const val CASCADE: Int = 5 }
}
EOF
printf "package androidx.compose.runtime\nannotation class Stable\n" > "$BUILD/Compose.kt"
cat > "$BUILD/OAuth.kt" <<'EOF'
package com.openminis.app.provider.antigravity
import com.openminis.app.data.model.LLMModel
object AntigravityOAuth { val FALLBACK_MODELS: List<LLMModel> = emptyList() }
EOF
cat > "$BUILD/Subagent.kt" <<'EOF'
package com.openminis.app.tools
object SubagentSkill {
    const val PARENT_EXTEND_MAX_MINUTES_PER_CALL = 30
    const val PARENT_EXTEND_MAX_TOTAL_MINUTES = 120
}
EOF
printf 'package android.content\nclass Context { val filesDir: java.io.File get() = error("test context has no app files"); fun getString(id: Int): String = id.toString() }\n' > "$BUILD/Context.kt"
cat > "$BUILD/Log.kt" <<'EOF'
package android.util
object Log {
    fun i(tag: String, message: String) = 0
    fun e(tag: String, message: String, error: Throwable) = 0
}
EOF
"$KOTLINC" -jvm-target 17 -Xplugin="$KOTLIN_HOME/lib/kotlinx-serialization-compiler-plugin.jar" -classpath "$CP" -d "$BUILD/test.jar" \
  "$P/conversation/WorkingMemory.kt" "$P/conversation/ContextCompactor.kt" "$P/data/ContextPolicy.kt" "$P/data/TokenEstimator.kt" \
  "$T/conversation/WorkingMemoryTest.kt" "$T/conversation/WorkingMemoryTrustTest.kt" \
  "$BUILD/Log.kt" "$P/agent/SoulRawEdit.kt" "$P/agent/SoulStore.kt" "$P/data/ContextOffload.kt" \
  "$P/tools/FileTransactions.kt" "$P/tools/MemoryTools.kt" \
  "$P/workspace/MemoryRollupEngine.kt" "$P/workspace/MemoryRollupRunner.kt" \
  "$P/data/repository/MemoryRecall.kt" "$P/data/repository/RecallCoverage.kt" "$P/data/repository/RecallLens.kt" "$P/data/repository/RecallEvidence.kt" "$P/data/repository/RecallClaim.kt" "$P/data/repository/RecallGrounding.kt" "$P/data/repository/MemoryRepository.kt" \
  "$P/data/repository/MemoryLifecycle.kt" "$P/data/repository/MemoryLifecycleJson.kt" "$P/data/repository/MemoryRecord.kt" "$T/data/repository/MemoryLifecycleTest.kt" \
  "$P/backup/MemoryBackup.kt" "$T/backup/MemoryBackupTest.kt" "$P/tools/MemoryMetadataWriteGuard.kt" \
  "$P/ui/chat/MemoryLifecycleState.kt" "$T/ui/chat/MemoryLifecycleStateTest.kt" \
  "$P/ui/chat/ComposerInputEffects.kt" "$T/ui/chat/ComposerInputEffectsTest.kt" \
  "$P/data/repository/RecallRelation.kt" "$P/data/repository/RecallValidity.kt" "$P/data/repository/RecallPrice.kt" "$T/data/repository/RecallRelationTest.kt" "$T/data/repository/RecallQualifierSafetyTest.kt" \
  "$T/data/repository/RecallAssertionIsolationAuditTest.kt" "$T/data/repository/RecallMultiClauseTest.kt" \
  "$P/data/repository/RecallSourceNotes.kt" "$T/data/repository/RecallSourceV20Test.kt" "$T/data/repository/RecallSourceRepairTest.kt" \
  "$T/data/repository/RecallFileWindowTest.kt" "$T/data/repository/RecallPreparationTest.kt" \
  "$T/data/repository/RecallSourceSafetyV19Test.kt" "$T/data/repository/RecallValidityV19Test.kt" \
  "$T/data/repository/MemoryRepositoryTest.kt" "$T/data/repository/MemoryRecallTest.kt" "$T/data/repository/HybridRecallTest.kt" "$T/data/repository/RecallEvidenceTest.kt" "$T/data/repository/RecallClaimTest.kt" "$T/data/repository/TaskMemoryV5Test.kt" "$T/data/repository/ProjectMemoryTest.kt" \
  "$T/workspace/MemoryRollupEngineTest.kt" "$T/workspace/MemoryRollupRunnerTest.kt" "$T/tools/MemoryUpstreamGuardTest.kt" \
  "$P/conversation/ProjectTrial.kt" "$T/conversation/ProjectTrialTest.kt" "$T/conversation/TrialBoundaryTest.kt" "$T/conversation/TrialDecisionTest.kt" "$T/conversation/TrialGestureTest.kt" \
  "$T/conversation/ProjectLessonsTest.kt" "$T/conversation/OptionReferenceTest.kt" "$T/conversation/ProjectRankingRollbackTest.kt" \
  "$BUILD/Context.kt" scripts/test-stubs/RStub.kt "$P/tools/SubagentNameKey.kt" \
  "$BUILD/OAuth.kt" "$BUILD/Subagent.kt" "$P/backup/BackupFormat.kt" "$P/data/model/SubAgentDefinition.kt" \
  "$BUILD/Compose.kt" scripts/test-stubs/AppLoggerStub.kt "$P/agent/ToolLoopDetector.kt" "$P/tools/SubagentOrchestrationTools.kt" \
  "$P/data/model/AgentToolDefinition.kt" "$P/data/model/LLMUsage.kt" "src/shared/core/src/main/kotlin/com/openminis/app/data/model/LLMModel.kt" "src/shared/core/src/main/kotlin/com/openminis/app/data/model/ThinkingLevel.kt" \
  "$P/data/model/ModelContextWindowHeuristic.kt" "$P/data/model/ProviderCredentialMeta.kt" "$P/data/model/ProviderConfig.kt" "$P/provider/workbuddy/WorkBuddyConstants.kt" \
  "$BUILD/Room.kt" scripts/p1-regression/LessonRoomStub.kt scripts/p1-regression/ReplyRoomStub.kt "$P/data/db/MessageEntity.kt" "$P/data/db/ChatSessionEntity.kt" \
  "$P/data/model/ContentPart.kt" "$P/data/model/AgentContentPart.kt" "$P/data/model/LLMMessage.kt" \
  "$P/data/SessionTitleSanitizer.kt" "$P/tools/SubagentModelResolver.kt" \
  "$P/ui/chat/ChatViewModelUtils.kt" "$P/ui/chat/ChatMessageJson.kt" "$P/ui/chat/ChatViewModelMessageParser.kt" \
  "$P/conversation/ReferenceGate.kt" "$T/conversation/ReferenceGateTest.kt" "$T/conversation/ContextOptionTest.kt" \
  "$P/conversation/TaskRevision.kt" "$P/conversation/TaskPlan.kt" "$P/conversation/TaskFrame.kt" "$P/conversation/TaskCheckpoint.kt" "$P/conversation/TaskReceipts.kt" "$P/tools/TodoStore.kt" \
  "$P/conversation/TurnIntent.kt" "$P/conversation/TaskFocus.kt" "$P/ui/chat/ProjectPromptCache.kt" \
  "$P/conversation/ProjectMemorySpace.kt" "$P/conversation/ProjectLessons.kt" "$P/conversation/ProjectMeanings.kt" "$P/conversation/ProjectRecordBindings.kt" "$P/conversation/ProjectRanking.kt" "$P/conversation/ProjectExperience.kt" "$T/conversation/ProjectExperienceTest.kt" "$T/conversation/ProjectCrossTaskExperienceTest.kt" "$T/conversation/ProjectAnalysisWorkflowTest.kt" "$T/conversation/AnalysisOrderTest.kt" "$P/conversation/OptionReference.kt" \
  "$T/conversation/ProjectMeaningInheritanceTest.kt" "$T/data/repository/ProjectMeaningRecallTest.kt" "$T/data/repository/RecordBindingTest.kt" "$T/data/repository/BindingRepairTest.kt" \
  "$P/conversation/ProjectReplies.kt" "$P/conversation/ProjectPreferences.kt" "$P/conversation/ProjectActions.kt" "$P/conversation/CorrectionLink.kt" "$P/conversation/AnalysisOrder.kt" "$P/conversation/AnalysisOrderMiner.kt" "$P/conversation/ProjectStyle.kt" "$T/conversation/ProjectStyleTest.kt" "$T/conversation/ProjectPreferencesTest.kt" \
  "$P/data/db/ProjectDao.kt" "$P/data/db/ProjectEntity.kt" "$P/conversation/ProjectResume.kt" \
  "$T/conversation/ProjectResumeTest.kt" "$T/conversation/ProjectResumeSqlTest.kt" \
  "$P/conversation/PendingTurnQueue.kt" "$P/ui/chat/SanitizeAgentHistory.kt" \
  "src/shared/core/src/main/kotlin/com/openminis/core/PromptContext.kt" \
  "src/shared/core/src/test/kotlin/com/openminis/core/PromptContextTest.kt" \
  "$T/agent/PromptContextCompatibilityTest.kt" \
  "$P/agent/SystemPromptAssembler.kt" "$P/agent/PlanModeGate.kt" \
  "$T/ProductionSources.kt" "$T/conversation/TurnIntentTest.kt" "$T/ui/chat/ProjectPromptCacheTest.kt" \
  "$T/conversation/ProjectRepliesTest.kt" "$T/conversation/ProjectActionsTest.kt" \
  "$T/conversation/ProjectBusinessPreferencesTest.kt" "$T/conversation/ProjectBusinessPreferenceActionsTest.kt" "$T/conversation/ProjectPreferenceWiringTest.kt" "$T/conversation/ProjectSubmitWiringTest.kt" \
  "$T/conversation/TaskAmendmentTest.kt" "$T/conversation/RevisionRiskTest.kt" "$T/conversation/TaskPlanTest.kt" "$T/conversation/TaskCheckpointTest.kt" "$T/conversation/TaskFocusTest.kt" "$T/conversation/PendingTurnQueueTest.kt" \
  "$P/conversation/SemanticTurnHint.kt" "$P/data/model/LLMStreamChunk.kt" "$T/conversation/SemanticTurnHintTest.kt" \
  "$T/ui/chat/ChatMessageJsonTest.kt" "$T/ui/chat/ChatViewModelMessageParserTest.kt" \
  "$T/agent/SystemPromptAssemblerTest.kt" "$T/agent/SystemPromptAssemblerWiringTest.kt" \
  "$T/agent/PlanModeGateTest.kt" "$T/agent/PlanModeWiringTest.kt" "$T/project/ProjectStoreTest.kt" \
  "$P/conversation/TaskClarification.kt" "$T/conversation/TaskClarificationTest.kt" \
  "$P/conversation/ProjectRecovery.kt" "$T/conversation/ProjectRecoveryTest.kt" \
  "$P/conversation/ProjectTransfer.kt" "$T/conversation/ProjectTransferTest.kt" \
  "$T/conversation/LearningClosureTest.kt" "$T/conversation/OptionCorrectionTest.kt" "$T/data/repository/BindingReapprovalTest.kt" \
  "$T/conversation/ProjectFeedbackIsolationTest.kt" "$T/conversation/ProjectCorrectionGrammarTest.kt" "$T/conversation/CorrectionPhraseTest.kt" "$T/conversation/CorrectionLinkTest.kt" \
  "$T/tools/SubagentMasterSwitchTest.kt"
# Match Gradle's test JVM, including coroutine stack-trace recovery.
java -ea -cp "$BUILD/test.jar:$CP:$KOTLIN_HOME/lib/kotlin-stdlib.jar" org.junit.runner.JUnitCore \
  com.openminis.app.conversation.WorkingMemoryTest com.openminis.app.conversation.WorkingMemoryTrustTest \
  com.openminis.app.data.repository.RecallRelationTest com.openminis.app.data.repository.RecallQualifierSafetyTest \
  com.openminis.app.data.repository.RecallAssertionIsolationAuditTest com.openminis.app.data.repository.RecallMultiClauseTest \
  com.openminis.app.data.repository.RecallSourceV20Test com.openminis.app.data.repository.RecallSourceRepairTest \
  com.openminis.app.data.repository.RecallFileWindowTest com.openminis.app.data.repository.RecallPreparationTest \
  com.openminis.app.data.repository.RecallSourceSafetyV19Test com.openminis.app.data.repository.RecallValidityV19Test \
  com.openminis.app.data.repository.MemoryRepositoryTest com.openminis.app.data.repository.MemoryRecallTest com.openminis.app.data.repository.HybridRecallTest com.openminis.app.data.repository.RecallEvidenceTest com.openminis.app.data.repository.RecallClaimTest com.openminis.app.data.repository.TaskMemoryV5Test \
  com.openminis.app.data.repository.ProjectMemoryTest com.openminis.app.data.repository.MemoryLifecycleTest com.openminis.app.ui.chat.MemoryLifecycleStateTest com.openminis.app.tools.MemoryUpstreamGuardTest \
  com.openminis.app.workspace.MemoryRollupEngineTest com.openminis.app.workspace.MemoryRollupRunnerTest \
  com.openminis.app.backup.MemoryBackupTest \
  com.openminis.app.conversation.ProjectTrialTest com.openminis.app.conversation.TrialBoundaryTest com.openminis.app.conversation.TrialDecisionTest com.openminis.app.conversation.TrialGestureTest \
  com.openminis.app.conversation.ProjectRecoveryTest \
  com.openminis.app.conversation.ProjectTransferTest \
  com.openminis.app.conversation.LearningClosureTest com.openminis.app.conversation.OptionCorrectionTest com.openminis.app.data.repository.BindingReapprovalTest \
  com.openminis.app.conversation.ProjectLessonsTest com.openminis.app.conversation.OptionReferenceTest com.openminis.app.conversation.ProjectRankingRollbackTest com.openminis.app.conversation.ProjectExperienceTest com.openminis.app.conversation.ProjectCrossTaskExperienceTest com.openminis.app.conversation.ProjectAnalysisWorkflowTest com.openminis.app.conversation.AnalysisOrderTest com.openminis.app.conversation.ProjectStyleTest \
  com.openminis.app.conversation.ProjectMeaningInheritanceTest com.openminis.app.data.repository.ProjectMeaningRecallTest com.openminis.app.data.repository.RecordBindingTest com.openminis.app.data.repository.BindingRepairTest \
  com.openminis.app.conversation.TaskClarificationTest com.openminis.app.conversation.ProjectFeedbackIsolationTest com.openminis.app.conversation.ProjectCorrectionGrammarTest com.openminis.app.conversation.CorrectionPhraseTest com.openminis.app.conversation.CorrectionLinkTest \
  com.openminis.app.tools.SubagentMasterSwitchTest \
  com.openminis.app.conversation.TurnIntentTest \
  com.openminis.app.conversation.ProjectResumeTest com.openminis.app.conversation.ProjectResumeSqlTest \
  com.openminis.app.conversation.ProjectRepliesTest com.openminis.app.conversation.ProjectActionsTest com.openminis.app.conversation.ProjectPreferencesTest \
  com.openminis.app.conversation.ProjectBusinessPreferencesTest com.openminis.app.conversation.ProjectBusinessPreferenceActionsTest com.openminis.app.conversation.ProjectPreferenceWiringTest com.openminis.app.conversation.ProjectSubmitWiringTest \
  com.openminis.app.conversation.ReferenceGateTest com.openminis.app.conversation.ContextOptionTest \
  com.openminis.app.conversation.TaskAmendmentTest com.openminis.app.conversation.RevisionRiskTest com.openminis.app.conversation.TaskPlanTest com.openminis.app.conversation.TaskCheckpointTest com.openminis.app.conversation.TaskFocusTest com.openminis.app.conversation.SemanticTurnHintTest \
  com.openminis.app.conversation.PendingTurnQueueTest \
  com.openminis.app.ui.chat.ComposerInputEffectsTest \
  com.openminis.app.ui.chat.ProjectPromptCacheTest \
  com.openminis.app.ui.chat.ChatMessageJsonTest \
  com.openminis.app.ui.chat.ChatViewModelMessageParserTest \
  com.openminis.core.PromptContextTest \
  com.openminis.app.agent.PromptContextCompatibilityTest \
  com.openminis.app.agent.SystemPromptAssemblerTest \
  com.openminis.app.agent.SystemPromptAssemblerWiringTest \
  com.openminis.app.agent.PlanModeGateTest \
  com.openminis.app.agent.PlanModeWiringTest \
  com.openminis.app.project.ProjectStoreTest
