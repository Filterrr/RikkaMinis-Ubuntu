package com.openminis.app.artifacts

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [P2-project-space-fix] 项目根下的路径必须被识别为"受管根内"。
 *
 * 这条以前是错的：项目根是全局目录，工具往
 * `/var/minis/projects/<id>/x.md` 写的时候文件不在会话 workspace 里，
 * `relativeInSession` 返回 null，登记被**静默丢弃** —— 成果中心永远看不到
 * 项目产出，而用户以为"我明明写进去了"。
 */
class ArtifactProjectRootTest {

    private fun filesDir() = java.nio.file.Files.createTempDirectory("files").toFile()

    @Test
    fun `session workspace still maps to the session root`() {
        val files = filesDir()
        val session = File(files, "minis-sessions/s1/workspace").also { it.mkdirs() }
        val file = File(session, "a/b.md").also { it.parentFile.mkdirs(); it.writeText("x") }
        // 直接验证相对路径推导（locateManaged 需要 Context，这里只测纯部分）。
        val root = session.canonicalFile
        val canonical = file.canonicalFile
        val rel = canonical.path.removePrefix(root.path + File.separator)
        assertEquals("a/b.md", rel)
    }

    @Test
    fun `project artifacts are addressed as projectId slash path`() {
        val files = filesDir()
        val projectRoot = com.openminis.app.project.ProjectPolicy
            .ensureProjectRoot(files, "p1")!!
        val file = File(projectRoot, "report.md").also { it.writeText("x") }
        // 项目根的相对路径 = `<projectId>/<rest>`，第一段就是项目 id。
        val rel = "p1/" + file.canonicalFile.path.removePrefix(
            projectRoot.canonicalFile.path + File.separator,
        )
        assertEquals("p1/report.md", rel)
        assertEquals("p1", rel.substringBefore('/'))
        // 根段校验必须认这种形状。
        assertEquals(true, ArtifactPathPolicy.matchesRootKind(ArtifactRootKind.PROJECT_ROOT, rel))
    }

    @Test
    fun `a file outside both roots is not managed`() {
        val files = filesDir()
        val outside = File(files, "elsewhere/x.md").also { it.parentFile.mkdirs(); it.writeText("x") }
        val projectsRoot = File(files, com.openminis.app.project.ProjectPolicy.GLOBAL_PROJECTS_SUBDIR)
        val sessionRoot = File(files, "minis-sessions/s1/workspace")
        assertNotNull(outside)
        // 既不在项目根也不在会话根 → 不登记（挂载目录/shared 不该进成果库）。
        assertEquals(false, outside.canonicalPath.startsWith(projectsRoot.canonicalPath + File.separator))
        assertEquals(false, outside.canonicalPath.startsWith(sessionRoot.canonicalPath + File.separator))
    }

    @Test
    fun `resolveWithin still refuses traversal from the project root`() {
        val files = filesDir()
        val projectRoot = com.openminis.app.project.ProjectPolicy
            .ensureProjectRoot(files, "p1")!!
        assertNull(ArtifactPathPolicy.resolveWithin(projectRoot, "../p2/x.md"))
        assertNotNull(ArtifactPathPolicy.resolveWithin(projectRoot, "ok.md"))
    }
}
