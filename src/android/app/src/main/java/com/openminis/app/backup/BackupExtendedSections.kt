package com.openminis.app.backup

import com.openminis.app.data.ScheduledTask
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * [feat/extended-backup] 项目 / 工作流 / 子智能体 / 定时任务这四个分类的
 * 线上记录与合并规则。
 *
 * 为什么单独一个文件、而且**不引用任何 Room 实体**：
 *  - 导出要 Context + Room，导入要事务 + DAO，但"包里这条记录长什么样、
 *    和本机那条该不该合并"是纯逻辑。放在这里，裸 JVM 就能把"旧包不覆盖
 *    新数据""过期一次性任务不复活"这些最容易假报的分支穷举掉 —— 上一版
 *    把规则写在 DAO 循环里，只能靠源码 grep 测，等于没测。
 *  - 四个分类都是 fork 自有扩展：老版本 App 读到不认识的分类会忽略，
 *    iOS 读到不认识的记录类型也会跳过 —— 多写不会破坏对方。
 *
 * 三条跨分类的硬规则：
 *  1. **绝不删本机数据**。恢复是合并，不是镜像；包里没有的行不代表要删。
 *  2. **同 id 比更新时间**，旧的不覆盖新的（与会话/folder 一致）。
 *  3. **运行态不搬**。工作流 run 的历史属于某台设备，定时任务的"正在跑"
 *     状态跨设备没有意义 —— 搬过去只会让新设备显示一个永远不会结束的
 *     运行中。
 */
object BackupExtendedSections {

    const val PROJECT_RECORD = "ProjectV2"
    const val WORKFLOW_TEMPLATE_RECORD = "WorkflowTemplateV1"
    const val WORKFLOW_VERSION_RECORD = "WorkflowTemplateVersionV1"
    const val SCHEDULED_TASK_RECORD = "ScheduledTaskV1"

    /**
     * 扩展的项目索引。**不能**叫 `projects`：chats 分类已经用同名文件写
     * 一份"最小项目行"来保证会话的 projectId 有归属，两个 writer 打开同一
     * 个路径会互相截断。
     */
    const val PROJECTS_FILE = "projects_index"
    const val WORKFLOW_TEMPLATES_FILE = "workflow_templates"
    const val WORKFLOW_VERSIONS_FILE = "workflow_template_versions"
    const val SCHEDULED_TASKS_FILE = "scheduled_tasks"

    // -- Merge result --------------------------------------------------------

    /**
     * 与会话/folder 同构的三态结果。**不用** [BackupRecordMapper.Decoded]：
     * 那个泛型参数是 Room 实体，这个文件必须能在没有 Room 的 JVM 上编译。
     */
    sealed interface Merge<out T> {
        /** 没有 id：这条记录放不进去。 */
        object Unreadable : Merge<Nothing>

        /** 可读，但本机那条一样新或更新；保留本机。 */
        data class Stale(val id: String) : Merge<Nothing>

        data class Apply<T>(val id: String, val value: T, val isNew: Boolean) : Merge<T>
    }

    /** 严格更新才采纳（与会话/folder 同一条规则）。 */
    fun incomingWins(existingUpdatedAt: Long?, incomingUpdatedAt: Long): Boolean =
        existingUpdatedAt == null || incomingUpdatedAt > existingUpdatedAt

    // -- Projects ------------------------------------------------------------

    /**
     * 项目行的纯数据投影。导入侧把它转成 ProjectEntity —— 转换放在有 Room
     * 的那一侧，这个文件才保持可测。
     */
    data class ProjectRow(
        val id: String,
        val name: String,
        val description: String?,
        val workspaceSubdir: String,
        val defaultModelBinding: String?,
        val memoryEnabled: Boolean,
        val skillsAllowJson: String?,
        val createdAt: Long,
        val updatedAt: Long,
        val archivedAt: Long?,
        /** [P-project-defaults] 项目默认思考强度（ThinkingLevel.name）；null = 不指定。 */
        val defaultThinkingLevel: String? = null,
    )

    /**
     * 项目行 → 包内记录。
     *
     * `workspaceSubdir` 必须写：它是物理目录名，恢复时要按它把文件树放回
     * 去。虽然当前实现里它就等于 id，但 ProjectEntity 的注释明确说 v2 会
     * 允许指向外部目录 —— 那时按 id 推导就会把文件写到错的目录。
     */
    fun projectRecord(p: ProjectRow): JsonElement = buildJsonObject {
        put("id", JsonPrimitive(p.id))
        put("name", JsonPrimitive(p.name))
        put("description", p.description?.let(::JsonPrimitive) ?: JsonNull)
        put("workspaceSubdir", JsonPrimitive(p.workspaceSubdir))
        put("defaultModelBinding", p.defaultModelBinding?.let(::JsonPrimitive) ?: JsonNull)
        put("defaultThinkingLevel", p.defaultThinkingLevel?.let(::JsonPrimitive) ?: JsonNull)
        put("memoryEnabled", JsonPrimitive(p.memoryEnabled))
        put("skillsAllowJson", p.skillsAllowJson?.let(::JsonPrimitive) ?: JsonNull)
        put("createdAt", JsonPrimitive(iso8601(p.createdAt)))
        put("updatedAt", JsonPrimitive(iso8601(p.updatedAt)))
        put("archivedAt", p.archivedAt?.let { JsonPrimitive(iso8601(it)) } ?: JsonNull)
    }

    /**
     * 包内记录 → 项目行，并套用合并规则。
     *
     * `workspaceSubdir` 缺失时按 id 推导：老包（或不认识这个字段的导出方）
     * 不该让项目恢复成一个没有目录名的行。
     */
    fun projectFromRecord(d: JsonObject, existing: ProjectRow?): Merge<ProjectRow> {
        val id = d.str("id")?.takeIf { it.isNotBlank() } ?: return Merge.Unreadable
        val incomingUpdated = d.millis("updatedAt") ?: 0L
        if (!incomingWins(existing?.updatedAt, incomingUpdated)) return Merge.Stale(id)
        val subdir = d.str("workspaceSubdir")?.takeIf { it.isNotBlank() } ?: id
        return Merge.Apply(
            id,
            ProjectRow(
                id = id,
                name = d.str("name") ?: "",
                description = d.str("description"),
                workspaceSubdir = subdir,
                defaultModelBinding = d.str("defaultModelBinding"),
                // 缺字段时默认"记忆开"，与会话级默认一致。
                memoryEnabled = d.bool("memoryEnabled") ?: true,
                skillsAllowJson = d.str("skillsAllowJson"),
                createdAt = d.millis("createdAt") ?: incomingUpdated,
                updatedAt = incomingUpdated,
                archivedAt = d.millis("archivedAt"),
                // [P-project-defaults] 老包没有这个字段 → null（不指定）。
                defaultThinkingLevel = d.str("defaultThinkingLevel"),
            ),
            isNew = existing == null,
        )
    }

    // -- Workflows -----------------------------------------------------------

    data class WorkflowTemplateRow(
        val id: String,
        val name: String,
        val description: String?,
        val currentVersion: Int,
        val createdAt: Long,
        val updatedAt: Long,
    )

    data class WorkflowVersionRow(
        val id: String,
        val templateId: String,
        val version: Int,
        val definitionJson: String,
        val contentSha256: String,
        val createdAt: Long,
        val createdBy: String?,
        val permissionFingerprint: String?,
    )

    /**
     * 模板行。**只导模板与版本，不导 run**。
     *
     * 理由：run 引用 owner_session_id 与 project_id，跨设备恢复时那两个 id
     * 可能不存在（会话被选择性排除、项目被删），搬过去就是一批永远查不到
     * 归属的运行记录；而用户真正想带走的是"我编的这套流程"。
     */
    fun workflowTemplateRecord(t: WorkflowTemplateRow): JsonElement = buildJsonObject {
        put("id", JsonPrimitive(t.id))
        put("name", JsonPrimitive(t.name))
        put("description", t.description?.let(::JsonPrimitive) ?: JsonNull)
        put("currentVersion", JsonPrimitive(t.currentVersion))
        put("createdAt", JsonPrimitive(iso8601(t.createdAt)))
        put("updatedAt", JsonPrimitive(iso8601(t.updatedAt)))
    }

    fun workflowVersionRecord(v: WorkflowVersionRow): JsonElement = buildJsonObject {
        put("id", JsonPrimitive(v.id))
        put("templateId", JsonPrimitive(v.templateId))
        put("version", JsonPrimitive(v.version))
        put("definitionJson", JsonPrimitive(v.definitionJson))
        put("contentSha256", JsonPrimitive(v.contentSha256))
        put("createdAt", JsonPrimitive(iso8601(v.createdAt)))
        put("createdBy", v.createdBy?.let(::JsonPrimitive) ?: JsonNull)
        put("permissionFingerprint", v.permissionFingerprint?.let(::JsonPrimitive) ?: JsonNull)
    }

    fun workflowTemplateFromRecord(d: JsonObject, existing: WorkflowTemplateRow?): Merge<WorkflowTemplateRow> {
        val id = d.str("id")?.takeIf { it.isNotBlank() } ?: return Merge.Unreadable
        val name = d.str("name")?.takeIf { it.isNotBlank() } ?: return Merge.Unreadable
        val incomingUpdated = d.millis("updatedAt") ?: 0L
        if (!incomingWins(existing?.updatedAt, incomingUpdated)) return Merge.Stale(id)
        return Merge.Apply(
            id,
            WorkflowTemplateRow(
                id = id,
                name = name,
                description = d.str("description"),
                // 版本号由调用方结合"包里真有几个版本"再校正，见 reconcileCurrentVersion。
                currentVersion = d.int("currentVersion") ?: existing?.currentVersion ?: 1,
                createdAt = d.millis("createdAt") ?: incomingUpdated,
                updatedAt = incomingUpdated,
            ),
            isNew = existing == null,
        )
    }

    fun workflowVersionFromRecord(d: JsonObject): WorkflowVersionRow? {
        val templateId = d.str("templateId")?.takeIf { it.isNotBlank() } ?: return null
        val version = d.int("version") ?: return null
        val definitionJson = d.str("definitionJson") ?: return null
        val sha = d.str("contentSha256") ?: return null
        return WorkflowVersionRow(
            id = d.str("id")?.takeIf { it.isNotBlank() } ?: "backup-$templateId-$version",
            templateId = templateId,
            version = version,
            definitionJson = definitionJson,
            contentSha256 = sha,
            createdAt = d.millis("createdAt") ?: 0L,
            createdBy = d.str("createdBy"),
            permissionFingerprint = d.str("permissionFingerprint"),
        )
    }

    /**
     * 校正模板的 currentVersion。
     *
     * 包里的数字可能指向一个没被导出的版本（版本行被上限截断、或写入方
     * 出错）。指向不存在的版本 = 用户点开模板就解码失败，所以宁可退到
     * "包里真实存在的最大版本"，再退到本机已有的值。
     */
    fun reconcileCurrentVersion(
        declared: Int,
        incomingVersions: List<Int>,
        existing: Int?,
    ): Int = when {
        incomingVersions.contains(declared) -> declared
        incomingVersions.isNotEmpty() -> incomingVersions.max()
        existing != null -> existing
        else -> 1
    }

    // -- Scheduled tasks -----------------------------------------------------

    /**
     * 定时任务 → 记录。
     *
     * **运行结果不导出**：lastRunAtMillis / lastStatus / lastSummary /
     * lastSessionId 描述的是源设备上那一次执行，搬到新设备只会让用户以为
     * "这个任务在新机器上跑过了"。恢复后一律清空。
     */
    fun scheduledTaskRecord(t: ScheduledTask): JsonElement = buildJsonObject {
        put("id", JsonPrimitive(t.id))
        put("label", JsonPrimitive(t.label))
        put("prompt", JsonPrimitive(t.prompt))
        put("sessionId", t.sessionId?.let(::JsonPrimitive) ?: JsonNull)
        put("triggerAtMillis", JsonPrimitive(t.triggerAtMillis))
        put("daily", JsonPrimitive(t.daily))
        put("mode", JsonPrimitive(t.mode))
        put("enabled", JsonPrimitive(t.enabled))
        put("maxMinutes", JsonPrimitive(t.maxMinutes))
        put("outputMode", JsonPrimitive(t.outputMode))
        put("outputSessionId", t.outputSessionId?.let(::JsonPrimitive) ?: JsonNull)
        put("agentRole", t.agentRole?.let(::JsonPrimitive) ?: JsonNull)
        put("silentWhenOk", JsonPrimitive(t.silentWhenOk))
    }

    /**
     * 恢复一条定时任务。
     *
     * @param now 恢复时刻。用来把已经过去的一次性任务判死 —— 见下。
     * @param nextDailyAt 由调用方注入（ScheduledTaskFormat），保持本文件无
     *   Android 依赖、可裸 JVM 测试。
     *
     * 两个必须做对的判断：
     *  1. **过期的一次性任务不恢复**。用户三个月前的"明早提醒我"被搬到今天，
     *     要么立刻补跑（错误的惊扰），要么永远不跑却占着列表。跳过并计入
     *     skipped 才是诚实的。
     *  2. **每日任务的过期时间要推进到未来**。否则恢复完 rescheduleAll 会
     *     把它当过期一次性任务删掉（见 ScheduledTaskScheduler.rescheduleAll），
     *     用户看到的是"备份了但任务没了"。
     */
    fun scheduledTaskFromRecord(
        d: JsonObject,
        now: Long,
        nextDailyAt: (hour: Int, minute: Int, now: Long) -> Long,
    ): ScheduledTask? {
        val id = d.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val prompt = d.str("prompt")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val daily = d.bool("daily") ?: false
        val rawAt = d.long("triggerAtMillis") ?: 0L
        val at = when {
            rawAt > now -> rawAt
            daily -> nextDailyAt(hourOf(rawAt), minuteOf(rawAt), now)
            else -> return null
        }
        return ScheduledTask(
            id = id,
            label = d.str("label")?.trim()?.takeIf { it.isNotEmpty() } ?: prompt.take(40),
            prompt = prompt.take(ScheduledTask.MAX_PROMPT_CHARS),
            sessionId = d.str("sessionId")?.takeIf { it.isNotBlank() },
            triggerAtMillis = at,
            daily = daily,
            mode = ScheduledTask.normalizeMode(d.str("mode")),
            enabled = d.bool("enabled") ?: true,
            // 运行结果一律清零：那是源设备的执行历史。
            lastRunAtMillis = 0L,
            lastStatus = "",
            lastSummary = "",
            maxMinutes = ScheduledTask.clampAgentMinutes(
                d.int("maxMinutes") ?: ScheduledTask.DEFAULT_AGENT_MINUTES,
            ),
            outputMode = ScheduledTask.normalizeOutputMode(d.str("outputMode")),
            outputSessionId = d.str("outputSessionId")?.takeIf { it.isNotBlank() },
            lastSessionId = null,
            agentRole = d.str("agentRole")?.takeIf { it.isNotBlank() },
            silentWhenOk = d.bool("silentWhenOk") ?: false,
        )
    }

    /**
     * 合并一条恢复的定时任务进本地列表。
     *
     * 规则：同 id 的本地任务**整体保留本地版本**。为什么不按"谁新"覆盖：
     * ScheduledTask 没有 updatedAt 字段，用 triggerAtMillis 当新旧会误判
     * —— 用户把每日任务从 9:00 改成 8:00，时间戳反而变小。宁可保留本地，
     * 也不猜。
     *
     * 返回 null 表示本地已有同 id，不采纳包内版本。
     */
    fun mergeScheduledTask(local: List<ScheduledTask>, incoming: ScheduledTask): List<ScheduledTask>? {
        if (local.any { it.id == incoming.id }) return null
        return local + incoming
    }

    // -- JSON helpers --------------------------------------------------------
    //
    // 本文件不 import BackupRecordMapper：那个 object 的返回类型是 Room 实体，
    // 引用它就把 Room 拖进纯逻辑测试。

    private fun JsonObject.str(key: String): String? =
        this[key]?.takeIf { it.toString() != "null" }?.runCatching { jsonPrimitive.content }?.getOrNull()

    private fun JsonObject.int(key: String): Int? =
        this[key]?.runCatching { jsonPrimitive.content.toInt() }?.getOrNull()

    private fun JsonObject.bool(key: String): Boolean? =
        this[key]?.runCatching { jsonPrimitive.content.toBooleanStrict() }?.getOrNull()

    private fun JsonObject.long(key: String): Long? =
        this[key]?.runCatching { jsonPrimitive.content.toLong() }?.getOrNull()

    /** 接受 ISO-8601 字符串，也接受老包的 epoch 毫秒数字。 */
    private fun JsonObject.millis(key: String): Long? {
        val raw = str(key) ?: return null
        raw.toLongOrNull()?.let { return it }
        for (pattern in ISO_PATTERNS) {
            runCatching {
                val f = SimpleDateFormat(pattern, Locale.US)
                    .apply { timeZone = TimeZone.getTimeZone("UTC") }
                return f.parse(raw)?.time
            }
        }
        return null
    }

    private val ISO_PATTERNS = listOf(
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
    )

    /** ISO-8601 UTC，与 Swift 的 `.iso8601` 一致。 */
    fun iso8601(millis: Long): String = SimpleDateFormat(
        "yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US,
    ).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(millis)

    private fun hourOf(millis: Long): Int =
        Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.HOUR_OF_DAY)

    private fun minuteOf(millis: Long): Int =
        Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.MINUTE)
}
