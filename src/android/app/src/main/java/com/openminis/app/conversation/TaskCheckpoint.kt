package com.openminis.app.conversation

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.tools.TodoStore
import org.json.JSONArray
import org.json.JSONObject

/** Rebuild the last acknowledged board from this session, not a second mutable store.
 * Item labels are for local display only. A model may describe progress incorrectly. */
internal data class TaskCheckpoint(val receipt: String, val items: List<TodoStore.TodoItem>,
    val local: TodoStore.Receipts? = null) {
    val completed get() = items.count { it.status == TodoStore.Status.completed }
    val active get() = items.indexOfFirst { it.status == TodoStore.Status.in_progress }
        .takeIf { it >= 0 } ?: items.indexOfFirst { it.status != TodoStore.Status.completed }

    fun hint(): String {
        val next = items.getOrNull(active)?.let { item ->
            // Deliberately closed vocabulary: never copy a tool argument into a user prompt.
            val label = when {
                "验签" in item.content -> "signature check"
                "测试" in item.content || "回归" in item.content -> "tests"
                "构建" in item.content || "打包" in item.content -> "build"
                "排查" in item.content || "诊断" in item.content -> "diagnosis"
                "报告" in item.content -> "report"
                else -> "unspecified"
            }
            "; unfinished item #${active + 1} ($label)"
        }.orEmpty()
        return "prior task list: $completed/${items.size} marked complete$next; reported, not verified"
    }

    companion object {
        private const val TOOL = "todo_write"
        private val id = Regex("[A-Za-z0-9_-]{1,128}")
        fun validId(value: String) = id.matches(value)

        /** The caller supplies only the original, session-scoped history, never a provider summary. */
        fun current(history: List<LLMMessage>, turn: CommittedTurn?, scope: TurnScope,
                    forDisplay: Boolean = false): TaskCheckpoint? {
            if (turn == null || scope != turn.scope || scope.projectId.isNullOrBlank() ||
                turn.intent.projectId != scope.projectId) return null
            val floor = (history.size - 192).coerceAtLeast(0)
            val row = (history.lastIndex downTo floor).firstOrNull { history[it].dbMessageId == turn.rowId } ?: return null
            val owner = history[row]
            if (owner.role != LLMMessage.Role.USER || owner.contentParts.any { it is AgentContentPart.ToolResult }) return null
            val prior = turn.intent.receipt?.takeIf { TaskFrame.follows(owner.content) }
            fun restore(pos: Int, end: Int): TaskCheckpoint? {
                val board = pair(history[pos - 1], history[pos]) ?: return null
                if (!forDisplay) return board
                val start = (pos - 2 downTo floor).firstOrNull { index ->
                    val message = history[index]
                    message.role == LLMMessage.Role.USER && (message.content.isNotEmpty() ||
                        message.contentParts.isEmpty() || message.contentParts.any { it !is AgentContentPart.ToolResult })
                } ?: return board
                val local = TaskReceipts.read(history, start + 1, end, scope.projectId)
                return board.copy(local = local)
            }
            // The last real prompt is the task boundary. Only a pinned receipt may cross it.
            for (i in history.lastIndex downTo row + 1) {
                val r = history[i]
                if (r.role != LLMMessage.Role.USER) continue
                if (r.content.isNotEmpty() || r.contentParts.isEmpty() || r.contentParts.any { it !is AgentContentPart.ToolResult }) return null
                if (r.contentParts.none { it is AgentContentPart.ToolResult && it.name == TOOL && !it.isError }) continue
                return if (i > row + 1) restore(i, history.size) else null
            }
            if (prior == null) return null
            val pos = (row - 1 downTo floor + 1).firstOrNull { history[it].dbMessageId == prior } ?: return null
            return restore(pos, row)
        }

        private fun pair(a: LLMMessage, r: LLMMessage): TaskCheckpoint? {
            if (a.role != LLMMessage.Role.ASSISTANT || r.role != LLMMessage.Role.USER ||
                a.dbMessageId.isNullOrBlank() || r.dbMessageId == null || !validId(r.dbMessageId) ||
                r.content.isNotEmpty() || r.contentParts.any { it !is AgentContentPart.ToolResult }) return null
            val ack = r.contentParts.filterIsInstance<AgentContentPart.ToolResult>().lastOrNull { it.name == TOOL && !it.isError } ?: return null
            if (ack.id.isBlank() || r.contentParts.count { it is AgentContentPart.ToolResult && it.id == ack.id } != 1) return null
            val call = a.contentParts.filterIsInstance<AgentContentPart.ToolUse>().singleOrNull { it.id == ack.id } ?: return null
            if (call.name != TOOL) return null
            val items = try { parse(call.input.opt("todos")) } catch (_: Exception) { null } ?: return null
            val board = TaskCheckpoint(r.dbMessageId, items)
            val prefix = "Task list updated: ${items.size} item(s), ${board.completed} completed, ${items.size - board.completed} pending/in-progress."
            return board.takeIf { ack.content.startsWith(prefix) }
        }

        private fun parse(raw: Any?): List<TodoStore.TodoItem>? {
            val array = when (raw) {
                is JSONArray -> raw
                is JSONObject -> JSONArray().put(raw)
                is String -> {
                    if (raw.length > 8192 || raw.count { it == '[' || it == '{' } > 40) return null
                    if (raw.trimStart().startsWith('[')) JSONArray(raw) else JSONArray().put(JSONObject(raw))
                }
                else -> return null
            }
            if (array.length() !in 1..16) return null
            return (0 until array.length()).map { i ->
                val item = array.optJSONObject(i) ?: return null
                val title = (item.opt("content") as? String)?.trim() ?: return null
                if (title.length !in 1..140 || title.any { it.isISOControl() || it.category == CharCategory.FORMAT }) return null
                val status = when (item.opt("status")) {
                    "in_progress", "inprogress", "in-progress" -> TodoStore.Status.in_progress
                    "done", "complete", "completed" -> TodoStore.Status.completed
                    "pending", null -> TodoStore.Status.pending
                    else -> return null
                }
                TodoStore.TodoItem(title, status)
            }
        }
    }
}
