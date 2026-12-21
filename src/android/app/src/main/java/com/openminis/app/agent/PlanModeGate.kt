package com.openminis.app.agent

import org.json.JSONObject

/**
 * [feat/main-agent-plan-mode] Plan-before-execute gate for the MAIN agent.
 *
 * The sub-agent runtime already had a plan-first flow
 * ([com.openminis.app.tools.SubagentPlanContract] + `SubagentPlanGate`), but
 * the main agent had none: it went straight from the user message to
 * `file_write` / `file_edit` / `shell_execute` on the very first turn. This
 * is the "一上来乱改文件" failure mode — the model guesses at a fix before it
 * has read the code, and the user has no cheap way to stop it except the Stop
 * button.
 *
 * Plan mode is deliberately two-sided, the same way the sub-agent allowlist
 * bug was fixed:
 *
 *  1. SCHEMA side — [SCHEMA_TOOLS] is what the model is SHOWN while plan
 *     mode is ON ([com.openminis.app.tools.AgentTools.makeAgentTools] filters
 *     through [schemaVisible]). Hiding the write tools saves tokens and stops
 *     most attempts before they are emitted.
 *  2. RUNTIME side — [check] is consulted by `ChatViewModel.executeTool`
 *     before anything runs. A stale tool list, a provider quirk, or a model
 *     calling a name from its prior context cannot write. The schema filter is
 *     request-side; the runtime gate is what actually happens. (See
 *     `SubagentAllowedTools`'s header for the measured production incident
 *     that made this two-gate pattern mandatory in this repo.)
 *
 * Shell is the one tool that stays in the schema (read-only exploration —
 * ls/grep/git log — is the whole point of planning) but is validated
 * COMMAND-BY-COMMAND: only a read-only command chain passes, and everything
 * unknown fails closed. The allowlist is intentionally small; when a user
 * hits a false negative they can approve the plan and the same command runs
 * unlocked.
 *
 * Pure + JVM-testable: no Android, no ViewModel, no coroutines. `org.json`
 * is the only dependency (already on the JVM test classpath).
 */
object PlanModeGate {

    /** Marker the model wraps its task list in; mirrors the sub-agent tag. */
    const val PLAN_TAG = "task-plan"

    /**
     * Appended to the main agent's system prompt while plan mode is ON.
     * `val` (not `const val`) because trimMargin() is a runtime call.
     *
     * Phrasing note: the gate, the schema and this directive must state the
     * SAME stop condition. The sub-agent contract shipped once with a
     * directive saying "make no tool calls" and a nudge saying "a turn with
     * no tool call terminates the run" — two opposite rules for the same
     * turn. Here the directive says: research with read-only tools, then
     * STOP with a plan. The runtime does not nudge a plan-mode run into
     * executing, and the write tools are actually unavailable, so the
     * directive is true rather than aspirational.
     */
    val DIRECTIVE: String = """
        |# Plan mode (currently ENABLED)
        |
        |The user asked you to plan before touching anything. This turn is READ-ONLY
        |research, not execution.
        |
        |Available now: file_read, read_image, browser_use (read actions), web_search,
        |todo_write, agent_status, ask_user, list_agents, memory_get, and read-only
        |shell_execute commands (ls, cat, head/tail, grep/rg, find, wc, git status/log/
        |diff/show, sed without -i ...).
        |
        |Unavailable now (the runtime refuses them): file_write, file_edit,
        |apply_patch, memory_write, memory_rollup, schedule_task, spawn_agent,
        |shell_job, and any mutating shell command (output redirects, rm/mv/cp,
        |package installs, git commit/push/checkout ...).
        |
        |How to finish:
        |- Record your plan with todo_write (the user sees it as the task checklist).
        |- End your message with one final <task-plan> block listing the same steps.
        |- State explicitly that NOTHING has been executed yet and that the user
        |  must approve (send /plan go) before you start.
        |
        |Do NOT claim the task is done. Do NOT attempt a write and then explain it
        |away — the gate will refuse it and the refusal is visible to the user.
    """.trimMargin()

    /**
     * Tool names the schema keeps while plan mode is ON. Everything else in
     * [com.openminis.app.tools.AgentTools] is filtered out of the request,
     * and [check] refuses it at runtime even if it leaks back in.
     */
    val SCHEMA_TOOLS: Set<String> = setOf(
        "shell_execute",
        "file_read",
        "read_image",
        "browser_use",
        "web_search",
        "todo_write",
        "agent_status",
        "ask_user",
        "list_agents",
        "memory_get",
        // [T-agent-file-tools] read-only file discovery / extraction
        "file_glob",
        "grep_search",
        "pdf_extract",
        "ocr",
        // [T-agent-http-tools] web_fetch is a GET; http_request can mutate
        // (POST/PUT/DELETE) so it stays out of plan mode (plannedOut).
        "web_fetch",
        // [T-agent-data-tools] read-only views over the user's own data
        "session_search",
        "artifact_list",
        "skill_list",
        "skill_read",
        "project_list",
        "model_list",
        "usage_summary",
        "workflow_list",
    )

    /** True when [toolName] may appear in the plan-mode schema. */
    fun schemaVisible(toolName: String): Boolean = toolName in SCHEMA_TOOLS

    /**
     * Runtime gate. Returns null when the call may proceed, or a
     * model-facing denial message when plan mode forbids it.
     *
     * @param planMode the live flag. When OFF this is a no-op — plan mode
     *   must never change the behaviour of a normal session.
     * @param toolName the call being dispatched.
     * @param argsJson the raw arguments; only `shell_execute.command` is read.
     */
    fun check(planMode: Boolean, toolName: String, argsJson: String): String? {
        if (!planMode) return null
        if (toolName !in SCHEMA_TOOLS) {
            return denial(toolName, "this tool is not available in plan mode")
        }
        if (toolName == "shell_execute") {
            val command = runCatching {
                JSONObject(argsJson).optString("command", "")
            }.getOrDefault("")
            if (command.isBlank()) {
                return denial(toolName, "no command was provided")
            }
            if (!shellIsReadOnly(command)) {
                return denial(toolName, "the command would mutate files or state")
            }
        }
        return null
    }

    private fun denial(toolName: String, detail: String): String =
        "DENIED by plan mode: $toolName is unavailable ($detail). " +
            "Plan mode is read-only research: use file_read, grep, git log, browser_use … " +
            "then finish with a <task-plan> block and ask the user to approve (/plan go). " +
            "Do not try to work around this with a different spelling or another tool."

    // ─── Shell validation ────────────────────────────────────────────────
    //
    // Fail-closed by construction: a segment whose command head is not in
    // [READ_ONLY_HEADS] is denied, so a new tool or an exotic one-liner does
    // not silently become a write path. The list is deliberately narrow —
    // the user can approve the plan when they actually want execution.

    private val READ_ONLY_HEADS: Set<String> = setOf(
        "ls", "cat", "head", "tail", "wc", "grep", "egrep", "fgrep", "rg", "ag",
        "find", "fd", "file", "stat", "du", "df", "tree", "pwd", "echo", "printf",
        "date", "uname", "id", "whoami", "sort", "uniq", "cut", "tr", "diff", "cmp",
        "md5sum", "sha1sum", "sha256sum", "sha512sum", "base64", "jq", "yq",
        "which", "whereis", "type", "printenv", "test", "true",
        "false", "git", "sed", "nl", "column", "realpath", "readlink", "dirname",
        "basename", "cd", "ps", "free", "uptime", "hostname", "nproc", "getconf",
        "strings", "od", "lsblk", "lscpu", "mountpoint",
    )

    /** Commands that run another command; refused even as a pipeline head. */
    private val COMMAND_LAUNCHERS: Set<String> = setOf(
        "xargs", "eval", "exec", "source", ".", "bash", "sh", "zsh", "fish",
        "python", "python3", "node", "deno", "ruby", "perl", "php", "lua",
        "awk", "gawk", "mawk", "sudo", "su", "doas", "nohup", "timeout", "watch",
        "env", "nice", "ionice", "strace", "ltrace", "gdb",
    )

    /** `git` subcommands that only read. Anything else (push/commit/…) fails. */
    private val GIT_READ_SUBCOMMANDS: Set<String> = setOf(
        "status", "log", "diff", "show", "rev-parse", "ls-files", "grep", "blame",
        "describe", "remote", "branch", "tag", "stash", "cat-file", "reflog",
        "shortlog", "whatchanged", "config", "ls-tree", "name-rev", "merge-base",
        "show-ref", "for-each-ref", "rev-list", "count-objects", "version",
    )

    /**
     * Flags that write regardless of the subcommand. Deliberately SHORT:
     * a global list is how `git branch -a` got refused on the first pass —
     * `-a` is a *listing* flag for branch and a *commit-everything* flag for
     * commit. Per-subcommand arity checks below own everything else.
     */
    private val GIT_WRITING_FLAGS: Set<String> = setOf(
        "--output", "--output=", "-o", "--force", "-f", "--amend",
        "--set-upstream-to", "--unset-upstream",
    )

    private fun shellIsReadOnly(command: String): Boolean {
        // Command substitution could smuggle an arbitrary program past the
        // segment scan (`echo $(rm -rf x)`), so it fails closed outright.
        if (command.contains("$(") || command.contains('`')) return false
        // Output redirections write files. `2>/dev/null` and `2>&1` are
        // stripped first because they are ubiquitous on read commands.
        val withoutNull = command
            .replace(Regex("[12]?>&?\\s*/dev/null"), " ")
            .replace(Regex("[12]?>&\\s*[12]"), " ")
        if (withoutNull.contains('>')) return false
        val segments = command
            .replace("\r", "")
            .split(Regex("\\|\\||&&|[;|\\n]"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (segments.isEmpty()) return false
        return segments.all { segmentIsReadOnly(it) }
    }

    private fun segmentIsReadOnly(segment: String): Boolean {
        // Strip leading env assignments (`LANG=C grep …`) — they do not
        // change which program runs.
        val rest = segment.replace(Regex("^[A-Za-z_][A-Za-z0-9_]*=[^\\s]*\\s+"), "").trim()
        if (rest.isEmpty()) return false
        val head = rest.substringBefore(' ').removePrefix("\\")
        if (head in COMMAND_LAUNCHERS) return false
        if (head !in READ_ONLY_HEADS) return false
        return when (head) {
            "cd" -> true
            "sed" -> !rest.contains("-i") && !rest.contains("--in-place")
            "find", "fd" -> !rest.contains("-exec") && !rest.contains("-execdir") &&
                !rest.contains("-delete") && !rest.contains("-ok") &&
                !rest.contains("-fprint")
            // sort's -o/--output writes the result to a file.
            "sort" -> !rest.contains(" -o") && !rest.contains("--output")
            // `date -s` / `--set` sets the clock.
            "date" -> !rest.contains(" -s") && !rest.contains("--set")
            // `hostname NAME` / `hostname -F file` rename the machine.
            "hostname" -> rest.substringAfter(' ', "").isBlank() ||
                rest.substringAfter(' ', "").trimStart().startsWith("-") &&
                !rest.contains(" -F") && !rest.contains("--file")
            "git" -> gitIsReadOnly(rest)
            // Echo/printf are safe ONLY because output redirection was
            // already rejected above; no other shell metacharacters survive
            // the segment split except `\$(…)`, which is also rejected.
            else -> true
        }
    }

    private fun gitIsReadOnly(rest: String): Boolean {
        val tokens = rest.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val sub = tokens.getOrNull(1) ?: return true // bare `git` prints help
        if (sub !in GIT_READ_SUBCOMMANDS) return false
        // Reject flags that write under ANY subcommand (diff --output=…).
        if (tokens.any { tok -> tok in GIT_WRITING_FLAGS || tok.startsWith("--output=") }) {
            return false
        }
        // Subcommands whose DEFAULT is a mutation when given arguments:
        when (sub) {
            "branch" -> return tokens.size == 2 ||
                tokens.drop(2).all { it.startsWith("-") } &&
                tokens.drop(2).all {
                    it in setOf("-a", "--all", "-r", "--remotes", "-v", "--verbose",
                        "--show-current", "-l", "--list", "--no-color", "--color")
                }
            "tag" -> return tokens.size == 2 ||
                tokens.getOrNull(2) in setOf("-l", "--list", "--contains", "--no-contains", "--sort")
            "stash" -> return tokens.size >= 3 && tokens[2] in setOf("list", "show")
            // `reflog expire/delete` rewrites history metadata.
            "reflog" -> return tokens.size == 2 || tokens.getOrNull(2) == "show"
            "config" -> return tokens.drop(2).any {
                it == "--get" || it == "--get-all" || it == "--get-regexp" ||
                    it == "--list" || it == "-l" || it.startsWith("--get=")
            }
            "remote" -> return tokens.size == 2 ||
                tokens.getOrNull(2) in setOf("-v", "--verbose", "show", "get-url")
            else -> return true
        }
    }
}
