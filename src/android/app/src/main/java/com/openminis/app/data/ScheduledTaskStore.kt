package com.openminis.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * [T-scheduled-tasks] 定时任务的数据层。
 *
 * 存在应用私有的 `filesDir/schedules.json`，不放沙箱：这些是**设备级**的
 * 触发规则（闹钟、通知），不是某个会话的工作区内容。放沙箱里会让"哪个会话
 * 挂载了哪个目录"变成依赖。
 *
 * 第一版只做 `mode = "notify"`：到点发一条带 prompt 的通知，点一下进会话并
 * 预填。**没有** headless 自动执行——那需要一个不依赖 ChatViewModel 的 turn
 * 运行器，是独立的一整块；字段先留着，免得以后改数据模型。
 *
 * [feat/scheduled-agent] `mode = "agent"` 现在落地了：到点由
 * [com.openminis.app.scheduled.ScheduledAgentService] 在后台跑一轮真正的
 * agent（复用 SubagentRunner 的循环与工具），结果写进专用的"定时任务"会话并
 * 发一条通知。见 [MODE_AGENT]。
 */
data class ScheduledTask(
    val id: String,
    val label: String,
    /** 到点时要送进会话的提示词。 */
    val prompt: String,
    /** 目标会话；null = 新建草稿（MODE_NOTIFY 时）/ 定时任务专用会话（MODE_AGENT）。 */
    val sessionId: String? = null,
    /** 下一次触发（epoch ms）。 */
    val triggerAtMillis: Long,
    /** true = 每天同一时刻重复；false = 一次性。 */
    val daily: Boolean = false,
    /** 执行方式：MODE_NOTIFY 只提醒；MODE_AGENT 到点自动跑 agent。 */
    val mode: String = MODE_NOTIFY,
    val enabled: Boolean = true,
    /** [feat/scheduled-agent] 上次自动执行的时间（0 = 从未执行）。 */
    val lastRunAtMillis: Long = 0L,
    /** [feat/scheduled-agent] 上次执行结果：STATUS_OK / STATUS_FAILED。 */
    val lastStatus: String = "",
    /** [feat/scheduled-agent] 上次结果的一句话摘要（有界）。 */
    val lastSummary: String = "",
    /** [feat/scheduled-agent] MODE_AGENT 的单次墙钟预算（分钟，1..30）。 */
    val maxMinutes: Int = 10,
    /**
     * [feat/scheduled-agent-ux] Where an agent run writes its transcript.
     * DEDICATED = the shared "⏰ Scheduled tasks" chat; SESSION = an existing
     * chat chosen by the user; NEW = a fresh chat per run (title = label).
     */
    val outputMode: String = OUTPUT_DEDICATED,
    /** [feat/scheduled-agent-ux] OUTPUT_SESSION target; ignored otherwise. */
    val outputSessionId: String? = null,
    /** [feat/scheduled-agent-ux] Chat the last run actually wrote into. */
    val lastSessionId: String? = null,
    /**
     * [feat/scheduled-role-binding] The configured sub-agent ROSTER name this
     * task runs as.
     *
     * A nightly job used to run as anonymous "general": no persona, no tool
     * scope, no standing budget — even when the user had already configured an
     * agent for exactly this recurring work. Naming the role makes the task
     * inherit the roster entry's instructions, model group, tool denials and
     * role budget, so "the security auditor runs every night" is one
     * configuration, not two that drift.
     *
     * Stored by NAME (the wire identifier), not id: a backup/restore to another
     * device brings the roster with the same names, and an id would dangle.
     * An unknown name at fire time falls back to the general runtime rather
     * than failing the run.
     */
    val agentRole: String? = null,
    /**
     * [feat/scheduled-silent-patrol] Stay quiet when nothing is wrong.
     *
     * The opposite default is noisy by design: a patrol that reports "all
     * clear" every morning trains the user to swipe it away, and then the one
     * morning it says something real gets swiped with it. With this on, the
     * task's prompt is given an output contract (`OK:` / `ALERT:`), the run is
     * ALWAYS written to the chat, and a notification is posted only when the
     * verdict is ALERT or the run failed.
     */
    val silentWhenOk: Boolean = false,
) {
    companion object {
        const val MODE_NOTIFY = "notify"

        /**
         * [feat/scheduled-agent] 到点自动执行：后台跑一轮 agent，结果写进
         * 定时任务会话 + 通知。用户预授权 = 建任务这个动作本身。
         */
        const val MODE_AGENT = "agent"

        const val STATUS_OK = "ok"
        const val STATUS_FAILED = "failed"
        /** [feat/scheduled-agent-ux] A run is in flight (or the process died mid-run). */
        const val STATUS_RUNNING = "running"

        /** [feat/scheduled-agent-ux] Output routing for MODE_AGENT runs. */
        const val OUTPUT_DEDICATED = "dedicated"
        const val OUTPUT_SESSION = "session"
        const val OUTPUT_NEW = "new"
        const val MAX_PROMPT_CHARS = 2000
        const val MAX_SUMMARY_CHARS = 240
        const val MAX_TASKS = 50

        /** [feat/scheduled-agent] Budget bounds for one automatic run. */
        const val MIN_AGENT_MINUTES = com.openminis.core.AutomationPolicy.MIN_MINUTES
        const val MAX_AGENT_MINUTES = com.openminis.core.AutomationPolicy.MAX_MINUTES
        const val DEFAULT_AGENT_MINUTES = com.openminis.core.AutomationPolicy.DEFAULT_MINUTES

        fun clampAgentMinutes(raw: Int): Int =
            com.openminis.core.AutomationPolicy.clampMinutes(raw)

        /** 未知/损坏的 mode 一律回落到 notify：宁可只提醒，也不擅自跑 agent。 */
        fun normalizeMode(raw: String?): String =
            if (raw?.trim()?.equals(MODE_AGENT, ignoreCase = true) == true) MODE_AGENT else MODE_NOTIFY

        /** [feat/scheduled-agent-ux] Unknown output routing falls back to the shared chat. */
        fun normalizeOutputMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
            OUTPUT_SESSION -> OUTPUT_SESSION
            OUTPUT_NEW -> OUTPUT_NEW
            else -> OUTPUT_DEDICATED
        }
    }
}

/**
 * 读写 `schedules.json`。纯逻辑 + 文件 IO，没有 Android API 之外的依赖，
 * 便于单测（[parse]/[toJsonArray] 是纯函数）。
 */
internal object ScheduledTaskStore {

    private const val FILE_NAME = "schedules.json"

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun load(context: Context): List<ScheduledTask> = runCatching {
        val f = file(context)
        if (!f.isFile) return@runCatching emptyList()
        parse(f.readText(Charsets.UTF_8))
    }.getOrDefault(emptyList())

    fun save(context: Context, tasks: List<ScheduledTask>): Boolean = runCatching {
        val f = file(context)
        f.parentFile?.mkdirs()
        f.writeText(toJsonArray(tasks.take(ScheduledTask.MAX_TASKS)).toString(), Charsets.UTF_8)
        true
    }.getOrDefault(false)

    fun upsert(context: Context, task: ScheduledTask): List<ScheduledTask> {
        val current = load(context).filterNot { it.id == task.id }
        val next = (current + task).sortedBy { it.triggerAtMillis }
        save(context, next)
        return next
    }

    fun remove(context: Context, id: String): List<ScheduledTask> {
        val next = load(context).filterNot { it.id == id }
        save(context, next)
        return next
    }

    /** 生成新 id（时间 + 随机后缀，便于人眼排序和排查）。 */
    fun newId(): String =
        "task-" + System.currentTimeMillis().toString(36) + "-" +
            // 8 hex chars, not 4: with a 50-task cap, 16^4 gives a ~2% chance
            // of a collision over the set — and a collision means one scheduled
            // task silently overwrites another. 16^8 makes it negligible.
            UUID.randomUUID().toString().take(8)

    // ── 纯序列化（可单测） ────────────────────────────────────────────────

    fun parse(text: String): List<ScheduledTask> = runCatching {
        val arr = JSONArray(text)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id", "").trim()
            val prompt = o.optString("prompt", "").trim()
            if (id.isEmpty() || prompt.isEmpty()) return@mapNotNull null
            ScheduledTask(
                id = id,
                label = o.optString("label", "").trim().ifBlank { prompt.take(40) },
                prompt = prompt.take(ScheduledTask.MAX_PROMPT_CHARS),
                sessionId = o.optString("sessionId", "").trim().takeIf { it.isNotEmpty() },
                triggerAtMillis = o.optLong("triggerAtMillis", 0L),
                daily = o.optBoolean("daily", false),
                mode = ScheduledTask.normalizeMode(o.optString("mode", ScheduledTask.MODE_NOTIFY)),
                enabled = o.optBoolean("enabled", true),
                lastRunAtMillis = o.optLong("lastRunAtMillis", 0L),
                lastStatus = o.optString("lastStatus", "").trim(),
                lastSummary = o.optString("lastSummary", "")
                    .trim()
                    .take(ScheduledTask.MAX_SUMMARY_CHARS),
                maxMinutes = ScheduledTask.clampAgentMinutes(
                    o.optInt("maxMinutes", ScheduledTask.DEFAULT_AGENT_MINUTES),
                ),
                outputMode = ScheduledTask.normalizeOutputMode(o.optString("outputMode", "")),
                outputSessionId = o.optString("outputSessionId", "").trim().takeIf { it.isNotEmpty() },
                lastSessionId = o.optString("lastSessionId", "").trim().takeIf { it.isNotEmpty() },
                agentRole = o.optString("agentRole", "").trim().takeIf { it.isNotEmpty() },
                silentWhenOk = o.optBoolean("silentWhenOk", false),
            )
        }
    }.getOrDefault(emptyList())

    fun toJsonArray(tasks: List<ScheduledTask>): JSONArray {
        val arr = JSONArray()
        for (t in tasks) {
            arr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("label", t.label)
                    .put("prompt", t.prompt)
                    .put("sessionId", t.sessionId ?: JSONObject.NULL)
                    .put("triggerAtMillis", t.triggerAtMillis)
                    .put("daily", t.daily)
                    .put("mode", t.mode)
                    .put("enabled", t.enabled)
                    .put("lastRunAtMillis", t.lastRunAtMillis)
                    .put("lastStatus", t.lastStatus)
                    .put("lastSummary", t.lastSummary)
                    .put("maxMinutes", t.maxMinutes)
                    .put("outputMode", t.outputMode)
                    .put("outputSessionId", t.outputSessionId ?: JSONObject.NULL)
                    .put("lastSessionId", t.lastSessionId ?: JSONObject.NULL)
                    .put("agentRole", t.agentRole ?: JSONObject.NULL)
                    // [feat/scheduled-silent-patrol] false for every task
                    // written before this field existed — the noisy default
                    // is preserved, so an upgrade does not silently start
                    // suppressing notifications the user relied on.
                    .put("silentWhenOk", t.silentWhenOk),
            )
        }
        return arr
    }
}