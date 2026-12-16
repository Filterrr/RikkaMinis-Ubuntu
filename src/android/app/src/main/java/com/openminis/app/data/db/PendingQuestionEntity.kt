package com.openminis.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.openminis.app.tools.AskUserStep
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

@Entity(
    tableName = "pending_questions",
    indices = [Index(value = ["session_id", "status"]), Index(value = ["tool_use_id"], unique = true)],
)
data class PendingQuestionEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "session_id") val sessionId: String,
    @ColumnInfo(name = "tool_use_id") val toolUseId: String,
    val title: String,
    @ColumnInfo(name = "steps_json") val stepsJson: String,
    @ColumnInfo(name = "current_step") val currentStep: Int = 0,
    @ColumnInfo(name = "answers_json") val answersJson: String = "[]",
    val status: String = STATUS_PENDING,
    @ColumnInfo(name = "created_at") val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at") val updatedAt: Long = System.currentTimeMillis(),
) {
    fun steps(): List<AskUserStep> = runCatching {
        val array = JSONArray(stepsJson)
        (0 until array.length()).map { i ->
            val obj = array.getJSONObject(i)
            val options = obj.optJSONArray("options")
            AskUserStep(
                question = obj.optString("question"),
                options = if (options == null) emptyList() else (0 until options.length()).map(options::getString),
                allowFreeText = obj.optBoolean("allowFreeText", options == null || options.length() == 0),
            )
        }
    }.getOrDefault(emptyList())

    fun answers(): List<String> = runCatching {
        val array = JSONArray(answersJson)
        (0 until array.length()).map { array.optString(it) }
    }.getOrDefault(emptyList())

    /** Stable tool output for both a live waiter and process-recovery history. */
    fun resultBody(): String {
        val questions = steps()
        val recorded = answers()
        if (status == STATUS_CANCELLED) return "User cancelled the assistant question without answering."
        if (recorded.isEmpty()) return "User provided no answer."
        return recorded.mapIndexed { index, answer ->
            val label = questions.getOrNull(index)?.question ?: "Question ${index + 1}"
            "$label: $answer"
        }.joinToString("\n")
    }

    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_ANSWERED = "answered"
        const val STATUS_CANCELLED = "cancelled"
        const val STATUS_DELIVERED = "delivered"

        fun encodeSteps(steps: List<AskUserStep>): String = JSONArray().apply {
            steps.forEach { step -> put(JSONObject().apply {
                put("question", step.question)
                put("options", JSONArray(step.options))
                put("allowFreeText", step.allowFreeText)
            }) }
        }.toString()

        fun encodeAnswers(answers: List<String>): String = JSONArray(answers).toString()
    }
}

@Dao
interface PendingQuestionDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: PendingQuestionEntity)

    @Query("SELECT * FROM pending_questions WHERE id = :id LIMIT 1")
    suspend fun get(id: String): PendingQuestionEntity?

    @Query("SELECT * FROM pending_questions WHERE tool_use_id = :toolUseId LIMIT 1")
    suspend fun getByToolUseId(toolUseId: String): PendingQuestionEntity?

    @Query("SELECT * FROM pending_questions WHERE session_id = :sessionId ORDER BY created_at")
    fun observeSession(sessionId: String): Flow<List<PendingQuestionEntity>>

    @Query("SELECT * FROM pending_questions WHERE session_id = :sessionId AND status = 'pending' ORDER BY created_at")
    suspend fun pendingForSession(sessionId: String): List<PendingQuestionEntity>

    @Query("SELECT * FROM pending_questions WHERE session_id = :sessionId AND status IN ('pending','answered','cancelled') ORDER BY created_at")
    suspend fun outstandingForSession(sessionId: String): List<PendingQuestionEntity>

    @Query("SELECT * FROM messages WHERE session_id = :sessionId ORDER BY sort_order ASC")
    suspend fun messagesForSession(sessionId: String): List<MessageEntity>

    @Query("SELECT * FROM pending_questions WHERE status = 'pending' ORDER BY created_at")
    suspend fun allPending(): List<PendingQuestionEntity>

    /**
     * [feat/assistant-question-badges] 全库待答观察流。
     *
     * 抽屉横幅和会话行徽标要的就是它：一条 SQL、一张索引（session_id+status）
     * 就够，不用给每个会话各开一个 Flow。Room 在 pending_questions 表变动时
     * 自动重发，答完一题标记变 answered 立刻从结果里消失。
     */
    @Query("SELECT * FROM pending_questions WHERE status = 'pending' ORDER BY created_at")
    fun observeAllPending(): Flow<List<PendingQuestionEntity>>

    /** Single-statement compare-and-set: stale taps and duplicate delivery lose. */
    @Query("UPDATE pending_questions SET current_step = :nextStep, answers_json = :answersJson, status = :status, updated_at = :now WHERE id = :id AND status = 'pending' AND current_step = :expectedStep")
    suspend fun compareAndSetAnswer(id: String, expectedStep: Int, nextStep: Int, answersJson: String, status: String, now: Long = System.currentTimeMillis()): Int

    @Query("UPDATE pending_questions SET status = 'cancelled', updated_at = :now WHERE id = :id AND status = 'pending'")
    suspend fun cancel(id: String, now: Long = System.currentTimeMillis()): Int

    @Query("UPDATE pending_questions SET status = 'cancelled', updated_at = :now WHERE session_id = :sessionId AND status = 'pending'")
    suspend fun cancelPendingForSession(sessionId: String, now: Long = System.currentTimeMillis()): Int

    @Query("UPDATE pending_questions SET status = 'delivered', updated_at = :now WHERE id = :id AND status IN ('answered','cancelled')")
    suspend fun markDelivered(id: String, now: Long = System.currentTimeMillis()): Int
}
