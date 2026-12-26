package com.openminis.app.project

import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ModelGroup
import com.openminis.app.data.model.ModelOverrides
import com.openminis.app.data.model.ThinkingLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [P-project-defaults] 项目默认模型 + 思考强度的纯逻辑：
 *  - 绑定 JSON 与 sessions.model_binding 同格式（ChatViewModel 的
 *    restoreFromBinding 直接吃得下）；
 *  - 坏数据一律降级成 null，不抛；
 *  - 思考强度按模型上限收敛，不能发出模型不支持的档位。
 */
class ProjectDefaultsTest {

    private fun entry(
        id: String,
        modelId: String,
        supportsReasoning: Boolean? = true,
        override: ThinkingLevel? = null,
    ) = ModelEntry(
        uuid = id,
        providerInstanceId = "inst",
        baseModel = LLMModel(
            id = modelId,
            displayName = modelId,
            provider = "openai",
            supportsReasoning = supportsReasoning,
        ),
        overrides = ModelOverrides(maxThinkingLevel = override),
    )

    @Test
    fun `entry binding round trips through the session binding format`() {
        val json = ProjectDefaults.entryBinding("entry-1")
        // 字符串键序由 JSONObject 实现决定（Android 是 LinkedHashMap，JVM
        // 测试是 HashMap），所以断言走解析，不钉死字面量。
        assertEquals(ProjectDefaults.Binding.Entry("entry-1"), ProjectDefaults.parseBinding(json))
        val obj = org.json.JSONObject(json)
        assertEquals("entry", obj.getString("type"))
        assertEquals("entry-1", obj.getString("entryId"))
    }

    @Test
    fun `group binding keeps the optional last entry id`() {
        val plain = ProjectDefaults.parseBinding(ProjectDefaults.groupBinding("g1"))
        assertEquals(ProjectDefaults.Binding.Group("g1", null), plain)
        val withLast = ProjectDefaults.parseBinding(ProjectDefaults.groupBinding("g1", "e9"))
        assertEquals(ProjectDefaults.Binding.Group("g1", "e9"), withLast)
    }

    @Test
    fun `bad binding json degrades to null instead of throwing`() {
        assertNull(ProjectDefaults.parseBinding(null))
        assertNull(ProjectDefaults.parseBinding(""))
        assertNull(ProjectDefaults.parseBinding("not json"))
        assertNull(ProjectDefaults.parseBinding("""{"type":"group"}"""))
        assertNull(ProjectDefaults.parseBinding("""{"type":"entry"}"""))
        assertNull(ProjectDefaults.parseBinding("""{"type":"weird","id":"x"}"""))
    }

    @Test
    fun `thinking level parse is case insensitive and unknown is null`() {
        assertEquals(ThinkingLevel.HIGH, ProjectDefaults.parseThinkingLevel("HIGH"))
        assertEquals(ThinkingLevel.HIGH, ProjectDefaults.parseThinkingLevel("high"))
        assertNull(ProjectDefaults.parseThinkingLevel(null))
        assertNull(ProjectDefaults.parseThinkingLevel(""))
        assertNull(ProjectDefaults.parseThinkingLevel("SUPREME"))
    }

    @Test
    fun `clamp never exceeds the model ceiling but keeps off`() {
        assertEquals(ThinkingLevel.HIGH, ProjectDefaults.clamp(ThinkingLevel.ULTRA, ThinkingLevel.HIGH))
        assertEquals(ThinkingLevel.MEDIUM, ProjectDefaults.clamp(ThinkingLevel.MEDIUM, ThinkingLevel.HIGH))
        assertEquals(ThinkingLevel.OFF, ProjectDefaults.clamp(ThinkingLevel.OFF, ThinkingLevel.HIGH))
    }

    @Test
    fun `entry ceiling honors the per-entry override`() {
        val capped = entry("e1", "deepseek-v4-chat", override = ThinkingLevel.LOW)
        assertEquals(ThinkingLevel.LOW, ProjectDefaults.ceilingFor(capped))
        val nonReasoning = entry("e2", "gpt-5.6-sol", supportsReasoning = false)
        assertEquals(ThinkingLevel.OFF, ProjectDefaults.ceilingFor(nonReasoning))
    }

    @Test
    fun `group ceiling is the highest member, not the lowest`() {
        val strong = entry("e1", "claude-opus-4-8")
        val weak = entry("e2", "mimo-v2.5-pro")
        val group = ModelGroup(id = "g1", name = "G", memberEntryIds = mutableListOf("e1", "e2"))
        assertEquals(
            ThinkingLevel.MAX,
            ProjectDefaults.ceilingFor(group, listOf(strong, weak)),
        )
    }

    @Test
    fun `resolved OFF differs from an unknown group and a HIGH ceiling is not MAX`() {
        val group = ModelGroup(id = "g", name = "G", memberEntryIds = mutableListOf("plain", "reasoning"))
        val plain = entry("plain", "text", supportsReasoning = false)
        val high = entry("reasoning", "mimo-v2.5-pro")
        assertEquals(ThinkingLevel.MAX, ProjectDefaults.ceilingFor(group, emptyList()))
        assertEquals(ThinkingLevel.OFF, ProjectDefaults.ceilingFor(group, listOf(plain)))
        assertEquals(ThinkingLevel.HIGH, ProjectDefaults.ceilingFor(group, listOf(plain, high)))
    }

    @Test
    fun `reuse only live matching group members and preserve pinned choices`() {
        val entry = entry("a", "text")
        val binding = ProjectDefaults.Binding.Group("g")
        assertTrue(ProjectDefaults.canReuseGroup(binding, "g", "a", listOf(entry)))
        assertTrue(!ProjectDefaults.canReuseGroup(binding, "other", "a", listOf(entry)))
        assertTrue(!ProjectDefaults.canReuseGroup(binding, "g", "a", emptyList()))
        assertTrue(!ProjectDefaults.canReuseGroup(binding.copy(lastEntryId = "b"), "g", "a", listOf(entry)))
        val selection = ProjectDefaults.currentBinding("g", "a")
        assertEquals(binding.copy(lastEntryId = "a"), ProjectDefaults.parseBinding(selection))
        assertEquals(ProjectDefaults.Binding.Entry("a"), ProjectDefaults.parseBinding(ProjectDefaults.currentBinding(null, "a")))
        assertNull(ProjectDefaults.currentBinding("g", null))
    }

    @Test
    fun `ceiling for a missing binding falls back to MAX so every tier stays selectable`() {
        assertEquals(
            ThinkingLevel.MAX,
            ProjectDefaults.ceilingForBinding(null, emptyList(), emptyList()),
        )
        assertEquals(
            ThinkingLevel.MAX,
            ProjectDefaults.ceilingForBinding(ProjectDefaults.Binding.Entry("missing"), emptyList(), emptyList()),
        )
    }

    @Test
    fun `selectable levels start with OFF and stop at the ceiling`() {
        val levels = ProjectDefaults.selectableLevels(ThinkingLevel.HIGH)
        assertEquals(
            listOf(ThinkingLevel.OFF, ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH),
            levels,
        )
        assertTrue(ThinkingLevel.ULTRA !in levels)
    }

    @Test
    fun `normalizeThinkingLevel stores canonical names and drops garbage`() {
        assertEquals("HIGH", ProjectPolicy.normalizeThinkingLevel(" high "))
        assertEquals("OFF", ProjectPolicy.normalizeThinkingLevel("OFF"))
        assertNull(ProjectPolicy.normalizeThinkingLevel(null))
        assertNull(ProjectPolicy.normalizeThinkingLevel(""))
        assertNull(ProjectPolicy.normalizeThinkingLevel("SUPREME"))
    }
}
