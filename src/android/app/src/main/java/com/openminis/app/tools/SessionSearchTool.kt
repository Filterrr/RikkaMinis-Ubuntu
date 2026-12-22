package com.openminis.app.tools

import com.openminis.app.data.model.AgentToolDefinition
import com.openminis.app.data.model.AgentToolParam
import com.openminis.app.data.repository.ChatRepository
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * [T-agent-data-tools] Search the user's own chat history (sessions or message
 * bodies) — the same store the session drawer and minis-sessions-cli use.
 * Parent-only: APP_DATA is not in SUBAGENT_BASE, so a sub-agent cannot read
 * the parent's other chats.
 */
object SessionSearchTool {
    const val NAME = "session_search"
    private const val DEFAULT_LIMIT = 10
    private const val HARD_LIMIT = 50

    fun definition(): AgentToolDefinition = AgentToolDefinition(
        name = NAME,
        description = "Search the user's past chat sessions. " +
            "action=sessions (default) matches session titles and last messages and returns matching sessions (id, title, time, last message snippet). " +
            "action=messages searches message bodies (full-text index) and returns matching snippets with session id and message id. " +
            "scope=current limits the search to this session; scope=all (default) searches every session.",
        parameters = mapOf(
            "tool_title" to AgentToolParam("string", "Short user-facing label, e.g. Find past chats about X."),
            "query" to AgentToolParam("string", "Keyword(s) to search for."),
            "action" to AgentToolParam("string", "sessions | messages", enumValues = listOf("sessions", "messages")),
            "scope" to AgentToolParam("string", "current | all (default all).", enumValues = listOf("current", "all")),
            "limit" to AgentToolParam("integer", "Maximum results (default $DEFAULT_LIMIT, max $HARD_LIMIT)."),
        ),
        required = listOf("tool_title", "query"),
        propertyOrdering = listOf("tool_title", "query", "action", "scope", "limit"),
    )

    suspend fun execute(argsJson: String, chatRepository: ChatRepository, activeSessionId: String): ToolExecutionResult {
        val args = try {
            JSONObject(argsJson)
        } catch (e: Exception) {
            return ToolExecutionResult("Error: invalid session_search arguments: ${e.message}", false, toolTitle = NAME)
        }
        val title = args.optString("tool_title", NAME).ifBlank { NAME }
        val query = args.optString("query", "").trim()
        if (query.isEmpty()) {
            return ToolExecutionResult("Error: 'query' is required.", false, toolTitle = title)
        }
        val action = args.optString("action", "sessions").trim().lowercase().ifBlank { "sessions" }
        val scope = args.optString("scope", "all").trim().lowercase()
        val limit = args.optInt("limit", DEFAULT_LIMIT).coerceIn(1, HARD_LIMIT)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)

        return try {
            when (action) {
                "messages" -> {
                    val sessionIds = if (scope == "current") listOf(activeSessionId) else null
                    val hits = chatRepository.searchMessages(
                        sessionIds = sessionIds,
                        keywords = listOf(query),
                        limit = limit,
                        startMs = null,
                        endMs = null,
                    )
                    if (hits.isEmpty()) {
                        return ToolExecutionResult("[session_search | messages | query=$query | 0 hits]", true, toolTitle = title)
                    }
                    val body = hits.joinToString("\n") { m ->
                        "- [${fmt.format(Date(m.createdAt))}] session=${m.sessionId} msg=${m.messageId} role=${m.role}: ${m.snippet.replace('\n', ' ').take(200)}"
                    }
                    ToolExecutionResult("[session_search | messages | query=$query | ${hits.size} hit(s)]\n$body", true, toolTitle = title)
                }
                else -> {
                    // Child sessions are internal sub-agent transcripts the
                    // drawer hides — surfacing them would just be noise.
                    val sessions = chatRepository.searchSessions(query).filter { !it.isChild }
                    val list = if (scope == "current") sessions.filter { it.id == activeSessionId } else sessions
                    if (list.isEmpty()) {
                        return ToolExecutionResult("[session_search | sessions | query=$query | 0 sessions]", true, toolTitle = title)
                    }
                    val body = list.take(limit).joinToString("\n") { s ->
                        val t = com.openminis.app.data.SessionTitleSanitizer.display(s.title, "(untitled)")
                        val last = s.lastMessage?.replace('\n', ' ')?.take(120).orEmpty()
                        "- $t | id=${s.id} | updated=${fmt.format(Date(s.updatedAt))}" + if (last.isNotEmpty()) " | $last" else ""
                    }
                    ToolExecutionResult("[session_search | sessions | query=$query | ${list.size} session(s)]\n$body", true, toolTitle = title)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolExecutionResult("Error: session search failed: ${e.message}", false, toolTitle = title)
        }
    }
}
