package com.openminis.app.tools

import com.openminis.app.ProductionSources
import com.openminis.app.agent.SoulRawEdit
import com.openminis.app.data.ContextOffload
import com.openminis.app.data.repository.MemoryRepository
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * [fix/memory-upstream-guards] The three protections Rikka's memory fork
 * dropped relative to upstream OpenMinis (v1.16, 91901db), plus the
 * XSessionDiag log line:
 *
 *  1. memory_write serialized under the same per-path lock file_write /
 *     file_edit hold, so one turn's parallel writes cannot drop an entry.
 *  2. A context-trim / offload placeholder copied into a tool argument is
 *     refused for EVERY tool, at the dispatch gate AND in the handlers.
 *  3. SOUL.md's user-profile frontmatter survives a raw edit through the
 *     memory file editor (SoulRawEdit), while backup/sync keeps the file
 *     byte-for-byte.
 *  4. The injected-daily-log diagnostic line names the files and the
 *     session, so "why did a new chat resume an old task" is answerable.
 *
 * Pure JVM: no Context is constructed, no shell, no Robolectric.
 */
class MemoryUpstreamGuardTest {

    private val tempDir = File(
        System.getProperty("java.io.tmpdir"),
        "mem-guard-${UUID.randomUUID().toString().take(8)}",
    )

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun repo(): MemoryRepository {
        val dir = File(tempDir, "minis-global/memory")
        dir.mkdirs()
        return MemoryRepository(dir)
    }

    private fun memoryDir(): File = File(tempDir, "minis-global/memory")

    // ── 1. memory_write is serialized + atomic ────────────────────────────

    @Test
    fun `writeMemory takes the shared per-path lock and commits atomically`() {
        val src = ProductionSources.read("data/repository/MemoryRepository.kt")
        val body = src.substringAfter("fun writeMemory(").substringBefore("// -- memory_get --")
        val lifecycle = ProductionSources.read("data/repository/MemoryLifecycle.kt")
        assertTrue("repository must delegate the actual append", body.contains("lifecycle.append(file, entry, options)"))
        assertTrue(
            "memory_write must hold the same per-path lock file_write/file_edit hold",
            lifecycle.contains("FileTransactions.withLocks(listOf(sidecar) + files() + extra, block)"),
        )
        assertTrue(
            "the log and metadata must be replaced through the atomic commit helper",
            lifecycle.contains("FileTransactions.commit(") && lifecycle.contains("FileTransactions.Change(file, before, next.toByteArray())"),
        )
        assertFalse(
            "a bare appendText would race a concurrent file_edit of the same log",
            body.contains("file.appendText("),
        )
    }

    @Test
    fun `sequential writes keep every entry`() {
        val repo = repo()
        repeat(5) { repo.writeMemory("entry-$it") }
        val log = memoryDir().listFiles()!!.single { it.name.endsWith(".md") }
        val text = log.readText()
        repeat(5) { assertTrue("entry-$it must be present", text.contains("entry-$it")) }
        assertEquals(5, Regex("<!-- ").findAll(text).count())
    }

    // ── 2. Placeholder arguments are refused for every tool ───────────────

    private val notice =
        "${ContextOffload.SYSTEM_REMINDER_OPEN}\n${ContextOffload.SYSTEM_NOTICE_TAG} " +
            "Argument shortened for context (812 chars). NOT the real value - never reuse it. " +
            "Starts with: «git status && git diff --stat»\n＜/system-reminder＞"

    private fun args(key: String, value: String) = JSONObject().put(key, value).put("tool_title", "t")

    @Test
    fun `isOffloadPlaceholder recognises the current and the legacy shape`() {
        assertTrue(ContextOffload.isOffloadPlaceholder(notice))
        assertTrue(ContextOffload.isOffloadPlaceholder("\n  $notice"))
        assertTrue(
            ContextOffload.isOffloadPlaceholder(
                ContextOffload.stub(4406, 15220, "${ContextOffload.LINUX_OFFLOADS_DIR}/tools/a.txt"),
            ),
        )
        // A bare envelope from another subsystem (bashism / privacy reminder)
        // is not an offload stub.
        assertFalse(
            ContextOffload.isOffloadPlaceholder(
                "${ContextOffload.SYSTEM_REMINDER_OPEN}be brief＜/system-reminder＞",
            ),
        )
        // A mid-body mention is genuine content.
        assertFalse(ContextOffload.isOffloadPlaceholder("notes:\n$notice"))
    }

    @Test
    fun `every tool refuses a notice in any argument and runs the real value`() {
        val calls = listOf(
            Triple("file_write", "content", "print('hello')\n"),
            Triple("file_edit", "new_string", "return 42"),
            Triple("shell_execute", "command", "ls -la /var/minis/workspace"),
            Triple("memory_write", "content", "The user prefers tabs."),
            Triple("subagent_task", "task", "Summarise the README."),
            Triple("file_read", "path", "/var/minis/workspace/a.txt"),
        )
        for ((tool, key, real) in calls) {
            assertEquals(
                "$tool must refuse the notice in `$key`",
                key,
                ContextOffload.placeholderArgumentKey(tool, args(key, notice)),
            )
            assertNotNull(
                "$tool: the gate refuses",
                ContextOffload.placeholderGate(tool, "toolu_1", args(key, notice).toString()),
            )
            assertNull("$tool: the real value runs", ContextOffload.placeholderArgumentKey(tool, args(key, real)))
            assertNull("$tool: the gate lets it through", ContextOffload.placeholderGate(tool, "toolu_1", args(key, real).toString()))
        }
    }

    @Test
    fun `what stays allowed`() {
        // file_edit's old_string is a search string: a placeholder just misses.
        assertNull(
            ContextOffload.placeholderArgumentKey(
                "file_edit",
                JSONObject().put("old_string", notice).put("new_string", "x"),
            ),
        )
        // Arguments that do not parse are left to the tool's own validation.
        assertNull(ContextOffload.placeholderGate("shell_execute", "toolu_1", "{not json"))
        // The neutral trimmed-argument value, whole-value only.
        assertNotNull(ContextOffload.placeholderArgumentKey("file_write", args("content", "[omitted]")))
        assertNull(ContextOffload.placeholderArgumentKey("file_write", args("content", "say [omitted] here")))
    }

    @Test
    fun `the refusal message says nothing ran and quotes no notice`() {
        val msg = ContextOffload.placeholderGate(
            "file_write",
            "toolu_1",
            JSONObject().put("path", "/var/minis/workspace/a.py").put("content", notice).toString(),
        )!!
        assertTrue(msg.startsWith("Error: This file_write call was NOT executed."))
        assertTrue(msg.contains("`content`"))
        assertTrue(msg.contains("You wrote it in this call yourself"))
        assertTrue(msg.contains("the file at /var/minis/workspace/a.py is unchanged"))
        assertTrue(msg.trimEnd().endsWith("Issue the call again with the complete `content` written out in full."))
        assertFalse("no pointer to a file to read", msg.contains("file_read"))
        assertFalse("the notice is not quoted", msg.contains(ContextOffload.SYSTEM_NOTICE_TAG))
    }

    @Test
    fun `the memory_write handler refuses the notice itself`() {
        val repo = repo()
        val result = MemoryTools.executeMemoryWrite(
            JSONObject().put("content", notice).put("tool_title", "save").toString(),
            repo,
        )
        assertFalse(result.success)
        assertTrue(result.output.contains("NOT executed"))
        assertTrue(
            "nothing may reach the daily log",
            memoryDir().listFiles().isNullOrEmpty(),
        )
    }

    @Test
    fun `the gate sits in front of every tool and the handlers check too`() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val entry = vm.indexOf("private suspend fun executeTool(")
        val gate = vm.indexOf("ContextOffload.placeholderGate(name, toolId, argsJson)", entry)
        val dispatch = vm.indexOf("when (name) {", entry)
        assertTrue("the gate is in executeTool", entry in 0 until gate)
        assertTrue("before any tool is dispatched", gate < dispatch)

        val shell = vm.indexOf("private suspend fun executeShellCommand(")
        val shellCheck = vm.indexOf("ContextOffload.placeholderRefusal(\"shell_execute\", \"command\", command", shell)
        assertTrue("the shell handler checks", shellCheck > shell)

        val mem = ProductionSources.read("tools/MemoryTools.kt")
        val memCheck = mem.indexOf("placeholderRefusal(\"memory_write\", \"content\", content")
        assertTrue("the memory handler checks", memCheck >= 0)
        assertTrue("before the memory is written", memCheck < mem.indexOf("repository.writeMemory(content)"))

        val fw = ProductionSources.read("tools/FileWriteTool.kt")
        assertTrue(
            "file_write checks its own content argument",
            fw.contains("placeholderRefusal(\"file_write\", \"content\", content"),
        )
        val fe = ProductionSources.read("tools/FileEditTool.kt")
        assertTrue(
            "file_edit checks new_string (old_string stays a search string)",
            fe.contains("placeholderRefusal(\"file_edit\", \"new_string\", newString"),
        )
    }

    // ── 3. SOUL.md profile lines survive a raw edit ───────────────────────

    private val soulOnDisk = """
        ---
        name: "Alice"
        style: "warm"
        lang: "zh"
        user_name: "Mia"
        user_name_at: 1794650000123
        user_call: "Mi"
        user_call_at: 1794650000456
        ---

        Be helpful.
    """.trimIndent()

    @Test
    fun `hidden strips the profile lines and restored puts them back`() {
        val shown = SoulRawEdit.hidden(soulOnDisk)
        assertFalse("the editor must not show the profile", shown.contains("user_name"))
        assertFalse(shown.contains("user_call"))
        assertTrue("everything else stays", shown.contains("name: \"Alice\""))
        assertTrue(shown.contains("Be helpful."))

        val saved = SoulRawEdit.restored(shown.replace("Be helpful.", "Be brief."), soulOnDisk)
        assertTrue(saved.contains("user_name: \"Mia\""))
        assertTrue(saved.contains("user_name_at: 1794650000123"))
        assertTrue(saved.contains("user_call: \"Mi\""))
        assertTrue(saved.contains("Be brief."))
        assertEquals(
            "a second cycle is a fixed point",
            saved,
            SoulRawEdit.restored(SoulRawEdit.hidden(saved), saved),
        )
    }

    @Test
    fun `restored drops profile lines the user typed by hand`() {
        // A hand-typed profile line inside the frontmatter (the editor hides
        // the stored ones, but a user can type the key back in).
        val handTyped = soulOnDisk.replace("lang: \"zh\"", "lang: \"zh\"\nuser_name: \"Hacker\"")
        val saved = SoulRawEdit.restored(handTyped, soulOnDisk)
        assertFalse("the stored profile wins", saved.contains("Hacker"))
        assertTrue(saved.contains("user_name: \"Mia\""))
    }

    @Test
    fun `a body-only edit without frontmatter still keeps the profile`() {
        val saved = SoulRawEdit.restored("just a body", soulOnDisk)
        assertTrue(saved.startsWith("---\n"))
        assertTrue(saved.contains("user_name: \"Mia\""))
        assertTrue(saved.contains("just a body"))
    }

    @Test
    fun `a file with no profile is byte-identical through hidden and restored`() {
        val plain = "---\nname: \"Bob\"\n---\n\nbody"
        assertEquals(plain, SoulRawEdit.hidden(plain))
        assertEquals(plain, SoulRawEdit.restored(plain, plain))
    }

    @Test
    fun `the repository routes SOUL through SoulRawEdit and backup through raw IO`() {
        val src = ProductionSources.read("data/repository/MemoryRepository.kt")
        assertTrue(
            "readFile hides the profile",
            src.contains("return if (name == SOUL_FILE) com.openminis.app.agent.SoulRawEdit.hidden(text) else text"),
        )
        assertTrue(
            "saveFile restores it",
            src.contains("file.writeText(com.openminis.app.agent.SoulRawEdit.restored(content, onDisk))"),
        )
        val backup = ProductionSources.read("backup/ConfigBackup.kt")
        val boundary = ProductionSources.read("backup/MemoryBackup.kt")
        assertTrue("config uses shared backup snapshot", backup.contains("MemoryBackup.export(memoryRepo, memoryFileNames)"))
        assertTrue("config uses shared manual restore boundary", backup.contains("MemoryBackup.restore(memoryRepo, memArr, automaticSync = isSyncMerge)"))
        assertTrue(
            "backup export must not go through the profile-stripping reader",
            boundary.contains("repo.readFileRaw(info.name)"),
        )
        assertTrue(
            "backup restore must not merge this device's profile over the payload",
            boundary.contains("repo.saveFileRaw(name, text)"),
        )
    }

    @Test
    fun `repository read and save round-trip the profile through the editor`() {
        val repo = repo()
        File(memoryDir(), "SOUL.md").writeText(soulOnDisk)

        val shown = repo.readFile("SOUL.md")
        assertFalse(shown.contains("user_name"))
        repo.saveFile("SOUL.md", shown.replace("Be helpful.", "Be brief."))

        val onDisk = File(memoryDir(), "SOUL.md").readText()
        assertTrue(onDisk.contains("user_name: \"Mia\""))
        assertTrue(onDisk.contains("Be brief."))
    }

    // ── 4. Memory file classification/order and structured SOUL saves ────

    @Test
    fun `append-ordered logs inject newest entries without reversing lines`() {
        val repo = repo()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        File(memoryDir(), "$today.md").writeText(
            "<!-- $today 09:00:00 -->\n## OLD\nold first\nold second\n\n" +
                "<!-- $today 10:00:00 -->\n## NEW\nnew first\nnew second\n\n",
        )

        val fragment = repo.loadRecentDailyMemoryFragment()!!
        assertTrue(fragment.indexOf("## NEW") < fragment.indexOf("## OLD"))
        assertTrue(fragment.indexOf("## NEW") < fragment.indexOf("new first"))
        assertTrue(fragment.indexOf("new first") < fragment.indexOf("new second"))
        assertTrue(fragment.indexOf("## OLD") < fragment.indexOf("old first"))
        assertTrue(fragment.indexOf("old first") < fragment.indexOf("old second"))
    }

    @Test
    fun `memory search and rollup sizing ignore SOUL and full dump keeps newest logs`() {
        val repo = repo()
        File(memoryDir(), "SOUL.md").writeText("---\nname: X\n---\n" + "persona\n".repeat(600))
        File(memoryDir(), "2026-08-25.md").writeText(
            "<!-- 2026-08-25 10:00:00 -->\nDAILY_LOG_MARKER\n",
        )

        assertFalse(repo.getMemory("persona", "daily").contains("SOUL.md"))
        assertFalse(repo.dailyLogSizeSummary()!!.contains("SOUL.md"))
        assertTrue(repo.getMemory("", "daily").contains("DAILY_LOG_MARKER"))

        val many = buildString {
            for (n in 1..40) {
                append("<!-- 2026-08-26 10:00:00 -->\n## ENTRY$n\n")
                repeat(20) { append("body $n-$it\n") }
            }
        }
        File(memoryDir(), "2026-08-26.md").writeText(many)
        val dump = repo.getMemory("", "daily")
        assertEquals("40", Regex("## ENTRY(\\d+)").find(dump)!!.groupValues[1])
    }

    @Test
    fun `entry mutations accept CRLF and use the shared transaction path`() {
        val repo = repo()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        File(memoryDir(), "$today.md").writeText(
            "<!-- $today 10:00:00 -->\r\n## NOTE\r\nold body\r\n\r\n",
        )

        assertTrue(
            repo.replaceEntryBody("## NOTE\nold body", "## NOTE\nnew body") is
                MemoryRepository.EntryMutationResult.Success,
        )
        assertTrue(File(memoryDir(), "$today.md").readText().contains("new body"))
        assertTrue(
            repo.revokeEntry("## NOTE\nnew body") is
                MemoryRepository.EntryMutationResult.Success,
        )

        val src = ProductionSources.read("data/repository/MemoryRepository.kt")
        val mutation = src.substringAfter("private fun mutateEntryFile")
        assertTrue(mutation.contains("lifecycle.mutateEntry(file, transform)"))
        val lifecycle = ProductionSources.read("data/repository/MemoryLifecycle.kt")
            .substringAfter("fun mutateEntry(").substringBefore("fun saveUnmanaged(")
        assertTrue(lifecycle.contains("locked(listOf(file))"))
        assertTrue(lifecycle.contains("FileTransactions.commit("))
        assertTrue(lifecycle.contains("FileTransactions.Change(sidecar"))
    }

    @Test
    fun `file list preview shows newest append-ordered entry`() {
        val repo = repo()
        File(memoryDir(), "2026-08-27.md").writeText(
            "<!-- 2026-08-27 09:00:00 -->\nOLDEST\n\n" +
                "<!-- 2026-08-27 18:00:00 -->\nNEWEST\n\n",
        )
        val preview = repo.listAllFiles().first { it.name == "2026-08-27.md" }.preview
        assertEquals("NEWEST", preview)
    }

    @Test
    fun `keyword search prefers newest entries within the line budget`() {
        val repo = repo()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        File(memoryDir(), "$today.md").writeText(buildString {
            for (n in 1..20) {
                append("<!-- $today 10:${n.toString().padStart(2, '0')}:00 -->\n## ENTRY$n\nneedle\n")
                repeat(10) { append("padding-$n-$it\n") }
                append("\n")
            }
        })

        val result = repo.getMemory("needle", "daily")
        val titles = Regex("(?m)^## ENTRY(\\d+)$")
            .findAll(result)
            .map { it.groupValues[1] }
            .toList()
        assertTrue("the newest matching entry must survive the 60-line cap: $titles", "20" in titles)
        assertTrue("older matching entries should be dropped first: $titles", "1" !in titles)
        assertTrue("results are returned newest-first", titles.first() == "20")
    }

    @Test
    fun `memory_get byte cap truncates oversized UTF-8 entries safely`() {
        val repo = repo()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        File(memoryDir(), "$today.md").writeText(
            "<!-- $today 10:00:00 -->\n## HUGE\nneedle ${"房".repeat(40_000)}\n",
        )

        val result = repo.getMemory("needle", "daily")
        val bytes = result.toByteArray(Charsets.UTF_8)
        assertTrue("memory_get must stay within the 30 KB hard cap: ${bytes.size}", bytes.size <= 30 * 1024)
        assertTrue(result.contains("Truncated"))
        assertFalse("UTF-8 truncation must not insert replacement characters", result.contains('\uFFFD'))
    }

    @Test
    fun `daily prompt injection obeys byte cap and reports actual omitted lines`() {
        val repo = repo()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        val oldBody = (1..180).joinToString("\n") { "old-$it" }
        val newBody = (1..40).joinToString("\n") { "new-$it" }
        val content = "<!-- $today 09:00:00 -->\n## OLD\n$oldBody\n\n" +
            "<!-- $today 10:00:00 -->\n## NEW\n$newBody\n\n"
        File(memoryDir(), "$today.md").writeText(content)

        val prompt = repo.loadRecentDailyMemoryFragment()!!
        val section = prompt.substringAfter("$today.md):\n")
        val displayedLines = section.substringBefore("\n... (").lines().size
        val actualOmitted = content.lines().size - displayedLines
        val reportedOmitted = Regex("\\.\\.\\. \\((\\d+) more lines")
            .find(prompt)!!.groupValues[1].toInt()
        assertEquals(actualOmitted, reportedOmitted)

        File(memoryDir(), "$today.md").writeText(
            "<!-- $today 10:00:00 -->\n## HUGE\n" + "记忆".repeat(40_000),
        )
        val hugePrompt = repo.loadRecentDailyMemoryFragment()!!
        assertTrue(
            "daily prompt must stay within its byte cap",
            hugePrompt.toByteArray(Charsets.UTF_8).size <= 30 * 1024,
        )
        assertTrue(hugePrompt.contains("daily memory injection truncated"))
        assertFalse(hugePrompt.contains('\uFFFD'))
    }

    @Test
    fun `keyword windows never borrow matches across timestamp entry boundaries`() {
        val repo = repo()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        File(memoryDir(), "$today.md").writeText(
            "<!-- $today 09:00:00 -->\n## NEW_ENTRY\nkeyword-new\n\n" +
                "<!-- $today 10:00:00 -->\n## OLD_ENTRY\nonly-older\n\n",
        )

        val result = repo.getMemory("keyword-new", "daily")
        assertTrue(result.contains("## NEW_ENTRY"))
        assertFalse("a context window must stop at the next timestamp marker", result.contains("## OLD_ENTRY"))
    }

    @Test
    fun `structured Soul serialization preserves profile frontmatter`() {
        val source = """---
name: "Mia"
style: "warm"
lang: "auto"
user_name: "阿明"
user_name_at: 1794650000123
user_call: "明哥"
user_call_at: 1794650000456
user_icon: "icon.png"
user_icon_at: 1794650000789
---

old body
""".trimIndent()
        val parsed = com.openminis.app.agent.SoulMDParser.parse(source)
        val saved = com.openminis.app.agent.SoulMDParser.serialize(parsed.copy(body = "new body"))
        assertTrue(saved.contains("user_name: \"阿明\""))
        assertTrue(saved.contains("user_call: \"明哥\""))
        assertTrue(saved.contains("user_icon: \"icon.png\""))
        assertTrue(saved.contains("new body"))
    }

    // ── 5. XSessionDiag names files and session ───────────────────────────

    @Test
    fun `the daily-log injection logs which files it injected`() {
        val src = ProductionSources.read("data/repository/MemoryRepository.kt")
        assertTrue(
            "the injection path must name the source files",
            src.contains("[XSessionDiag] memory/daily-inject"),
        )
        assertTrue("and the keyword tag", src.contains("DIAG_TASK_KEYWORDS"))
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        assertTrue(
            "the prompt build must tie the sizes to a session id",
            vm.contains("[XSessionDiag] prompt/memory: session="),
        )
    }

    @Test
    fun `the diagnostic line never changes what is injected`() {
        // The keyword scan is a log tag only: the fragment must be assembled
        // identically with and without a task keyword present.
        val repo = repo()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        File(memoryDir(), "$today.md").writeText("<!-- $today 09:00:00 -->\n## note\nA plain fact about the build.\n")
        val first = repo.loadRecentDailyMemoryFragment()!!

        File(memoryDir(), "$today.md").writeText("<!-- $today 09:00:00 -->\n## 任务\n下一步继续做这个任务。\n")
        val second = repo.loadRecentDailyMemoryFragment()!!

        assertTrue(first.contains("A plain fact"))
        assertTrue(second.contains("下一步继续做这个任务"))
        // Same wrapper either way: the header before the first log line.
        assertEquals(
            first.substringBefore("\n\n"),
            second.substringBefore("\n\n"),
        )
    }
}
