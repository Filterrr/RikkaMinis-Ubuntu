package com.openminis.app.ui.chat

/** Pure page-boundary coalescing shared by ChatViewModel and JVM tests. */
internal fun <M> mergeOlderChatPage(
    older: List<M>,
    current: List<M>,
    role: (M) -> String,
    content: (M) -> String,
    sourceIds: (M) -> List<String>,
    error: (M) -> String?,
    merge: (first: M, second: M, text: String, sources: List<String>, error: String?) -> M,
): List<M> {
    if (older.isEmpty() || current.isEmpty()) return older + current
    val lastOlder = older.last()
    val firstCurrent = current.first()
    if (role(lastOlder) != "assistant" || role(firstCurrent) != "assistant") return older + current
    val combinedText = when {
        content(lastOlder).isBlank() -> content(firstCurrent)
        content(firstCurrent).isBlank() -> content(lastOlder)
        else -> content(lastOlder) + "\n\n" + content(firstCurrent)
    }
    val merged = merge(
        firstCurrent,
        lastOlder,
        combinedText,
        sourceIds(lastOlder) + sourceIds(firstCurrent),
        error(firstCurrent) ?: error(lastOlder),
    )
    return older.dropLast(1) + merged + current.drop(1)
}
