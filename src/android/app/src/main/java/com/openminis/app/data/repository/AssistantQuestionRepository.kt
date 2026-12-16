package com.openminis.app.data.repository

import android.content.Context
import androidx.room.withTransaction
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.MessageEntity
import com.openminis.app.data.db.PendingQuestionEntity
import com.openminis.app.tools.AskUserStep
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Persisted question state shared by foreground UI and notification actions. */
class AssistantQuestionRepository internal constructor(private val database: AppDatabase) {
    constructor(context: Context) : this(AppDatabase.getInstance(context.applicationContext))
    private val dao get() = database.pendingQuestionDao()

    fun observeSession(sessionId: String): Flow<List<PendingQuestionEntity>> = dao.observeSession(sessionId)

    /**
     * [feat/assistant-question-badges] 全库待答流（跨会话）。抽屉横幅、会话行
     * 徽标、分组徽标都从这一条订阅派生，别各自去轮询。
     */
    fun observeAllPending(): Flow<List<PendingQuestionEntity>> = dao.observeAllPending()

    suspend fun create(sessionId: String, toolUseId: String, title: String, steps: List<AskUserStep>): PendingQuestionEntity {
        require(sessionId.isNotBlank() && toolUseId.isNotBlank() && title.isNotBlank())
        require(steps.isNotEmpty()) { "At least one question step is required" }
        val row = PendingQuestionEntity(
            sessionId = sessionId,
            toolUseId = toolUseId,
            title = title,
            stepsJson = PendingQuestionEntity.encodeSteps(steps),
        )
        dao.insert(row)
        return dao.getByToolUseId(toolUseId) ?: error("Question insertion failed")
    }

    /** CAS includes both the displayed step and pending state; old/repeated taps are harmless. */
    suspend fun answer(id: String, expectedStep: Int, selectedIndex: Int?, text: String?, skip: Boolean = false): Boolean {
        val row = dao.get(id) ?: return false
        if (row.status != PendingQuestionEntity.STATUS_PENDING || row.currentStep != expectedStep) return false
        val step = row.steps().getOrNull(expectedStep) ?: return false
        if (skip && (selectedIndex != null || !text.isNullOrBlank())) return false
        val response = when {
            skip -> "Skipped"
            selectedIndex != null -> step.options.getOrNull(selectedIndex) ?: return false
            !text.isNullOrBlank() && text.trim() in step.options -> text.trim()
            !text.isNullOrBlank() && step.allowFreeText -> text.trim()
            else -> return false
        }
        val updatedAnswers = row.answers() + response
        val next = expectedStep + 1
        val status = if (next >= row.steps().size) PendingQuestionEntity.STATUS_ANSWERED else PendingQuestionEntity.STATUS_PENDING
        return dao.compareAndSetAnswer(
            id = id,
            expectedStep = expectedStep,
            nextStep = next,
            answersJson = PendingQuestionEntity.encodeAnswers(updatedAnswers),
            status = status,
        ) > 0
    }

    suspend fun get(id: String): PendingQuestionEntity? = dao.get(id)
    suspend fun getByToolUseId(toolUseId: String): PendingQuestionEntity? = dao.getByToolUseId(toolUseId)
    suspend fun pendingForSession(sessionId: String): List<PendingQuestionEntity> = dao.pendingForSession(sessionId)
    suspend fun outstandingForSession(sessionId: String): List<PendingQuestionEntity> = dao.outstandingForSession(sessionId)
    suspend fun cancel(id: String): Boolean = dao.cancel(id) > 0
    suspend fun cancelPendingForSession(sessionId: String): Int = dao.cancelPendingForSession(sessionId)
    suspend fun markDelivered(id: String): Boolean = dao.markDelivered(id) > 0

    /**
     * Cold-recovery only. Existing tool results are recognized before insertion;
     * missing source tool_use rows are deliberately left outstanding.
     */
    suspend fun deliver(sessionId: String): List<ToolResultDelivery> = database.withTransaction {
        val deliveries = mutableListOf<ToolResultDelivery>()
        dao.outstandingForSession(sessionId).forEach { row ->
            if (row.status == PendingQuestionEntity.STATUS_PENDING) return@forEach
            val messages = database.chatDao().loadMessages(sessionId)
            val sourceExists = messages.any { containsToolUse(it.partsJson, row.toolUseId) }
            if (!sourceExists) return@forEach
            val prior = messages.any { containsToolResult(it.partsJson, row.toolUseId) }
            if (prior) {
                dao.markDelivered(row.id)
                return@forEach
            }
            val content = row.resultBody()
            val resultPart = JSONObject().put("type", "toolResult").put("value", JSONObject()
                .put("toolUseId", row.toolUseId)
                .put("name", "ask_user")
                .put("output", content)
                .put("success", row.status == PendingQuestionEntity.STATUS_ANSWERED)
                .put("snapshot", JSONObject().put("type", "text").put("text", content)))
            val message = MessageEntity(
                id = UUID.randomUUID().toString(), sessionId = sessionId, role = "user",
                partsJson = JSONArray().put(resultPart).toString(), createdAt = System.currentTimeMillis(),
                sortOrder = database.chatDao().nextSortOrder(sessionId),
            )
            database.chatDao().insertMessage(message)
            dao.markDelivered(row.id)
            deliveries += ToolResultDelivery(row, message)
        }
        deliveries
    }

    private fun containsToolUse(parts: String, id: String): Boolean = runCatching {
        val array = JSONArray(parts)
        (0 until array.length()).any { index ->
            val item = array.optJSONObject(index) ?: return@any false
            item.optString("type") == "toolUse" && item.optJSONObject("value")?.optString("toolUseId") == id
        }
    }.getOrDefault(false)

    private fun containsToolResult(parts: String, id: String): Boolean = runCatching {
        val array = JSONArray(parts)
        (0 until array.length()).any { index ->
            val item = array.optJSONObject(index) ?: return@any false
            item.optString("type") == "toolResult" && item.optJSONObject("value")?.optString("toolUseId") == id
        }
    }.getOrDefault(false)
}

data class ToolResultDelivery(
    val question: PendingQuestionEntity,
    val message: MessageEntity,
)
