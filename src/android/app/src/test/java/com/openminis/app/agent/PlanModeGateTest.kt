package com.openminis.app.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/main-agent-plan-mode] Behaviour tests for the main-agent plan gate.
 *
 * Two layers under test, and they must agree:
 *  - [PlanModeGate.check] is the RUNTIME gate (what actually happens);
 *  - [PlanModeGate.schemaVisible] is the SCHEMA gate (what the model is
 *    shown). A tool visible in the schema but refused at runtime is a lie
 *    the model will act on; a tool refused in the schema but allowed at
 *    runtime is a hole.
 *
 * The shell classifier is fail-closed: every command that is not on the
 * read-only list (or a read-only form of a dual-use command) must be
 * denied. These tests pin that with the exact mutations plan mode exists to
 * stop — writes, patches, installs, git pushes — plus the innocent research
 * commands it must NOT block, because a gate that cries wolf gets bypassed.
 */
class PlanModeGateTest {

    private fun cmd(command: String): String =
        JSONObject().put("command", command).put("tool_title", "t").toString()

    private fun check(tool: String, args: String = """{"tool_title":"t"}""") =
        PlanModeGate.check(planMode = true, toolName = tool, argsJson = args)

    private fun allowed(tool: String, args: String = """{"tool_title":"t"}""") =
        assertNull("expected $tool to be allowed: $args", check(tool, args))

    private fun denied(tool: String, args: String = """{"tool_title":"t"}""") {
        val r = check(tool, args)
        assertNotNull("expected $tool to be denied: $args", r)
        assertTrue("denial must be explicit: $r", r!!.startsWith("DENIED by plan mode"))
    }

    // ─── Mode off is a no-op ─────────────────────────────────────────────

    @Test
    fun `plan mode off allows everything`() {
        assertNull(PlanModeGate.check(false, "file_write", """{"path":"/x"}"""))
        assertNull(PlanModeGate.check(false, "shell_execute", cmd("rm -rf /tmp/x")))
        assertNull(PlanModeGate.check(false, "spawn_agent", """{"query":"q"}"""))
    }

    // ─── Tool-level gates ────────────────────────────────────────────────

    @Test
    fun `write tools are denied`() {
        denied("file_write", """{"path":"/var/minis/workspace/x"}""")
        denied("file_edit", """{"path":"/x","old_string":"a","new_string":"b"}""")
        denied("apply_patch", """{"patch":"p"}""")
        denied("memory_write", """{"content":"c"}""")
        denied("memory_rollup")
        denied("schedule_task", """{"action":"add"}""")
        denied("spawn_agent", """{"query":"q"}""")
        denied("shell_job", """{"action":"start","command":"ls"}""")
    }

    @Test
    fun `read-only research tools are allowed`() {
        allowed("file_read", """{"path":"/var/minis/workspace/x"}""")
        allowed("read_image", """{"path":"/tmp/a.png"}""")
        allowed("browser_use", """{"action":"navigate","url":"https://example.com"}""")
        allowed("web_search", """{"query":"kotlin"}""")
        allowed("todo_write", """{"todos":[]}""")
        allowed("agent_status")
        allowed("ask_user", """{"question":"q"}""")
        allowed("list_agents")
        allowed("memory_get", """{"keywords":"x"}""")
    }

    @Test
    fun `schema and runtime agree on every tool either knows`() {
        for (tool in PlanModeGate.SCHEMA_TOOLS) {
            // A schema-visible tool must not be blanket-denied at runtime
            // (shell is validated per command, so it is allowed only for a
            // read-only command — covered separately).
            if (tool == "shell_execute") {
                allowed(tool, cmd("ls /tmp"))
            } else {
                allowed(tool)
            }
        }
    }

    @Test
    fun `unknown tool denied`() {
        denied("bash")
        denied("send_email")
    }

    // ─── Shell: read-only commands pass ──────────────────────────────────

    @Test
    fun `research commands pass`() {
        val ok = listOf(
            "ls -la /var/minis/workspace",
            "cat README.md",
            "head -50 src/android/app/build.gradle.kts",
            "tail -n 20 log.txt",
            "rg -n 'fun main' src",
            "grep -rn TODO src/android",
            "find . -name '*.kt' | head -20",
            "wc -l src/main.kt",
            "git status",
            "git log --oneline -10",
            "git diff HEAD~1",
            "git show 087b057 --stat",
            "git branch -a",
            "git tag -l",
            "git remote -v",
            "git config --get user.name",
            "sed -n '1,40p' file.kt",
            "jq '.name' package.json",
            "pwd && ls",
            "cat a | grep b | wc -l",
            "LANG=C grep -r x .",
            "ls /nonexistent 2>/dev/null",
            "cat /tmp/x 2>&1 | head -5",
        )
        for (c in ok) {
            assertNull("expected read-only: $c", check("shell_execute", cmd(c)))
        }
    }

    // ─── Shell: mutations fail closed ────────────────────────────────────

    @Test
    fun `file mutations are denied`() {
        val bad = listOf(
            "rm -rf /tmp/x",
            "mv a b",
            "cp a b",
            "touch x",
            "mkdir -p x",
            "chmod +x x",
            "echo hi > file.txt",
            "cat a >> b",
            "echo x | tee out.txt",
            "sed -i 's/a/b/' f.kt",
            "find . -name '*.tmp' -delete",
            "find . -exec rm {} \\;",
            "sort -o out.txt in.txt",
            "date -s '2020-01-01'",
            "hostname newname",
        )
        for (c in bad) {
            assertNotNull("expected denial: $c", check("shell_execute", cmd(c)))
        }
    }

    @Test
    fun `launchers and substitution are denied`() {
        val bad = listOf(
            "python3 script.py",
            "bash -c 'rm x'",
            "sh -c ls",
            "xargs rm",
            "echo \$(whoami)",
            "echo `id`",
            "eval ls",
            "sudo ls",
            "timeout 5 ls",
        )
        for (c in bad) {
            assertNotNull("expected denial: $c", check("shell_execute", cmd(c)))
        }
    }

    @Test
    fun `git mutations are denied`() {
        val bad = listOf(
            "git push",
            "git push origin main",
            "git commit -m x",
            "git checkout main",
            "git switch main",
            "git reset --hard",
            "git clean -fd",
            "git merge x",
            "git rebase main",
            "git branch -D old",
            "git branch newbranch",
            "git tag v1.0",
            "git tag -a v1 -m msg",
            "git stash pop",
            "git stash drop",
            "git reflog expire --all",
            "git config user.name x",
            "git remote add origin url",
            "git remote set-url origin url",
            "git submodule update",
        )
        for (c in bad) {
            assertNotNull("expected denial: $c", check("shell_execute", cmd(c)))
        }
    }

    @Test
    fun `git reads survive the narrow classification`() {
        val ok = listOf(
            "git log --oneline --all --graph",
            "git diff --stat HEAD",
            "git show --name-only HEAD",
            "git rev-parse HEAD",
            "git ls-files src | head",
            "git blame file.kt",
            "git reflog show HEAD",
            "git stash list",
            "git config --list",
            "git config --get remote.origin.url",
            "git remote show origin",
        )
        for (c in ok) {
            assertNull("expected read-only: $c", check("shell_execute", cmd(c)))
        }
    }

    @Test
    fun `blank command denied`() {
        denied("shell_execute", cmd("   "))
        denied("shell_execute", """{"tool_title":"t"}""")
    }

    @Test
    fun `denial message points at the unlock path`() {
        val r = check("file_write", """{"path":"/x"}""")!!
        assertTrue(r.contains("/plan go"))
        assertTrue(r.contains("<task-plan>"))
    }

    @Test
    fun `directive states the same contract as the gate`() {
        // The directive must not promise tools the gate refuses, and must
        // name the approval command the denial message points at. This is
        // the contradiction that broke the sub-agent plan contract once.
        for (tool in listOf("file_write", "file_edit", "apply_patch", "spawn_agent")) {
            assertTrue(
                "directive must name the refused tool $tool",
                PlanModeGate.DIRECTIVE.contains(tool),
            )
        }
        assertTrue(PlanModeGate.DIRECTIVE.contains("/plan go"))
        assertTrue(PlanModeGate.DIRECTIVE.contains("task-plan"))
        assertEquals("task-plan", PlanModeGate.PLAN_TAG)
    }

    @Test
    fun `schema set contains no write tools`() {
        for (tool in listOf("file_write", "file_edit", "apply_patch", "memory_write", "spawn_agent", "schedule_task")) {
            assertFalse("$tool must not be schema-visible in plan mode", PlanModeGate.schemaVisible(tool))
        }
        assertTrue(PlanModeGate.schemaVisible("file_read"))
        assertTrue(PlanModeGate.schemaVisible("shell_execute"))
    }
}
