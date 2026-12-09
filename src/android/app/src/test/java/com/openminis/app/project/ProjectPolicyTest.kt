package com.openminis.app.project

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [P2-project-space] 项目纯逻辑：名字校验、子目录推导、根目录解析、提示词片段。
 *
 * 重点是**不许越界**和**不许静默丢内容**：
 *  - id 里出现 `/` 或 `..` 就等于让调用方拼路径；
 *  - 说明超 8KB 要截断并写明截了多少，不能让模型以为这就是全部。
 */
class ProjectPolicyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `name must be non-blank single line within limit`() {
        assertEquals("工作", ProjectPolicy.normalizeName("  工作  "))
        assertNull(ProjectPolicy.normalizeName("   "))
        assertNull(ProjectPolicy.normalizeName("带\n换行"))
        assertNull(ProjectPolicy.normalizeName("x".repeat(ProjectPolicy.MAX_NAME_CHARS + 1)))
        assertEquals(
            "x".repeat(ProjectPolicy.MAX_NAME_CHARS),
            ProjectPolicy.normalizeName("x".repeat(ProjectPolicy.MAX_NAME_CHARS)),
        )
    }

    @Test
    fun `description is trimmed and hard-capped`() {
        assertNull(ProjectPolicy.normalizeDescription(null))
        assertNull(ProjectPolicy.normalizeDescription("   "))
        assertEquals("说明", ProjectPolicy.normalizeDescription("  说明 "))
        val long = "y".repeat(ProjectPolicy.MAX_DESCRIPTION_CHARS + 50)
        assertEquals(ProjectPolicy.MAX_DESCRIPTION_CHARS, ProjectPolicy.normalizeDescription(long)!!.length)
    }

    @Test
    fun `workspace subdir rejects ids that could build a path`() {
        assertEquals("projects/abc-123_X", ProjectPolicy.workspaceSubdir("abc-123_X"))
        assertNull(ProjectPolicy.workspaceSubdir("../etc"))
        assertNull(ProjectPolicy.workspaceSubdir("a/b"))
        assertNull(ProjectPolicy.workspaceSubdir("a.b"))
        assertNull(ProjectPolicy.workspaceSubdir(""))
        assertNull(ProjectPolicy.workspaceSubdir("x".repeat(65)))
    }

    @Test
    fun `project root stays inside the session workspace`() {
        val ws = tmp.newFolder("workspace")
        File(ws, "projects/p1").mkdirs()
        val root = ProjectPolicy.resolveProjectRoot(ws, "p1")
        assertNotNull(root)
        assertEquals(File(ws, "projects/p1").canonicalPath, root!!.path)
        assertNull(ProjectPolicy.resolveProjectRoot(ws, "../outside"))
    }

    @Test
    fun `project root refuses symlinked directory`() {
        val ws = tmp.newFolder("workspace")
        val outside = tmp.newFolder("outside")
        File(ws, "projects").mkdirs()
        java.nio.file.Files.createSymbolicLink(File(ws, "projects/p1").toPath(), outside.toPath())
        assertNull(ProjectPolicy.resolveProjectRoot(ws, "p1"))
    }

    @Test
    fun `prompt fragment has header and body`() {
        val fragment = ProjectPolicy.promptFragment("工作", "这是一个测试项目", memoryEnabled = true)!!
        assertTrue(fragment.startsWith("# Project: 工作"))
        assertTrue(fragment.contains("这是一个测试项目"))
        assertFalse(fragment.contains("记忆已关闭"))
    }

    @Test
    fun `prompt fragment says memory is off when it is`() {
        val fragment = ProjectPolicy.promptFragment("工作", null, memoryEnabled = false)!!
        assertTrue(fragment.contains("记忆已关闭"))
    }

    @Test
    fun `prompt fragment header only when no description`() {
        val fragment = ProjectPolicy.promptFragment("工作", "   ", memoryEnabled = true)!!
        assertEquals("# Project: 工作", fragment)
    }

    @Test
    fun `prompt fragment truncates with an explicit byte count`() {
        // 4KB 的汉字 = 12KB UTF-8，必然超 8KB 预算。
        val body = "字".repeat(4096)
        val fragment = ProjectPolicy.promptFragment("大项目", body, memoryEnabled = true)!!
        assertTrue("must announce truncation", fragment.contains("project description truncated:"))
        assertTrue("must state how many bytes were dropped", fragment.contains("not included"))
        assertTrue(
            "fragment must respect the byte budget",
            fragment.toByteArray(Charsets.UTF_8).size <= ProjectPolicy.MAX_PROMPT_BYTES + 200,
        )
        // 不许把多字节字符切坏。
        assertFalse(fragment.contains("\uFFFD"))
    }

    @Test
    fun `truncation keeps valid utf8 for mixed content`() {
        val body = ("abc" + "汉".repeat(3000) + "tail")
        val fragment = ProjectPolicy.promptFragment("p", body, memoryEnabled = false)!!
        assertFalse(fragment.contains("\uFFFD"))
        assertTrue(fragment.contains("truncated"))
        // 逐字解码必须成功（上面 contains \uFFFD 只是粗查，这里做严格校验）。
        val bytes = fragment.toByteArray(Charsets.UTF_8)
        val decoded = String(bytes, Charsets.UTF_8)
        assertEquals(fragment, decoded)
    }
}