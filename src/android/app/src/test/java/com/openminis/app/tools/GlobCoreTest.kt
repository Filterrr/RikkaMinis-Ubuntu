package com.openminis.app.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobCoreTest {

    @Test
    fun `star does not cross directories`() {
        assertTrue(GlobCore.matches("*.kt", "Main.kt"))
        assertTrue(GlobCore.matches("*.kt", "src/deep/Main.kt"))
        assertFalse(GlobCore.matches("*.kt", "Main.java"))
    }

    @Test
    fun `path pattern is anchored to the relative path`() {
        assertTrue(GlobCore.matches("src/*.kt", "src/Main.kt"))
        assertFalse(GlobCore.matches("src/*.kt", "src/deep/Main.kt"))
        assertFalse(GlobCore.matches("src/*.kt", "other/src/Main.kt"))
    }

    @Test
    fun `double star crosses directories including zero`() {
        assertTrue(GlobCore.matches("src/**/*.kt", "src/Main.kt"))
        assertTrue(GlobCore.matches("src/**/*.kt", "src/a/b/c/Main.kt"))
        assertTrue(GlobCore.matches("**/*.md", "README.md"))
        assertTrue(GlobCore.matches("**/*.md", "a/b/README.md"))
    }

    @Test
    fun `question mark matches exactly one non-slash char`() {
        assertTrue(GlobCore.matches("file?.txt", "file1.txt"))
        assertFalse(GlobCore.matches("file?.txt", "file12.txt"))
        assertFalse(GlobCore.matches("file?.txt", "file/.txt"))
    }

    @Test
    fun `brace alternation`() {
        assertTrue(GlobCore.matches("*.{kt,java}", "A.kt"))
        assertTrue(GlobCore.matches("*.{kt,java}", "A.java"))
        assertFalse(GlobCore.matches("*.{kt,java}", "A.py"))
    }

    @Test
    fun `brace alternation accepts wildcards inside`() {
        assertTrue(GlobCore.matches("*.{kt,md}", "Main.kt"))
        assertTrue(GlobCore.matches("*.{kt,md}", "README.md"))
        assertFalse(GlobCore.matches("*.{kt,md}", "a.txt"))
        assertTrue(GlobCore.matches("src/{*.kt,*.java}", "src/A.java"))
        assertFalse(GlobCore.matches("src/{*.kt,*.java}", "src/A.py"))
    }

    @Test
    fun `dot and plus in names are literal`() {
        assertTrue(GlobCore.matches("v1.0+.txt", "v1.0+.txt"))
        assertFalse(GlobCore.matches("v1.0+.txt", "v1x0+.txt"))
    }

    @Test
    fun `match-all shortcuts`() {
        assertTrue(GlobCore.isMatchAll("*"))
        assertTrue(GlobCore.isMatchAll("**"))
        assertFalse(GlobCore.isMatchAll("*.kt"))
    }
}
