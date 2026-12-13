package com.openminis.app.data

/** Room and SQLite tests share these statements. Unsent bodies stay out of messages. */
object SessionComposerDraft {
    const val ADD_COLUMN = "ALTER TABLE sessions ADD COLUMN composer_draft TEXT"
    const val UPDATE = "UPDATE sessions SET composer_draft = :text WHERE id = :id"
    const val DELETE_EMPTY = """
        DELETE FROM sessions
        WHERE id NOT IN (SELECT DISTINCT session_id FROM messages)
          AND id NOT IN (:activeIds)
          AND updated_at < :staleBefore
          AND COALESCE(composer_draft, '') = ''
    """
    const val DELETE_ONE_EMPTY = """
        DELETE FROM sessions WHERE id = :id
          AND NOT EXISTS (SELECT 1 FROM messages WHERE session_id = :id)
          AND COALESCE(composer_draft, '') = ''
    """

    fun isVisible(pinned: Boolean, messageCount: Int, text: String?): Boolean =
        pinned || messageCount > 0 || !text.isNullOrBlank()
}
