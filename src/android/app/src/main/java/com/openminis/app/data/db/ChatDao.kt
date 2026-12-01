package com.openminis.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.MapInfo
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

/**
 * Row projection for `ChatRepository.querySessionsMeta` (T188 — backing
 * the `minis-sessions-cli list` offload command). The SELECT shape is
 * dynamic (built from optional keyword/date/IN-list conditions), so we
 * use [RawQuery] + this POJO instead of a static `@Query`. Column names
 * here must exactly match the aliases the dynamic SQL emits — Room
 * binds by column name, not by ordinal.
 */
data class SessionMetaRow(
    val id: String,
    val title: String?,
    @ColumnInfo(name = "first_user_msg") val firstUserMsg: String?,
    val source: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "msg_count") val msgCount: Int,
    /** [T-sessions-cli-update] Group membership and icon (category) for `list`. */
    @ColumnInfo(name = "folder_id") val folderId: String? = null,
    val category: String? = null,
)

/**
 * Row projection for `ChatRepository.searchMessages` (T188 — backing
 * the `minis-sessions-cli search` offload command). Same RawQuery
 * pattern as [SessionMetaRow] — keyword count varies per call, so the
 * WHERE clause is built dynamically and bound with positional args.
 */
data class MessageSearchRow(
    @ColumnInfo(name = "session_id") val sessionId: String,
    val id: String,
    val role: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "parts_json") val partsJson: String,
)

/**
 * Row projection for [ChatDao.lastMessageTailPerSession] (T-android-session-
 * paused-badge-hardkill). One row = the last message of a session (by
 * sort_order), carrying just the fields needed to decide whether the agent loop
 * was left interrupted, without loading the full history.
 */
data class SessionTailRow(
    @ColumnInfo(name = "session_id") val sessionId: String,
    val role: String,
    @ColumnInfo(name = "parts_json") val partsJson: String,
)

/**
 * [T-android-error-persist-current-turn] One row of a session read newest-first
 * while looking for the current turn's assistant row (see
 * [ChatDao.messageHeadNewestFirst]).
 */
data class MessageHeadRow(
    val id: String,
    val role: String,
    @ColumnInfo(name = "parts_json") val partsJson: String,
)

/** [T-android-chat-title-follows-store] What a chat's top bar shows of its session row. */
data class SessionTitleRow(val title: String?, val category: String?)

@Dao
interface ChatDao {
    // Sessions
    @Query("SELECT * FROM sessions ORDER BY updated_at DESC")
    fun observeSessions(): Flow<List<ChatSessionEntity>>

    @Query("SELECT * FROM sessions ORDER BY updated_at DESC")
    suspend fun listSessions(): List<ChatSessionEntity>

    /**
     * [port/upstream-subagent-child-session] Top-level sessions only.
     *
     * A sub-agent run persists as a HIDDEN CHILD of the chat that spawned it
     * (`parent_session_id` non-null). Those rows must never appear in the home
     * list or become "the most recent session" — they are reached through the
     * run's own card, not navigated to.
     *
     * Filtered in SQL rather than in Kotlin because `isChild` is a computed
     * property, not a column, and because every list caller would otherwise
     * have to remember the rule separately.
     */
    @Query("SELECT * FROM sessions WHERE parent_session_id IS NULL ORDER BY updated_at DESC")
    fun observeRootSessions(): Flow<List<ChatSessionEntity>>

    @Query("SELECT * FROM sessions WHERE parent_session_id IS NULL ORDER BY updated_at DESC")
    suspend fun listRootSessions(): List<ChatSessionEntity>

    /** Direct children of [parentId] — used by the subtree delete walk. */
    @Query("SELECT * FROM sessions WHERE parent_session_id = :parentId ORDER BY created_at ASC")
    suspend fun childSessions(parentId: String): List<ChatSessionEntity>

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun getSession(id: String): ChatSessionEntity?

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun getMessage(id: String): MessageEntity?

    @Query("SELECT * FROM sessions WHERE updated_at >= :cutoff ORDER BY updated_at DESC")
    suspend fun sessionsUpdatedSince(cutoff: Long): List<ChatSessionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSession(session: ChatSessionEntity)

    /**
     * [T-android-chat-title-follows-store] The stored title and category of
     * one session, re-emitted when the sessions table changes; null while the
     * row does not exist. No schema change - a projection of existing columns.
     */
    @Query("SELECT title, category FROM sessions WHERE id = :id")
    fun observeSessionTitle(id: String): Flow<SessionTitleRow?>

    @Query("UPDATE sessions SET title = :title, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateSessionTitle(id: String, title: String, updatedAt: Long)

    @Query("UPDATE sessions SET title = :title, category = COALESCE(:category, category), updated_at = :updatedAt WHERE id = :id")
    suspend fun updateSessionTitleAndCategory(id: String, title: String, category: String?, updatedAt: Long)

    /**
     * [T-sessions-cli-update] Writes the category (the session's icon) as
     * given, null included - the one way to go back to the default icon, which
     * [updateSessionTitleAndCategory]'s COALESCE cannot express. Stamps
     * `updated_at` like every other title / category edit.
     */
    @Query("UPDATE sessions SET category = :category, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateSessionCategory(id: String, category: String?, updatedAt: Long)

    @Query("UPDATE sessions SET updated_at = :updatedAt WHERE id = :id")
    suspend fun touchSession(id: String, updatedAt: Long)

    @Query("UPDATE sessions SET last_message = :preview, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateLastMessage(id: String, preview: String?, updatedAt: Long)

    @Query("UPDATE sessions SET model_id = :modelId, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateSessionModel(id: String, modelId: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE sessions SET model_binding = :binding, model_id = :modelId, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateSessionBinding(id: String, binding: String, modelId: String, updatedAt: Long = System.currentTimeMillis())

    /**
     * [T-backup-restore-semantics / B01] Sessions whose binding mentions
     * [needle] (a group id), for rewriting a group a restore merged away.
     */
    @Query("SELECT * FROM sessions WHERE model_binding LIKE '%' || :needle || '%'")
    suspend fun sessionsWithBindingLike(needle: String): List<ChatSessionEntity>

    /** Rewrite a binding WITHOUT touching updated_at, so the list order stays. */
    @Query("UPDATE sessions SET model_binding = :binding WHERE id = :id")
    suspend fun updateSessionBindingOnly(id: String, binding: String)

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun deleteSession(id: String)

    /** [T-p1-delegate-task] Children of a parent, for cascade delete. */
    @Query("SELECT id FROM sessions WHERE parent_session_id = :parentId")
    suspend fun childSessionIds(parentId: String): List<String>

    /** Number of sub-agent child sessions; OrphanChildSweeper logs it. */
    @Query("SELECT COUNT(*) FROM sessions WHERE parent_session_id IS NOT NULL")
    suspend fun childSessionCount(): Int

    /**
     * [T-android-zombie-child-sweep] Child sessions whose parent row is gone.
     *
     * A sub agent runs in a hidden child session. If the process is killed
     * mid-run, or a parent is removed by a path that did not cascade, the child
     * stays in the table forever: it is filtered out of every picker, so the
     * user cannot see it, let alone delete it.
     *
     * The NOT EXISTS is the whole judgement — a child with a live parent is
     * never a candidate, including one whose sub agent is running right now.
     * [olderThanMs] additionally spares anything recently touched, so a row
     * being written this instant is out of scope no matter what else is true.
     */
    @Query(
        """
        SELECT id FROM sessions c
        WHERE c.parent_session_id IS NOT NULL
          AND c.parent_session_id != ''
          AND c.updated_at < :olderThanMs
          AND NOT EXISTS (SELECT 1 FROM sessions p WHERE p.id = c.parent_session_id)
        """
    )
    suspend fun orphanChildSessionIds(olderThanMs: Long): List<String>

    /**
     * [T-android-search-visible-only] Session-list search. Raw because the SQL
     * (SessionSearch.VISIBLE_SEARCH_SQL) uses SQLite's JSON functions, which an
     * older device's SQLite may lack — the caller catches that and re-runs
     * SessionSearch.LEGACY_SEARCH_SQL.
     */
    @RawQuery
    suspend fun runSessionSearchQuery(query: SupportSQLiteQuery): List<SessionSearchRow>

    /** [T-android-search-visible-only] A session's older matching messages. */
    @RawQuery
    suspend fun runPartsJsonQuery(query: SupportSQLiteQuery): List<PartsJsonRow>

    // ─── Folders (session groups) ──────────────────────────────────────────
    // [T-android-session-grouping] "Folder" in code, "Group" in the UI.

    /**
     * Ordered `updated_at DESC` to match iOS `listFolders()`. Rows with a blank
     * id are skipped — such a row could not be opened, filed into, or synced,
     * so surfacing it would only produce a dead card.
     */
    @Query("SELECT * FROM folders WHERE id != '' ORDER BY updated_at DESC")
    fun observeFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE id != '' ORDER BY updated_at DESC")
    suspend fun listFolders(): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun getFolder(id: String): FolderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolder(folder: FolderEntity)

    /**
     * `description = COALESCE(:description, description)` so passing null LEAVES
     * the stored description alone while an empty string clears it — the
     * caller's two intents stay distinguishable, matching iOS renameFolder.
     */
    @Query(
        """
        UPDATE folders
        SET name = :name,
            description = COALESCE(:description, description),
            updated_at = :updatedAt
        WHERE id = :id
        """,
    )
    suspend fun renameFolder(id: String, name: String, description: String?, updatedAt: Long)

    /** Pin toggles bump `updated_at` too, so the change carries a fresh LWW stamp. */
    @Query("UPDATE folders SET pinned_at = :pinnedAt, updated_at = :updatedAt WHERE id = :id")
    suspend fun setFolderPinned(id: String, pinnedAt: Long?, updatedAt: Long)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun deleteFolder(id: String)

    @Query("SELECT id FROM sessions WHERE folder_id = :folderId ORDER BY updated_at DESC")
    suspend fun sessionIdsInFolder(folderId: String): List<String>

    /**
     * [T-autogroup-folder-titles] Titled, non-child member sessions of every
     * group, by group and newest first; FolderOfferFormat.group keeps the
     * newest few per group. iOS uses ROW_NUMBER() OVER (PARTITION BY ...),
     * but window functions need SQLite 3.25 (Android 11+), so the per-group
     * cut happens in Kotlin. Only the three columns are read.
     */
    @Query(
        "SELECT folder_id AS folderId, title, updated_at AS updatedAt FROM sessions " +
            "WHERE folder_id IS NOT NULL AND folder_id != '' " +
            "AND title IS NOT NULL AND TRIM(title) != '' " +
            "AND (parent_session_id IS NULL OR parent_session_id = '') " +
            "ORDER BY folder_id, updated_at DESC",
    )
    suspend fun titledFolderMembers(): List<FolderMemberTitle>

    @Query("SELECT COUNT(*) FROM sessions WHERE folder_id = :folderId")
    suspend fun sessionCountInFolder(folderId: String): Int

    /**
     * Move a session in (non-null) or out (null) of a group.
     *
     * Writes ONLY `folder_id` — `updated_at` is deliberately untouched, because
     * an organizational move must not re-sort the session list (which orders by
     * `updated_at DESC`). Filing a months-old chat should not shove it to the
     * top of Today.
     */
    @Query("UPDATE sessions SET folder_id = :folderId WHERE id = :sessionId")
    suspend fun setSessionFolder(sessionId: String, folderId: String?)

    /**
     * Conditional variant for any future automatic-grouping path: the
     * `AND folder_id IS NULL` lives in the STATEMENT rather than a caller-side
     * read-then-write, so a group the user chose by hand can never be
     * overwritten by a machine guess racing it.
     */
    @Query("UPDATE sessions SET folder_id = :folderId WHERE id = :sessionId AND folder_id IS NULL")
    suspend fun setSessionFolderIfUnfiled(sessionId: String, folderId: String): Int

    /** Clear membership for every session of a group — the dissolve half. */
    @Query("UPDATE sessions SET folder_id = NULL WHERE folder_id = :folderId")
    suspend fun clearFolderForSessions(folderId: String)

    // Messages
    @Query("SELECT * FROM messages WHERE session_id = :sessionId ORDER BY sort_order ASC")
    suspend fun loadMessages(sessionId: String): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE session_id = :sessionId ORDER BY sort_order DESC LIMIT :limit")
    suspend fun messagesLast(sessionId: String, limit: Int): List<MessageEntity>

    // [T-message-fork] Rows at or before a fork point, ascending. Drives the
    // fork-from-message copy: the new session receives these rows (re-id'd)
    // so its history matches the original conversation up to and including
    // the fork anchor turn.
    @Query("SELECT * FROM messages WHERE session_id = :sessionId AND sort_order <= :maxSortOrder ORDER BY sort_order ASC")
    suspend fun messagesUpTo(sessionId: String, maxSortOrder: Int): List<MessageEntity>

    // [T-message-fork-polish] Fork lineage: all sessions forked FROM the given
    // session (the `source` column carries "fork:<fromSid>:<anchorMessageId>").
    // The LIKE pattern must escape wildcards — session ids are UUIDs, so a
    // literal match on the prefix plus the separator is safe in practice.
    @Query("SELECT * FROM sessions WHERE source LIKE 'fork:' || :fromSessionId || ':%' ORDER BY created_at ASC")
    suspend fun forkChildrenOf(fromSessionId: String): List<ChatSessionEntity>

    @Query("SELECT * FROM sessions WHERE source LIKE 'fork:%' ORDER BY updated_at DESC")
    suspend fun allForkedSessions(): List<ChatSessionEntity>

    @Query("SELECT * FROM messages WHERE session_id = :sessionId ORDER BY sort_order ASC")
    fun observeMessages(sessionId: String): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMessage(message: MessageEntity)

    /**
     * [T-android-voice-correction] User messages newer than [since] (epoch ms),
     * across every session, for typed-vocabulary mining.
     *
     * Filtering in SQL rather than loading all sessions and discarding in
     * Kotlin (which is what iOS does) keeps an incremental build proportional
     * to what is actually new. [limit] bounds a first run over a long history.
     */
    @Query(
        "SELECT * FROM messages WHERE role = 'user' AND created_at > :since " +
            "ORDER BY created_at ASC LIMIT :limit",
    )
    suspend fun loadUserMessagesSince(since: Long, limit: Int): List<MessageEntity>

    @Query("SELECT COALESCE(MAX(sort_order), -1) + 1 FROM messages WHERE session_id = :sessionId")
    suspend fun nextSortOrder(sessionId: String): Int

    @Query("DELETE FROM messages WHERE session_id = :sessionId")
    suspend fun deleteMessages(sessionId: String)

    @Query("DELETE FROM messages WHERE session_id = :sessionId AND sort_order >= :keepCount")
    suspend fun deleteMessagesAfter(sessionId: String, keepCount: Int)

    @Query("SELECT COUNT(*) FROM messages")
    suspend fun totalMessageCount(): Int

    // [T-ctx-measure-outbound] Conversation order, explicitly. Callers take the
    // LAST row that has something (the calibration seed, the stats sheet's
    // latest context size), and without ORDER BY SQLite returns storage order —
    // which a backup restore or an iCloud-synced row inserted late does not
    // keep in step with the conversation.
    @Query("SELECT token_usage FROM messages WHERE session_id = :sessionId AND token_usage IS NOT NULL ORDER BY sort_order ASC")
    suspend fun tokenUsages(sessionId: String): List<String>

    /**
     * Fetch all token usage records joined with session model_id for aggregation.
     * [T-usage-attribution] COALESCE(m.usage_model_id, s.model_id): rows written
     * after the attribution fix carry the actual provider/model identity recorded
     * at persist time; legacy rows fall back to the session's current model_id
     * (old behavior).
     */
    @Query("""
        SELECT
            COALESCE(m.usage_model_id, s.model_id) AS modelId,
            m.token_usage AS tokenUsage,
            m.created_at AS createdAt,
            m.session_id AS sessionId,
            m.usage_model_id AS usageModelId,
            m.usage_entry_id AS usageEntryId
        FROM messages m JOIN sessions s ON m.session_id = s.id
        WHERE m.token_usage IS NOT NULL
    """)
    suspend fun allUsageRecords(): List<UsageRecord>

    /** Time-windowed usage rows for the range filter on UsageStatsScreen.
     *  Half-open window [sinceMs, untilMs). Added by feat/usage-aggregation-perf
     *  — deliberately a NEW query so the allUsageRecords() SELECT shape is
     *  untouched (parallel branch owns its attribution logic). */
    @Query("""
        SELECT COALESCE(m.usage_model_id, s.model_id) AS modelId,
               m.token_usage AS tokenUsage,
               m.created_at AS createdAt,
               m.session_id AS sessionId,
               m.usage_model_id AS usageModelId,
               m.usage_entry_id AS usageEntryId
        FROM messages m JOIN sessions s ON m.session_id = s.id
        WHERE m.token_usage IS NOT NULL AND m.created_at >= :sinceMs AND m.created_at < :untilMs
    """)
    suspend fun usageRecordsBetween(sinceMs: Long, untilMs: Long): List<UsageRecord>

    // Last message preview for session list
    @Query("""
        SELECT parts_json FROM messages
        WHERE session_id = :sessionId
        ORDER BY sort_order DESC LIMIT 1
    """)
    suspend fun lastMessageParts(sessionId: String): String?

    /**
     * [T-android-session-paused-badge-hardkill] The last message (role +
     * parts_json) of every session, in one query — used at launch to derive
     * which sessions were left interrupted, so the PAUSED badge survives a hard
     * process death (where the lifecycle-callback push never runs). Picks the row
     * with the max sort_order per session via a correlated subquery, mirroring
     * iOS ChatStore.interruptedSessionIds().
     */
    @Query("""
        SELECT m.session_id AS session_id, m.role AS role, m.parts_json AS parts_json
        FROM messages m
        WHERE m.sort_order = (
            SELECT MAX(m2.sort_order) FROM messages m2 WHERE m2.session_id = m.session_id
        )
    """)
    suspend fun lastMessageTailPerSession(): List<SessionTailRow>

    // Session: memory_enabled
    @Query("UPDATE sessions SET memory_enabled = :enabled, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateMemoryEnabled(id: String, enabled: Int, updatedAt: Long = System.currentTimeMillis())

    // Session: thinking_override (T239) — null clears the explicit choice and
    // falls back to the current model/group default; non-null is a
    // ThinkingLevel.name string ("OFF"/"LOW"/"MEDIUM"/"HIGH"/"XHIGH").
    @Query("UPDATE sessions SET thinking_override = :value, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateThinkingOverride(id: String, value: String?, updatedAt: Long = System.currentTimeMillis())

    // Session: pinned_at
    @Query("UPDATE sessions SET pinned_at = :pinnedAt, updated_at = :updatedAt WHERE id = :id")
    suspend fun updatePinnedAt(id: String, pinnedAt: Long?, updatedAt: Long = System.currentTimeMillis())

    // Session: source
    @Query("UPDATE sessions SET source = :source WHERE id = :id")
    suspend fun updateSource(id: String, source: String?)

    // Messages: increment stream_interrupt_count
    @Query("UPDATE messages SET stream_interrupt_count = stream_interrupt_count + 1, updated_at = :updatedAt WHERE id = :id")
    suspend fun incrementStreamInterruptCount(id: String, updatedAt: Long = System.currentTimeMillis())

    // Messages: rewrite a single row's parts_json in place. Mirrors iOS
    // ChatStore.updateMessageParts. Used by rerunFromToolBlock's block-
    // boundary cut: deleteMessagesAfter drops whole rows after the boundary,
    // but the kept assistant row itself needs its parts trimmed to before the
    // target tool_use — that's an UPDATE of an existing row, not a delete.
    @Query("UPDATE messages SET parts_json = :partsJson, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateMessageParts(id: String, partsJson: String, updatedAt: Long = System.currentTimeMillis())

    // [T-error-persist-android] Write/clear the terminal error sticker on a
    // specific message row by id. Used when the persisted DB id is known
    // (clear-on-retry via sourceDbIds).
    @Query("UPDATE messages SET error_info = :errorInfo WHERE id = :messageId")
    suspend fun updateMessageErrorInfo(messageId: String, errorInfo: String?)

    /**
     * [T-error-persist-android] Stamp the error sticker onto the LAST assistant
     * row of a session (max sort_order among role='assistant'). The agent loop
     * persists each turn with a fresh random row id while the in-memory UI
     * bubble keeps its own id, so setInlineError() can't address the row by the
     * in-memory ChatMessage id. Targeting "last assistant row" matches both iOS
     * (which attaches the error to `messages.last(where role==.assistant)`) and
     * the load-side merge that folds consecutive assistant rows keeping the last
     * row's identity. No-op when the session has no assistant row yet (e.g. a
     * first-turn failure before any turn persisted).
     *
     * [T-android-error-persist-current-turn] Used for CLEARS only now. Writing
     * an error through this stamped the PREVIOUS turn's good reply whenever the
     * failing turn had not persisted a row of its own (GH#263); writes go
     * through [com.openminis.app.data.repository.ChatRepository.persistTurnError].
     */
    @Query("""
        UPDATE messages SET error_info = :errorInfo
        WHERE id = (
            SELECT id FROM messages
            WHERE session_id = :sessionId AND role = 'assistant'
            ORDER BY sort_order DESC LIMIT 1
        )
    """)
    suspend fun updateLastAssistantError(sessionId: String, errorInfo: String?)

    /**
     * [T-android-error-persist-current-turn] The session's row at [offset]
     * counting back from the newest (offset 0 = newest). One row per call on
     * purpose: the caller stops at the first assistant row or turn-starting
     * user row, which is almost always within the last two or three rows, so
     * it never pulls a whole transcript (or several large tool_result blobs)
     * through a CursorWindow just to place an error sticker.
     */
    @Query("""
        SELECT id, role, parts_json FROM messages
        WHERE session_id = :sessionId
        ORDER BY sort_order DESC LIMIT 1 OFFSET :offset
    """)
    suspend fun messageHeadNewestFirst(sessionId: String, offset: Int): MessageHeadRow?

    // Pinned sessions first, then by updated_at
    @Query("SELECT * FROM sessions ORDER BY CASE WHEN pinned_at IS NOT NULL THEN 0 ELSE 1 END, pinned_at DESC, updated_at DESC")
    fun observeSessionsSorted(): Flow<List<ChatSessionEntity>>

    // Compact markers — session-scoped archival summaries. "Append-only": rows
    // are never updated, only inserted and (on session delete) cascade-removed.
    // Lookups prefer id-first columns over the legacy sort-order columns.

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCompactMarker(marker: CompactMarkerEntity)

    /**
     * Replace a marker by id. Used by Phase 2.5 self-heal: when the
     * createdAt fallback resolves an anchor for an orphaned marker, we
     * rewrite that marker in place — same id/summary/createdAt, swapped
     * lcmId + version=2 + cleared legacy fields. Mirrors iOS
     * `ChatStore.updateCompactMarker` (used by `rewriteMarkerForHeal`).
     */
    @androidx.room.Update
    suspend fun updateCompactMarker(marker: CompactMarkerEntity)

    @Query("SELECT * FROM compact_markers WHERE session_id = :sessionId ORDER BY created_at DESC LIMIT 1")
    suspend fun latestCompactMarker(sessionId: String): CompactMarkerEntity?

    @Query("SELECT * FROM compact_markers WHERE session_id = :sessionId ORDER BY created_at ASC")
    suspend fun listCompactMarkers(sessionId: String): List<CompactMarkerEntity>

    @Query("DELETE FROM compact_markers WHERE session_id = :sessionId")
    suspend fun deleteCompactMarkers(sessionId: String)

    /** Delete a single compact marker by id (for revert-compact). */
    @Query("DELETE FROM compact_markers WHERE id = :id")
    suspend fun deleteCompactMarker(id: String): Int

    // ─── T188: minis-sessions-cli backing queries ─────────────────────────────

    /**
     * Run a fully-built sessions meta query. The caller (ChatRepository.
     * querySessionsMeta) composes the WHERE/IN/keyword fragments because
     * @Query templates can't express variable-length IN lists or N-keyword
     * ANDs over `parts_json LIKE`. SELECT shape must produce columns matching
     * [SessionMetaRow].
     */
    @RawQuery
    suspend fun runSessionsMetaQuery(query: SupportSQLiteQuery): List<SessionMetaRow>

    /**
     * Same dynamic-SQL pattern as [runSessionsMetaQuery] but for the messages
     * table. Backs `minis-sessions-cli search`. SELECT must produce columns
     * matching [MessageSearchRow].
     */
    @RawQuery
    suspend fun runMessageSearchQuery(query: SupportSQLiteQuery): List<MessageSearchRow>

    /**
     * Paginated message page for `minis-sessions-cli messages --offset --limit`.
     * Sorted by `sort_order ASC` (stable insertion order) with `created_at ASC`
     * as a tie-breaker for messages inserted in the same millisecond.
     */
    @Query("""
        SELECT * FROM messages
        WHERE session_id = :sessionId
        ORDER BY sort_order ASC, created_at ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun loadMessagesPage(sessionId: String, offset: Int, limit: Int): List<MessageEntity>

    /**
     * [T-android-sessions-cli-messages-daterange] GH#200 (iOS 8f3189a73).
     * Date-filtered variant of [loadMessagesPage]. `--start` / `--end` were
     * documented in the CLI help and honoured by `list` / `search`, but
     * `messages` parsed neither and silently returned the whole session.
     *
     * Both bounds are inclusive and independently optional — a NULL bound means
     * "unbounded on that side", which keeps one query serving all four
     * combinations instead of four hand-written ones.
     */
    @Query("""
        SELECT * FROM messages
        WHERE session_id = :sessionId
          AND (:startMs IS NULL OR created_at >= :startMs)
          AND (:endMs IS NULL OR created_at <= :endMs)
        ORDER BY sort_order ASC, created_at ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun loadMessagesPageInRange(
        sessionId: String,
        offset: Int,
        limit: Int,
        startMs: Long?,
        endMs: Long?,
    ): List<MessageEntity>

    /** Used by `minis-sessions-cli messages` to surface the total count
     *  alongside the paginated slice so callers can compute `hasMore`. */
    @Query("SELECT COUNT(*) FROM messages WHERE session_id = :sessionId")
    suspend fun messageCountForSession(sessionId: String): Int

    /**
     * [P0-1-drawer-title-visibility] Message counts per session, keyed by
     * session id. The history drawer uses this (instead of `title` /
     * `last_message` presence) to decide which sessions to surface: a session
     * that has real messages must be findable even while its auto-generated
     * title is still pending, and message-less draft rows stay hidden.
     */
    @MapInfo(keyColumn = "sessionId", valueColumn = "cnt")
    @Query(
        "SELECT session_id AS sessionId, COUNT(*) AS cnt " +
            "FROM messages GROUP BY session_id"
    )
    fun messageCountsPerSession(): Flow<Map<String, Int>>

    /**
     * [T-empty-session-residue] Startup sweep for message-less sessions.
     *
     * Sessions are meant to be materialised lazily (first real message), but
     * `ensureSession()` also runs for session-scoped settings toggles
     * (/memory, /thinking), so a user who opens a new chat, flips a toggle and
     * leaves ends up with a row that has zero messages.
     *
     * `cleanupIfEmptyOnExit()` handles the common case, but it hangs off
     * Compose's `onDispose`, which never runs on process death, task-swipe or
     * a crash — and is deliberately skipped across configuration changes. Any
     * of those paths strands the empty row forever, which is why users saw
     * "sometimes it disappears, sometimes it doesn't".
     *
     * This sweep is the backstop: it does not depend on any lifecycle callback
     * firing. Guarded so it can never eat live data:
     *  - only rows with no rows in `messages` at all,
     *  - excluding anything currently open (`activeIds`),
     *  - excluding rows touched within [graceMillis] so a chat that is mid
     *    first-send (row inserted, message not yet committed) is never hit.
     */
    @Query("""
        DELETE FROM sessions
        WHERE id NOT IN (SELECT DISTINCT session_id FROM messages)
          AND id NOT IN (:activeIds)
          AND updated_at < :staleBefore
    """)
    suspend fun deleteEmptySessions(activeIds: List<String>, staleBefore: Long): Int

    // ---- [backup-upstream-1.14] folders (session groups) ------------------
    // Ported from upstream 1.14 — the backup/restore module syncs these rows
    // (BackupCategory.FOLDERS) and the restore path calls getFolder /
    // insertFolder directly.

    @Query("SELECT * FROM folders WHERE id != '' ORDER BY updated_at DESC")
    fun observeFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE id != '' ORDER BY updated_at DESC")
    suspend fun listFolders(): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun getFolder(id: String): FolderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolder(folder: FolderEntity)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun deleteFolder(id: String)
}

/** [T-android-search-visible-only] A search hit: the session, and its newest matching message. */
data class SessionSearchRow(
    @androidx.room.Embedded val session: ChatSessionEntity,
    @ColumnInfo(name = "hit_parts_json") val hitPartsJson: String?,
)

/** [T-android-search-visible-only] One message's parts, for the look-further-back pass. */
data class PartsJsonRow(
    @ColumnInfo(name = "parts_json") val partsJson: String,
)

/** [T-autogroup-folder-titles] One row of [ChatDao.titledFolderMembers]. */
data class FolderMemberTitle(
    val folderId: String,
    val title: String,
    val updatedAt: Long,
)
