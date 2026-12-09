package com.openminis.app.artifacts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [P0-artifacts] 编辑画布草稿策略。
 *
 * 编辑的核心不是"能改字"，而是"不会拿旧底稿盖掉新内容"。这里把
 * stale base、编码还原、选区替换三条钉死。
 */
class EditCanvasDraftTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `draft rejects stale base and preserves encoding`() {
        val raw = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "a\r\nb\r\n".toByteArray()
        val base = ArtifactTreeScan.hashOf(tmp.newFile("d.txt").also { it.writeBytes(raw) })!!
        val draft = EditDraftPolicy.create("d.txt", base, raw)!!
        assertEquals("a\nb", draft.text)

        val stale = EditDraftPolicy.canSave(draft, "c".repeat(64))
        assertTrue(stale is EditDraftPolicy.SaveVerdict.StaleBase)
        assertEquals("c".repeat(64), (stale as EditDraftPolicy.SaveVerdict.StaleBase).actualSha256)

        val ready = EditDraftPolicy.canSave(draft, base)
        assertTrue(ready is EditDraftPolicy.SaveVerdict.Ready)
        assertTrue((ready as EditDraftPolicy.SaveVerdict.Ready).bytes.contentEquals(raw))
    }

    @Test
    fun `draft rejects deleted base`() {
        val raw = "x\n".toByteArray()
        val base = ArtifactTreeScan.hashOf(tmp.newFile("e.txt").also { it.writeBytes(raw) })!!
        val draft = EditDraftPolicy.create("e.txt", base, raw)!!
        val verdict = EditDraftPolicy.canSave(draft, null)
        assertTrue(verdict is EditDraftPolicy.SaveVerdict.StaleBase)
        assertNull((verdict as EditDraftPolicy.SaveVerdict.StaleBase).actualSha256)
    }

    @Test
    fun `draft creation rejects bad hash binary and oversize`() {
        assertNull(EditDraftPolicy.create("a.txt", "nope", "x".toByteArray()))
        assertNull(EditDraftPolicy.create("a.bin", "a".repeat(64), byteArrayOf(0, 1)))
        val oversize = ByteArray((ArtifactPathPolicy.MAX_EDITABLE_TEXT_BYTES + 1).toInt())
        assertNull(EditDraftPolicy.create("big.txt", "a".repeat(64), oversize))
    }

    @Test
    fun `selection replacement only touches the selected range`() {
        val text = "hello world"
        assertNull(EditDraftPolicy.applySelection(text, 2, 2, "x"))
        assertNull(EditDraftPolicy.applySelection(text, -1, 3, "x"))
        assertNull(EditDraftPolicy.applySelection(text, 3, 2, "x"))
        assertNull(EditDraftPolicy.applySelection(text, 0, text.length + 1, "x"))
        assertEquals("hello there", EditDraftPolicy.applySelection(text, 6, 11, "there"))
        assertEquals("HELLO world", EditDraftPolicy.applySelection(text, 0, 5, "HELLO"))
    }

    @Test
    fun `draft save renders crlf without bom intact`() {
        val raw = "a\r\nb\r\n".toByteArray()
        val base = ArtifactTreeScan.hashOf(tmp.newFile("f.txt").also { it.writeBytes(raw) })!!
        val draft = EditDraftPolicy.create("f.txt", base, raw)!!
        val ready = EditDraftPolicy.canSave(draft, base) as EditDraftPolicy.SaveVerdict.Ready
        assertFalse(String(ready.bytes).contains("\r\r"))
        assertTrue(ready.bytes.contentEquals(raw))
    }
}
