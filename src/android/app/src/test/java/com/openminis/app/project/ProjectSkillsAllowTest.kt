package com.openminis.app.project

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [P2-project-space-fix] 项目 Skills 白名单语义。
 *
 * 三条必须钉死的规则：
 *  - null = 不限（沿用全局/会话开关）
 *  - `[]` = 一个都不许（用户取消勾选全部，意图是"别用 skill"，不是"随便用"）
 *  - 坏 JSON 不能被当成"不限" —— 那是把一次收紧操作变成放开
 */
class ProjectSkillsAllowTest {

    @Test
    fun `null means unrestricted`() {
        assertNull(ProjectSkillsAllow.parse(null))
        assertTrue(ProjectSkillsAllow.allows(null, "anything"))
    }

    @Test
    fun `an empty array means nothing is allowed, not everything`() {
        val allow = ProjectSkillsAllow.parse("[]")
        assertEquals(emptySet<String>(), allow)
        assertFalse(
            "empty allow-list must deny, otherwise unchecking everything silently opens everything",
            ProjectSkillsAllow.allows(allow, "researcher"),
        )
    }

    @Test
    fun `listed skills are allowed and others denied`() {
        val allow = ProjectSkillsAllow.parse("""["researcher","writer"]""")
        assertEquals(setOf("researcher", "writer"), allow)
        assertTrue(ProjectSkillsAllow.allows(allow, "researcher"))
        assertFalse(ProjectSkillsAllow.allows(allow, "shell-hacker"))
    }

    @Test
    fun `blank entries are dropped instead of matching everything`() {
        val allow = ProjectSkillsAllow.parse("""["", "  ", "ok"]""")
        assertEquals(setOf("ok"), allow)
    }

    @Test
    fun `malformed json is reported, not silently treated as unrestricted`() {
        assertTrue(ProjectSkillsAllow.isMalformed("{not json"))
        assertTrue(ProjectSkillsAllow.isMalformed(""""a string""""))
        assertFalse(ProjectSkillsAllow.isMalformed("""["a"]"""))
        assertFalse(ProjectSkillsAllow.isMalformed(null))
        // 解析失败返回 null（不限），但调用方靠 isMalformed 能识别出来。
        assertNull(ProjectSkillsAllow.parse("{not json"))
    }

    @Test
    fun `encode round trips and keeps the deny-all shape`() {
        assertEquals("""["a","b"]""", ProjectSkillsAllow.encode(setOf("a", "b")))
        assertEquals("[]", ProjectSkillsAllow.encode(emptySet()))
        assertNull(ProjectSkillsAllow.encode(null))
        assertEquals(emptySet<String>(), ProjectSkillsAllow.parse(ProjectSkillsAllow.encode(emptySet())))
    }
}
