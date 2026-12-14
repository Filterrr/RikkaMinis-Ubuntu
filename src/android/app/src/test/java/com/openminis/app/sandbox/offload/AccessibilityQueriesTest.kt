package com.openminis.app.sandbox.offload

import org.junit.Assert.*
import org.junit.Test

class AccessibilityQueriesTest {
    private open class Node(
        override val text: String? = null,
        override val name: String = "View",
        override val description: String? = null,
        override val row: Int? = null,
        override val column: Int? = null,
        override val password: Boolean = false,
        override val clickable: Boolean = false,
        val children: List<QueryNode> = emptyList(),
    ) : QueryNode {
        override val childCount get() = children.size
        override fun child(index: Int): QueryNode? = children[index]
    }

    private val secret = object : Node(password = true, clickable = true) {
        override val text: String get() = error("password text read")
        override val description: String get() = error("password description read")
        override val childCount: Int get() = error("password subtree read")
    }

    private fun rows(root: Node, depth: Int = 20, limit: Int = 200) =
        AccessibilityQueries.table(listOf(root), depth, limit) { false }.map { row -> row.cells.map { it.text } }

    @Test fun nestedTableRowsExcludeOutsideLabelsAndPasswords() {
        val row = Node(name = "android.widget.TableRow", children = listOf(
            Node("A", children = listOf(Node("A"))), secret, Node(description = "B")))
        val root = Node(children = listOf(Node("outside"), Node(name = "TableLayout", children = listOf(row, row))))
        assertEquals(listOf(listOf("A", "B"), listOf("A", "B")), rows(root))
        assertEquals(listOf(listOf("A", "B")), rows(root, limit = 1))
        assertTrue(rows(root, depth = 2).isEmpty())
    }

    @Test fun collectionUsesSparseCoordinatesAndSortsBeforeLimiting() {
        val grid = Node(name = "RecyclerView", children = listOf(
            Node("later", "GridItem", row = 8, column = 1), Node("B", row = 3, column = 4),
            Node(row = 3, column = 0, children = listOf(Node("A"), secret))))
        val row = AccessibilityQueries.table(listOf(grid), 20, 1) { false }.single()
        assertEquals(3, row.index)
        assertEquals(listOf(0, 4), row.cells.map { it.column })
        assertEquals(listOf("A", "B"), row.cells.map { it.text })
    }

    @Test fun directChildrenAreSeparateRowsNotOneFlatList() {
        val root = Node(children = listOf(Node(children = listOf(Node("x"), Node("y"))), secret, Node(), Node("z")))
        assertEquals(listOf(listOf("x", "y"), listOf("z")), rows(root))
        assertTrue(rows(secret).isEmpty())
    }

    @Test fun nullChildAttemptsConsumeBudgetAndDeadlineStopsLookups() {
        var reads = 0
        val wide = object : Node() {
            override val childCount = Int.MAX_VALUE
            override fun child(index: Int): QueryNode? { reads++; return null }
        }
        rows(wide)
        assertEquals(4095, reads)
        reads = 0
        AccessibilityQueries.table(listOf(wide), 20, 2) { reads >= 3 }
        assertEquals(3, reads)
    }

    @Test fun watchMatchesSecondSiblingAndDetectReturnsFirst() {
        val root = Node(children = listOf(
            Node("First", "Dialog", clickable = true),
            Node("Second", "AlertDialog", children = listOf(secret, Node("OK", clickable = true)))))
        fun snapshot(wanted: String?) = AccessibilityQueries.waitDialog(
            { listOf(root) }, wanted, 0, 100, { 0L }, { error("unexpected sleep") })
        assertEquals("First", snapshot(null)?.message)
        val match = checkNotNull(snapshot("sEcOnD"))
        assertEquals("Second OK", match.message)
        assertEquals(listOf("OK"), match.buttons.map { it.text })
        assertNull(snapshot("First Second"))
    }

    @Test fun pollsFreshRootsAndDoesNotPollAtDeadline() {
        var now = 0L
        var polls = 0
        val sleeps = mutableListOf<Long>()
        fun watch(target: String) = AccessibilityQueries.waitDialog(
            { polls++; listOf(Node("$polls", "Dialog")) }, target, 75, 1, { now }, { sleeps.add(it); now += it })
        assertNull(watch("none"))
        assertEquals(listOf(50L, 25L), sleeps)
        assertEquals(2, polls)
        assertEquals("4", watch("4")?.message)
        assertEquals(125L, now)
    }

    @Test fun rejectsLateRootWithoutAnotherSleep() {
        var now = 0L
        assertNull(AccessibilityQueries.waitDialog(
            { now = 101; listOf(Node("late", "Dialog")) }, null, 100, 100,
            { now }, { error("unexpected sleep") }))
    }
}
