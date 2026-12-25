package com.openminis.app.backup

import com.openminis.app.data.ScheduledTask
import com.openminis.app.backup.BackupExtendedSections.Merge
import com.openminis.app.backup.BackupExtendedSections.ProjectRow
import com.openminis.app.backup.BackupExtendedSections.WorkflowTemplateRow
import com.openminis.app.backup.BackupExtendedSections.WorkflowVersionRow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [feat/extended-backup] 项目 / 工作流 / 定时任务的记录与合并规则。
 *
 * 这几条是"备份了但恢复不出东西"最容易发生的地方：
 *  - 过期的一次性任务被搬过来，要么立刻补跑、要么永远不跑；
 *  - 每日任务的时间戳留在过去，rescheduleAll 会把它当过期一次性任务删掉；
 *  - 同 id 的本地新数据被包里的旧数据覆盖；
 *  - 导出记录漏字段，恢复时静默变默认值。
 */
class BackupExtendedSectionsTest {

    private fun json(text: String): JsonObject = BackupFormat.json.parseToJsonElement(text).jsonObject

    private fun daily(h: Int, m: Int, now: Long): Long {
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = now }
        cal.set(java.util.Calendar.HOUR_OF_DAY, h)
        cal.set(java.util.Calendar.MINUTE, m)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= now) cal.add(java.util.Calendar.DAY_OF_MONTH, 1)
        return cal.timeInMillis
    }

    // -- Projects ------------------------------------------------------------

    @Test
    fun `a project survives export then import field for field`() {
        val p = ProjectRow(
            id = "proj-1",
            name = "重构",
            description = "把备份改成可扩展的",
            workspaceSubdir = "proj-1",
            defaultModelBinding = "group:g1",
            memoryEnabled = false,
            skillsAllowJson = """["a","b"]""",
            createdAt = 1_700_000_000_000,
            updatedAt = 1_700_000_060_000,
            archivedAt = null,
        )
        val rec = BackupExtendedSections.projectRecord(p).jsonObject
        val back = (BackupExtendedSections.projectFromRecord(rec, null) as Merge.Apply).value
        assertEquals(p, back)
    }

    @Test
    fun `a project default thinking level survives export then import`() {
        val p = ProjectRow(
            id = "proj-tl",
            name = "思考强度",
            description = null,
            workspaceSubdir = "proj-tl",
            defaultModelBinding = "entry:e1",
            memoryEnabled = true,
            skillsAllowJson = null,
            createdAt = 1_700_000_000_000,
            updatedAt = 1_700_000_060_000,
            archivedAt = null,
            defaultThinkingLevel = "HIGH",
        )
        val rec = BackupExtendedSections.projectRecord(p).jsonObject
        val back = (BackupExtendedSections.projectFromRecord(rec, null) as Merge.Apply).value
        assertEquals("HIGH", back.defaultThinkingLevel)
    }

    @Test
    fun `an old package without the thinking field restores as unspecified`() {
        val rec = json("""{"id":"abc","name":"n","updatedAt":"2026-01-01T00:00:00Z"}""")
        val back = (BackupExtendedSections.projectFromRecord(rec, null) as Merge.Apply).value
        assertNull(back.defaultThinkingLevel)
    }

    @Test
    fun `an archived project keeps its archive stamp`() {
        val p = ProjectRow(
            id = "proj-2", name = "old", description = null, workspaceSubdir = "proj-2",
            defaultModelBinding = null, memoryEnabled = true, skillsAllowJson = null,
            createdAt = 1_700_000_000_000, updatedAt = 1_700_000_060_000,
            archivedAt = 1_700_000_090_000,
        )
        val rec = BackupExtendedSections.projectRecord(p).jsonObject
        val back = (BackupExtendedSections.projectFromRecord(rec, null) as Merge.Apply).value
        assertEquals(1_700_000_090_000, back.archivedAt)
    }

    /**
     * 恢复是合并，不是镜像：本地更新的改名不能被旧包覆盖。
     */
    @Test
    fun `an older backup never overwrites a newer local project`() {
        val local = ProjectRow(
            id = "proj-3", name = "renamed", description = null, workspaceSubdir = "proj-3",
            defaultModelBinding = null, memoryEnabled = true, skillsAllowJson = null,
            createdAt = 1_700_000_000_000, updatedAt = 1_700_000_999_000,
            archivedAt = null,
        )
        val rec = BackupExtendedSections.projectRecord(
            local.copy(name = "old", updatedAt = 1_700_000_100_000),
        ).jsonObject
        assertEquals(
            Merge.Stale("proj-3"),
            BackupExtendedSections.projectFromRecord(rec, local),
        )
    }

    /** 老包/别的导出方没写 workspaceSubdir：按 id 推导，而不是变成一行空目录名。 */
    @Test
    fun `a project record without workspaceSubdir derives it from the id`() {
        val rec = json("""{"id":"abc-123","name":"n","updatedAt":"2026-01-01T00:00:00Z"}""")
        val back = (BackupExtendedSections.projectFromRecord(rec, null) as Merge.Apply).value
        assertEquals("abc-123", back.workspaceSubdir)
    }

    // -- Workflows -----------------------------------------------------------

    @Test
    fun `a workflow template survives export then import`() {
        val t = WorkflowTemplateRow(
            id = "tpl-1", name = "夜间巡检", description = "每晚跑一遍",
            currentVersion = 3, createdAt = 1_700_000_000_000, updatedAt = 1_700_000_500_000,
        )
        val rec = BackupExtendedSections.workflowTemplateRecord(t).jsonObject
        val back = (BackupExtendedSections.workflowTemplateFromRecord(rec, null) as Merge.Apply).value
        assertEquals(t, back)
    }

    @Test
    fun `a workflow version keeps its definition and permission fingerprint`() {
        val v = WorkflowVersionRow(
            id = "v-1", templateId = "tpl-1", version = 2,
            definitionJson = """{"steps":[]}""", contentSha256 = "abc",
            createdAt = 1_700_000_000_000, createdBy = "user", permissionFingerprint = "fp",
        )
        val rec = BackupExtendedSections.workflowVersionRecord(v).jsonObject
        assertEquals(v, BackupExtendedSections.workflowVersionFromRecord(rec))
    }

    // -- Scheduled tasks -----------------------------------------------------

    @Test
    fun `a scheduled task round-trips its configuration`() {
        val t = ScheduledTask(
            id = "task-1", label = "早报", prompt = "总结昨天的日志",
            sessionId = "s1", triggerAtMillis = 1_800_000_000_000L, daily = true,
            mode = ScheduledTask.MODE_AGENT, enabled = true, maxMinutes = 20,
            outputMode = ScheduledTask.OUTPUT_NEW, outputSessionId = null,
            agentRole = "Reviewer", silentWhenOk = true,
        )
        val rec = BackupExtendedSections.scheduledTaskRecord(t).jsonObject
        val back = BackupExtendedSections.scheduledTaskFromRecord(rec, now = 1_700_000_000_000L) { h, m, n ->
            daily(h, m, n)
        }
        assertNotNull(back)
        assertEquals(t.id, back!!.id)
        assertEquals(t.prompt, back.prompt)
        assertEquals(t.triggerAtMillis, back.triggerAtMillis)
        assertEquals(t.mode, back.mode)
        assertEquals(t.maxMinutes, back.maxMinutes)
        assertEquals(t.outputMode, back.outputMode)
        assertEquals(t.agentRole, back.agentRole)
        assertTrue(back.silentWhenOk)
    }

    /**
     * 运行结果属于源设备：恢复后必须是空的，否则新设备会显示"这个任务已经
     * 跑过了"，而它其实一次都没跑。
     */
    @Test
    fun `run results never travel with the task`() {
        val t = ScheduledTask(
            id = "task-2", label = "x", prompt = "y",
            triggerAtMillis = 1_800_000_000_000L, daily = true,
            lastRunAtMillis = 1_799_000_000_000L, lastStatus = ScheduledTask.STATUS_OK,
            lastSummary = "ok", lastSessionId = "old-session",
        )
        val rec = BackupExtendedSections.scheduledTaskRecord(t).jsonObject
        assertNull("lastStatus must not even be written", rec["lastStatus"])
        val back = BackupExtendedSections.scheduledTaskFromRecord(rec, 1_700_000_000_000L) { h, m, n ->
            daily(h, m, n)
        }!!
        assertEquals(0L, back.lastRunAtMillis)
        assertEquals("", back.lastStatus)
        assertEquals("", back.lastSummary)
        assertNull(back.lastSessionId)
    }

    /** 三个月前的一次性提醒不该在今天复活。 */
    @Test
    fun `an expired one-shot task is not restored`() {
        val t = ScheduledTask(
            id = "task-3", label = "reminder", prompt = "buy milk",
            triggerAtMillis = 1_700_000_000_000L, daily = false,
        )
        val rec = BackupExtendedSections.scheduledTaskRecord(t).jsonObject
        val now = 1_750_000_000_000L
        assertNull(BackupExtendedSections.scheduledTaskFromRecord(rec, now) { h, m, n -> daily(h, m, n) })
    }

    /**
     * 每日任务的时间戳留在过去 → rescheduleAll 会把它当过期一次性任务删掉。
     * 必须推进到下一个未来时刻。
     */
    @Test
    fun `an expired daily task is advanced to the next occurrence`() {
        val now = 1_750_000_000_000L
        val past = 1_700_000_000_000L
        val t = ScheduledTask(
            id = "task-4", label = "daily", prompt = "run",
            triggerAtMillis = past, daily = true,
        )
        val rec = BackupExtendedSections.scheduledTaskRecord(t).jsonObject
        val back = BackupExtendedSections.scheduledTaskFromRecord(rec, now) { h, m, n ->
            daily(h, m, n)
        }!!
        assertTrue("must be in the future: ${back.triggerAtMillis} vs $now", back.triggerAtMillis > now)
        // 时分保持不变 —— 用户设的是"每天 9:00"，不是"每天此刻"。
        val a = java.util.Calendar.getInstance().apply { timeInMillis = past }
        val b = java.util.Calendar.getInstance().apply { timeInMillis = back.triggerAtMillis }
        assertEquals(a.get(java.util.Calendar.HOUR_OF_DAY), b.get(java.util.Calendar.HOUR_OF_DAY))
        assertEquals(a.get(java.util.Calendar.MINUTE), b.get(java.util.Calendar.MINUTE))
    }

    @Test
    fun `a future task keeps its exact trigger time`() {
        val now = 1_700_000_000_000L
        val t = ScheduledTask(
            id = "task-5", label = "future", prompt = "go",
            triggerAtMillis = 1_700_000_600_000L, daily = false,
        )
        val rec = BackupExtendedSections.scheduledTaskRecord(t).jsonObject
        val back = BackupExtendedSections.scheduledTaskFromRecord(rec, now) { h, m, n -> daily(h, m, n) }!!
        assertEquals(1_700_000_600_000L, back.triggerAtMillis)
    }

    /** 缺 id / prompt 的记录读不出来 —— 不能造出一个空任务。 */
    @Test
    fun `a task record without id or prompt is unreadable`() {
        val now = 1_700_000_000_000L
        assertNull(
            BackupExtendedSections.scheduledTaskFromRecord(
                json("""{"prompt":"x","triggerAtMillis":1800000000000}"""), now,
            ) { h, m, n -> daily(h, m, n) },
        )
        assertNull(
            BackupExtendedSections.scheduledTaskFromRecord(
                json("""{"id":"a","prompt":"  ","triggerAtMillis":1800000000000}"""), now,
            ) { h, m, n -> daily(h, m, n) },
        )
    }

    /** 同 id 的本地任务整体保留：ScheduledTask 没有 updatedAt，猜就是错。 */
    @Test
    fun `a local task with the same id is never replaced`() {
        val local = listOf(
            ScheduledTask(id = "t1", label = "local", prompt = "p", triggerAtMillis = 1L, daily = true),
        )
        val incoming = ScheduledTask(
            id = "t1", label = "from backup", prompt = "other", triggerAtMillis = 2L, daily = true,
        )
        assertNull(BackupExtendedSections.mergeScheduledTask(local, incoming))
        val merged = BackupExtendedSections.mergeScheduledTask(
            local,
            incoming.copy(id = "t2"),
        )
        assertEquals(listOf("t1", "t2"), merged!!.map { it.id })
    }

    /** 提示词上限在恢复时也要夹住：包里的内容不可信。 */
    @Test
    fun `a restored prompt is bounded`() {
        val long = "y".repeat(ScheduledTask.MAX_PROMPT_CHARS + 500)
        val rec = json(
            """{"id":"a","prompt":"$long","triggerAtMillis":1800000000000,"daily":true}""",
        )
        val back = BackupExtendedSections.scheduledTaskFromRecord(rec, 1_700_000_000_000L) { h, m, n ->
            daily(h, m, n)
        }!!
        assertEquals(ScheduledTask.MAX_PROMPT_CHARS, back.prompt.length)
    }

    // -- Category wiring -----------------------------------------------------

    /**
     * 四个分类必须都是"可备份"的，否则 UI 根本不会显示勾选框，用户以为
     * 功能没做。
     */
    @Test
    fun `all four fork categories are backupable`() {
        for (cat in listOf(
            BackupCategory.PROJECTS, BackupCategory.WORKFLOWS,
            BackupCategory.SUB_AGENTS, BackupCategory.SCHEDULED_TASKS,
        )) {
            assertTrue("$cat must be backupable", cat in BackupCategory.backupable)
            assertEquals(cat, BackupCategory.fromKey(cat.key))
        }
    }

    /**
     * 项目带文件树，其余三个不带。带错了会让"单文件大小上限"对一个没有
     * 文件的分类生效，UI 就会显示一个没有意义的选项。
     */
    @Test
    fun `only projects carries a file tree among the new categories`() {
        assertTrue(BackupCategory.PROJECTS.carriesFileTree)
        for (cat in listOf(
            BackupCategory.WORKFLOWS, BackupCategory.SUB_AGENTS, BackupCategory.SCHEDULED_TASKS,
        )) {
            assertTrue("$cat must not carry a file tree", !cat.carriesFileTree)
        }
    }

    /**
     * WebDAV 轻量文档没有这些分类的段落，所以它们必须是 package-only ——
     * 否则上传摘要会告诉用户"项目已推到服务器"。
     */
    @Test
    fun `the new categories are package-only`() {
        assertEquals(
            setOf(
                BackupCategory.PROJECTS, BackupCategory.WORKFLOWS,
                BackupCategory.SUB_AGENTS, BackupCategory.SCHEDULED_TASKS,
            ),
            BackupCategory.packageOnly,
        )
    }

    /** 项目索引文件不能和 chats 里的 `projects.jsonl` 同名，否则两个 writer 互相截断。 */
    @Test
    fun `the project index file does not collide with the chats section`() {
        assertTrue(BackupExtendedSections.PROJECTS_FILE != "projects")
    }
}
