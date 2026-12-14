package com.openminis.app.sandbox.offload

/** Read-only view. No action API, and no registry writes until a dialog matches. */
internal interface QueryNode {
    val password: Boolean
    val name: String
    val text: CharSequence?
    val description: CharSequence?
    val clickable: Boolean
    val row: Int?
    val column: Int?
    val childCount: Int
    fun child(index: Int): QueryNode?
}

internal object AccessibilityQueries {
    data class Cell(val text: String, val className: String, val column: Int)
    data class Row(val index: Int, val cells: List<Cell>)
    data class Button(val text: String, val node: QueryNode)
    data class Dialog(val message: String, val buttons: List<Button>)

    // Charge even null/password child lookups. Depth is absolute from the requested root.
    private class Scan(val depthLimit: Int, val expired: () -> Boolean) {
        private var remaining = 4096
        fun nodes(roots: List<QueryNode>) = sequence {
            suspend fun SequenceScope<Pair<QueryNode, Int>>.walk(node: QueryNode, depth: Int) {
                if (expired() || node.password) return
                yield(node to depth)
                if (depth >= depthLimit) return
                for (i in 0 until node.childCount) {
                    if (remaining <= 0 || expired()) break
                    remaining--
                    node.child(i)?.let { walk(it, depth + 1) }
                }
            }
            for (root in roots) {
                if (remaining <= 0 || expired()) break
                remaining--
                walk(root, 0)
            }
        }
    }

    private class Part(val name: String, val text: String, val row: Int?, val column: Int?) {
        val children = mutableListOf<Part>()
        val isRow get() = name.endsWith("Row", ignoreCase = true)
        fun descendants(): Sequence<Part> = sequence {
            yield(this@Part)
            for (child in children) yieldAll(child.descendants())
        }
        fun labels(): Sequence<Part> = sequence {
            var found = false
            for (child in children) for (label in child.labels()) {
                found = true
                yield(label)
            }
            if (!found && text.isNotEmpty()) yield(this@Part)
        }
    }

    fun table(roots: List<QueryNode>, maxDepth: Int, maxRows: Int, expired: () -> Boolean): List<Row> {
        val forest = mutableListOf<Part>()
        val path = mutableListOf<Part>()
        var table: Part? = null
        var tableDepth = -1
        var chars = 131072
        for ((node, depth) in Scan(maxDepth, expired).nodes(roots)) {
            if (depth <= tableDepth || chars <= 0) break
            val limit = minOf(2048, chars)
            val text = (node.text?.take(limit)?.takeIf { it.isNotBlank() } ?: node.description?.take(limit))
                ?.toString()?.trim().orEmpty()
            chars -= text.length
            val part = Part(node.name, text, node.row?.takeIf { it >= 0 }, node.column?.takeIf { it >= 0 })
            while (path.size > depth) path.removeAt(path.lastIndex)
            (path.lastOrNull()?.children ?: forest).add(part)
            path.add(part)
            if (table == null && !part.isRow && part.row == null && !part.name.endsWith("Cell") &&
                (part.name.contains("Table", true) || part.name.contains("Grid", true))) {
                table = part
                tableDepth = depth
            }
        }
        val root = table ?: forest.firstOrNull { tree -> tree.descendants().any { it.isRow || it.row != null } }
            ?: forest.firstOrNull() ?: return emptyList()
        val explicit = root.descendants().filter { it.isRow }.toList()
        val items = root.descendants().filter { it.row != null }.toList()
        if (explicit.isEmpty() && items.isNotEmpty()) {
            return items.groupBy { it.row!! }.toSortedMap().asSequence().mapNotNull { (index, parts) ->
                val cells = parts.sortedBy { it.column ?: Int.MAX_VALUE }.mapIndexedNotNull { i, part ->
                    val text = part.labels().joinToString(" ") { it.text }
                    if (text.isEmpty()) null else Cell(text, part.name, part.column ?: i)
                }
                if (cells.isEmpty()) null else Row(index, cells)
            }.take(maxRows).toList()
        }
        val rows = explicit.ifEmpty { root.children.ifEmpty { listOf(root) } }
        return rows.asSequence().map { row ->
            row.labels().mapIndexed { i, label -> Cell(label.text, label.name, label.column ?: i) }
                .sortedBy { it.column }.toList()
        }.filter { it.isNotEmpty() }.take(maxRows).mapIndexed { i, cells -> Row(i, cells) }.toList()
    }

    private fun dialog(roots: List<QueryNode>, wanted: String?, expired: () -> Boolean): Dialog? {
        var start = -1
        val message = StringBuilder()
        val buttons = mutableListOf<Button>()
        fun match(): Dialog? {
            if (start < 0 || expired()) return null
            val text = message.toString().trim()
            return if (wanted == null || text.contains(wanted, ignoreCase = true)) Dialog(text, buttons) else null
        }
        for ((node, depth) in Scan(40, expired).nodes(roots)) {
            if (depth <= start) {
                match()?.let { return it }
                start = -1
                message.clear()
                buttons.clear()
            }
            if (start < 0) {
                if (depth > 30 || !node.name.contains("Dialog")) continue
                start = depth
            }
            val text = node.text?.take(4096)?.toString()?.takeIf { it.isNotBlank() } ?: continue
            if (depth - start <= 5 && message.length < 16384) message.append(text.take(16383 - message.length)).append(' ')
            if (depth - start <= 10 && node.clickable && buttons.size < 64) buttons.add(Button(text, node))
        }
        return match()
    }

    /** Zero timeout means one bounded snapshot (also used by detect), never a sleep. */
    fun waitDialog(
        roots: () -> List<QueryNode>, wanted: String?, timeoutMs: Long, intervalMs: Long,
        now: () -> Long, sleep: (Long) -> Unit,
    ): Dialog? {
        val timeout = timeoutMs.coerceIn(0L, 120_000L)
        val interval = intervalMs.coerceIn(50L, 2000L)
        val end = now() + timeout
        do {
            val scanEnd = minOf(if (timeout == 0L) Long.MAX_VALUE else end, now() + 2000L)
            dialog(roots(), wanted) { now() >= scanEnd }?.let { return it }
            val remaining = end - now()
            if (remaining <= 0) break
            sleep(minOf(interval, remaining))
        } while (now() < end)
        return null
    }
}
