package com.openminis.app.backup

import java.io.File

/** A snapshot, never an instruction to write. Keep bounded examples, not record bodies. */
data class RestoreReview(val sections: Map<String, Section>) {
    enum class Action { ADD, OVERWRITE, CONFLICT, UNAVAILABLE, UNKNOWN }

    class Section {
        private val counts = mutableMapOf<Action, Int>()
        private val examples = mutableMapOf<Action, MutableList<String>>()
        fun count(action: Action) = counts[action] ?: 0
        fun samples(action: Action): List<String> = examples[action].orEmpty()

        internal fun record(action: Action, id: String? = null, amount: Int = 1) {
            if (amount <= 0) return
            counts[action] = count(action) + amount
            if (!id.isNullOrBlank()) {
                val list = examples.getOrPut(action) { mutableListOf() }
                if (list.size < 3) list.add(id.take(64).filterNot { it.isISOControl() })
            }
        }

        internal fun applyRow(isNew: Boolean, id: String) =
            record(if (isNew) Action.ADD else Action.OVERWRITE, id)

        internal fun file(target: File, logicalPath: String) {
            if (target.exists() && !target.isFile) record(Action.UNAVAILABLE, logicalPath)
            else applyRow(!target.exists(), logicalPath)
        }
    }

    internal companion object {
        fun allowed(failures: List<String>, selected: Set<String>, plan: RestoreReview?): Boolean =
            failures.isEmpty() && selected.isNotEmpty() && plan?.sections?.keys == selected

        fun matches(file: File, expected: String, digest: (File) -> String): Boolean =
            file.isFile && runCatching { digest(file) == expected }.getOrDefault(false)

        // Only canonical instance IDs are portable. Never carry an arbitrary imported string.
        private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        fun providerId(id: String, replacement: () -> String): String = if (uuid.matches(id)) id else replacement()
    }
}
