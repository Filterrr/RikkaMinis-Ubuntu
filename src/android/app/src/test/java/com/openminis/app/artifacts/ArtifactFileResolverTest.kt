package com.openminis.app.artifacts

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ArtifactFileResolverTest {
    @Test fun `project path and workspace alias resolve to different intended roots`() {
        val dir = Files.createTempDirectory("managed-root").toFile()
        try {
            val ws = File(dir, "workspace").apply { mkdirs() }
            val projects = File(dir, "projects").apply { mkdirs() }
            val rel = "project/report.md"
            val intended = File(projects, rel).apply { parentFile.mkdirs(); writeText("project") }
            val alias = File(ws, rel).apply { parentFile.mkdirs(); writeText("session") }
            assertEquals(intended.canonicalFile, ArtifactFileResolver.resolve(ws, projects, "PROJECT_ROOT", rel))
            assertEquals(alias.canonicalFile, ArtifactFileResolver.resolve(ws, projects, "SESSION_WORKSPACE", rel))
            assertEquals(projects, ArtifactFileResolver.rootFor(ws, projects, "PROJECT_ROOT", rel))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `unknown root and unsafe relative paths cannot fall back to workspace`() {
        val dir = Files.createTempDirectory("unsafe-root").toFile()
        try {
            val ws = File(dir, "workspace").apply { mkdirs() }
            val projects = File(dir, "projects").apply { mkdirs() }
            assertNull(ArtifactFileResolver.resolve(ws, projects, "future-root", "a.txt"))
            for (rel in listOf("../x.txt", "/etc/passwd", "a/../../x", "a\\b", "p/../x.txt")) {
                assertNull(ArtifactFileResolver.rootFor(ws, projects, "PROJECT_ROOT", rel))
            }
            assertNull(ArtifactFileResolver.rootFor(ws, projects, "PROJECT_ROOT", "project"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `project symlinks cannot escape global project root`() {
        val dir = Files.createTempDirectory("symlink-root").toFile()
        try {
            val ws = File(dir, "workspace").apply { mkdirs() }
            val projects = File(dir, "projects").apply { mkdirs() }
            val outside = File(dir, "outside").apply { mkdirs() }
            File(outside, "report.md").writeText("outside")
            Files.createSymbolicLink(File(projects, "project").toPath(), outside.toPath())
            assertNull(ArtifactFileResolver.resolve(ws, projects, "PROJECT_ROOT", "project/report.md"))
        } finally { dir.deleteRecursively() }
    }
}
