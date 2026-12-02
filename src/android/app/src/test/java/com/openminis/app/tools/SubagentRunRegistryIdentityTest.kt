package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [batch1] 去重注册的身份维度回归：任务文本相同但执行身份不同 → 必须
 * 各跑各的；显式 idempotency_key 是独立命名空间。
 */
class SubagentRunRegistryIdentityTest {

    private fun reg() = SubagentRunRegistry()

    @Test
    fun `same text different identity does not merge`() {
        val r = reg()
        val a = r.registerOrReuse(
            "b1", "s", "s", "审查调度逻辑", "t", 4,
            identityKey = "role=reviewer",
        )
        val b = r.registerOrReuse(
            "b2", "s", "s", "审查调度逻辑", "t", 4,
            identityKey = "role=coder",
        )
        assertFalse(a.reused)
        assertFalse(b.reused)
        assertEquals(2, r.runs.value.size)
    }

    @Test
    fun `same text same identity still merges`() {
        val r = reg()
        val a = r.registerOrReuse("b1", "s", "s", "审查调度逻辑", "t", 4, identityKey = "role=x")
        val b = r.registerOrReuse("b2", "s", "s", "审查调度逻辑", "t", 4, identityKey = "role=x")
        assertTrue(b.reused)
        assertEquals(a.run.id, b.run.id)
    }

    @Test
    fun `distinct pure-Chinese tasks never merge`() {
        val r = reg()
        r.registerOrReuse("b1", "s", "s", "审查子代理调度逻辑", "t", 4)
        val b = r.registerOrReuse("b2", "s", "s", "审查子代理权限逻辑", "t", 4)
        assertFalse("P0: 中文任务被误吞", b.reused)
        assertEquals(2, r.runs.value.size)
    }

    @Test
    fun `explicit idempotency keys namespace the dedupe`() {
        val r = reg()
        val a = r.registerOrReuse("b1", "s", "s", "same brief", "t", 4, idempotencyKey = "left")
        val b = r.registerOrReuse("b2", "s", "s", "same brief", "t", 4, idempotencyKey = "right")
        val again = r.registerOrReuse("b3", "s", "s", "same brief", "t", 4, idempotencyKey = "left")
        assertFalse(a.reused)
        assertFalse("different keys are intentional copies", b.reused)
        assertTrue("same key joins the live run", again.reused)
        assertEquals(a.run.id, again.run.id)
        assertEquals(2, r.runs.value.size)
    }

    @Test
    fun `keyed and unkeyed spawns do not cross-match`() {
        val r = reg()
        r.registerOrReuse("b1", "s", "s", "same brief", "t", 4)
        val keyed = r.registerOrReuse("b2", "s", "s", "same brief", "t", 4, idempotencyKey = "k")
        assertFalse(keyed.reused)
    }

    @Test
    fun `early probe agrees with atomic registration`() {
        val r = reg()
        r.registerOrReuse("b1", "s", "s", "审查调度", "t", 4, identityKey = "role=a")
        assertNull(
            "probe must not see a twin under another identity",
            r.findActiveDuplicate("s", "审查调度", identityKey = "role=b"),
        )
        assertEquals(
            "probe must see the twin under the same identity",
            r.runs.value.first().id,
            r.findActiveDuplicate("s", "审查调度", identityKey = "role=a")?.id,
        )
    }

    @Test
    fun `allowReuse false always creates a fresh run`() {
        val r = reg()
        r.registerOrReuse("b1", "s", "s", "q", "t", 4)
        val forced = r.registerOrReuse("b2", "s", "s", "q", "t", 4, allowReuse = false)
        assertFalse(forced.reused)
        assertNull(r.findActiveDuplicate("s", "q", allowReuse = false))
    }
}