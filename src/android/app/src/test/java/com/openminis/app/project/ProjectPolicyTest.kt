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
        // [P2-project-space-fix] 项目根是全局的 `/var/minis/projects/<id>`，
        // 所以这里返回的是**单段目录名**，不再自带 `projects/` 前缀。
        assertEquals("abc-123_X", ProjectPolicy.workspaceSubdir("abc-123_X"))
        assertNull(ProjectPolicy.workspaceSubdir("../etc"))
        assertNull(ProjectPolicy.workspaceSubdir("a/b"))
        assertNull(ProjectPolicy.workspaceSubdir("a.b"))
        assertNull(ProjectPolicy.workspaceSubdir(""))
        assertNull(ProjectPolicy.workspaceSubdir("x".repeat(65)))
    }

    @Test
    fun `project root lives in the global projects dir, shared across sessions`() {
        // [P2-project-space-fix] 关键不变式：项目根**不在**任何会话 workspace 里。
        // 放在会话里意味着同一项目在两个会话中指向两个不同物理目录，
        // "固定绑定工作目录"就不成立。
        val filesDir = tmp.newFolder("files")
        val root = ProjectPolicy.ensureProjectRoot(filesDir, "p1")
        assertNotNull(root)
        assertEquals(
            File(filesDir, ProjectPolicy.GLOBAL_PROJECTS_SUBDIR + "/p1").canonicalPath,
            root!!.path,
        )
        // 同一个项目从任何"会话"看都是同一个目录。
        assertEquals(root.path, ProjectPolicy.resolveProjectRoot(filesDir, "p1")!!.path)
        assertNull(ProjectPolicy.resolveProjectRoot(filesDir, "../outside"))
    }

    @Test
    fun `project root refuses symlinked directory`() {
        val filesDir = tmp.newFolder("files")
        val outside = tmp.newFolder("outside")
        val projects = File(filesDir, ProjectPolicy.GLOBAL_PROJECTS_SUBDIR)
        projects.mkdirs()
        java.nio.file.Files.createSymbolicLink(File(projects, "p1").toPath(), outside.toPath())
        assertNull(ProjectPolicy.resolveProjectRoot(filesDir, "p1"))
    }

    @Test
    fun `project linux path is the pruned mount point`() {
        assertEquals("/var/minis/projects/p1", ProjectPolicy.projectLinuxPath("p1"))
        assertNull(ProjectPolicy.projectLinuxPath("a/b"))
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