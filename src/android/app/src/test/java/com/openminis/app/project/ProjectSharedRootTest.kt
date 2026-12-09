package com.openminis.app.project

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [P2-project-space-fix] 项目根必须**跨会话共享**。
 *
 * 原来的设计把项目根放在 `<session workspace>/projects/<id>`，而每个会话的
 * workspace 是独立目录 —— 同一个项目在两个会话里是两个不同物理目录。
 * 那意味着"项目固定绑定工作目录"根本不成立：A 会话写进去的产物，B 会话
 * 看不见，项目目录也永远只有一个会话的量。
 *
 * 这些测试钉住新语义：全局目录 + PRoot 挂载点。
 */
class ProjectSharedRootTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `two sessions of the same project see the same directory`() {
        val filesDir = tmp.newFolder("files")
        val a = ProjectPolicy.ensureProjectRoot(filesDir, "p1")
        val b = ProjectPolicy.ensureProjectRoot(filesDir, "p1")
        assertNotNull(a)
        assertNotNull(b)
        assertEquals("both sessions must resolve to one physical dir", a!!.path, b!!.path)
    }

    @Test
    fun `project root is not under any session workspace`() {
        val filesDir = tmp.newFolder("files")
        val root = ProjectPolicy.ensureProjectRoot(filesDir, "p1")!!
        assertFalse(
            "project root must live outside minis-sessions",
            root.path.contains("minis-sessions"),
        )
        assertTrue(
            "project root must live under the global projects dir",
            root.path.contains(ProjectPolicy.GLOBAL_PROJECTS_SUBDIR),
        )
    }

    @Test
    fun `ensure creates the directory but resolve does not`() {
        val filesDir = tmp.newFolder("files")
        // resolve 只看不建：列表页不该在磁盘上留空目录。
        assertNull(ProjectPolicy.resolveProjectRoot(filesDir, "p2"))
        val made = ProjectPolicy.ensureProjectRoot(filesDir, "p2")
        assertNotNull(made)
        assertTrue(made!!.isDirectory)
        assertNotNull(ProjectPolicy.resolveProjectRoot(filesDir, "p2"))
    }

    @Test
    fun `project id cannot escape the global root`() {
        val filesDir = tmp.newFolder("files")
        for (bad in listOf("../etc", "a/b", "a.b", "", "x".repeat(65))) {
            assertNull("id '$bad' must be rejected", ProjectPolicy.workspaceSubdir(bad))
            assertNull("id '$bad' must not resolve", ProjectPolicy.projectRootDir(filesDir, bad))
        }
    }

    @Test
    fun `prompt fragment tells the model where the project root is`() {
        val fragment = ProjectPolicy.promptFragment(
            name = "研究项目",
            description = "做点研究",
            memoryEnabled = true,
            projectId = "p1",
        )!!
        assertTrue(
            "model must be told the shared workdir, otherwise it writes into the session workspace",
            fragment.contains("/var/minis/projects/p1"),
        )
        assertTrue(fragment.contains("研究项目"))
    }

    @Test
    fun `prompt fragment without project id keeps the old shape`() {
        val fragment = ProjectPolicy.promptFragment(
            name = "P",
            description = null,
            memoryEnabled = false,
        )!!
        assertTrue(fragment.startsWith("# Project: P"))
        assertTrue(fragment.contains("记忆已关闭"))
        assertFalse(fragment.contains("/var/minis/projects/"))
    }
}
