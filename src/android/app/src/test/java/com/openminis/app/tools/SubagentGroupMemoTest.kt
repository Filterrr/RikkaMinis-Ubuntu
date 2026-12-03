package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** [feat/subagent-group-scratchpad] Board path, bounding, and the brief line. */
class SubagentGroupMemoTest {

    private fun tmp(): File = Files.createTempDirectory("groupmemo").toFile()

    @Test
    fun `blank group id disables the feature`() {
        assertEquals("", SubagentGroupMemo.pathFor(""))
        assertEquals("", SubagentGroupMemo.pathFor("   "))
    }

    @Test
    fun `path is stable and lives under the groups directory`() {
        val p = SubagentGroupMemo.pathFor("grp_abc-1")
        assertEquals(p, SubagentGroupMemo.pathFor("grp_abc-1"))
        assertTrue(p.startsWith(SubagentSkill.ARTIFACTS_DIR))
        assertTrue(p.endsWith("groups/grp_abc-1/memo.md"))
    }

    @Test
    fun `group ids are sanitized into a filesystem-safe component`() {
        assertEquals("a-b-c", SubagentGroupMemo.sanitize(" a/b:c "))
        assertFalse(SubagentGroupMemo.sanitize("../../etc").contains('/'))
        assertFalse(SubagentGroupMemo.sanitize("../..").contains('.'))
    }

    @Test
    fun `ensure creates the file with a header exactly once`() {
        val dir = tmp()
        val file = File(dir, "memo.md")
        SubagentGroupMemo.ensure(file)
        val first = file.readText()
        SubagentGroupMemo.ensure(file)
        assertEquals(first, file.readText())
        assertTrue(first.contains("Shared scratchpad"))
    }

    @Test
    fun `append bounds the line and survives a missing parent`() {
        val dir = tmp()
        val file = File(File(dir, "deep/nested"), "memo.md")
        assertTrue(SubagentGroupMemo.append(file, "z".repeat(2_000)))
        val line = file.readLines().last()
        assertTrue(line.length <= SubagentGroupMemo.MAX_LINE_CHARS + 2)
    }

    @Test
    fun `append flattens newlines so one finding stays one line`() {
        val dir = tmp()
        val file = File(dir, "memo.md")
        SubagentGroupMemo.append(file, "line one\nline two")
        assertTrue(file.readText().contains("- line one line two"))
    }

    @Test
    fun `readTail keeps the newest text when over budget`() {
        val dir = tmp()
        val file = File(dir, "memo.md")
        SubagentGroupMemo.append(file, "OLD-MARKER")
        // Each append is bounded on purpose (a model pasting a file body), so
        // fill the board with many lines rather than one huge one.
        repeat(30) { SubagentGroupMemo.append(file, "y".repeat(400)) }
        SubagentGroupMemo.append(file, "NEW-MARKER")
        val tail = SubagentGroupMemo.readTail(file, 1_000)
        assertTrue(tail.contains("NEW-MARKER"))
        assertFalse(tail.contains("OLD-MARKER"))
        assertTrue(tail.length <= 1_100)
    }

    @Test
    fun `null file is tolerated everywhere`() {
        assertNull(SubagentGroupMemo.ensure(null))
        assertFalse(SubagentGroupMemo.append(null, "x"))
        assertEquals("", SubagentGroupMemo.readTail(null))
    }

    @Test
    fun `brief is omitted for a run that is alone in its batch`() {
        assertEquals("", SubagentGroupMemo.briefLine("/var/minis/x/memo.md", 1))
        assertEquals("", SubagentGroupMemo.briefLine("", 4))
        assertTrue(SubagentGroupMemo.briefLine("/var/minis/x/memo.md", 4).contains("/var/minis/x/memo.md"))
    }

    @Test
    fun `brief states the shared ownership rule`() {
        val line = SubagentGroupMemo.briefLine("/var/minis/x/memo.md", 3)
        assertTrue(line.contains("same batch, 3 runs"))
        assertTrue(line.contains("Never rewrite or delete"))
    }
}