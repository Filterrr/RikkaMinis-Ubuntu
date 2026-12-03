package com.openminis.app.tools

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * [feat/subagent-write-isolation] An optional per-run COPY of the shared
 * workspace, for parallel sub-agents that WRITE.
 *
 * The conflict this closes: `spawn_agent × 3` with `run_until: detach` runs
 * three children in one PRoot rootfs. Their RELATIVE writes are already
 * isolated ([SubagentSkill.artifactsDirFor] gives each run its own directory),
 * but anything that touches an absolute path under `/var/minis/workspace`
 * — the thing a "fix the build" or "refactor this module" task does by
 * definition — races: two runs rewrite the same file and the last writer
 * wins, silently, and neither can be attributed.
 *
 * The rule this encodes: a writer gets its own copy; the parent decides what
 * to keep. It is NOT a merge engine — merging is a judgement call (which of
 * two edits is right?) and belongs to the parent model or the user, looking at
 * [diffSummary].
 *
 * Copies are REAL, not hardlinks: `cp -al` would leave both paths pointing at
 * one inode, so the child's `file_write` would rewrite the original — the
 * opposite of isolation. Budgets are hard and fail CLOSED to "not isolated"
 * (with a notice), because a half-copied workspace is worse than a shared one.
 */
object SubagentIsolation {

    /** No isolation (default): the run writes into the shared workspace. */
    const val MODE_NONE = "none"

    /** Full copy; the child is told to write only into the copy. */
    const val MODE_COPY = "copy"

    /** Skipped inside a copy: the isolation tree itself and prior run outputs. */
    private val SKIP_DIRS = setOf(".subagent-iso", "subagents", ".git")

    const val MAX_FILES = 2_000
    const val MAX_BYTES = 128L * 1024L * 1024L

    fun normalize(raw: String?): String = when (raw?.trim()?.lowercase()) {
        MODE_COPY, "copy-on-write", "copy_on_write", "isolated" -> MODE_COPY
        else -> MODE_NONE
    }

    /** Sandbox path of one run's copy. */
    fun dirFor(runId: String): String = "${SubagentSkill.ARTIFACTS_DIR}/iso/${runId.take(8)}-${runId.hashCode().toUInt().toString(16)}"

    data class Result(
        val active: Boolean,
        val sandboxRoot: String = "",
        /** Why a requested copy was not made (shown to the child + the user). */
        val failure: String = "",
        val files: Int = 0,
        val bytes: Long = 0L,
    )

    /**
     * Recursive copy with hard budgets. Returns false as soon as a budget is
     * exceeded — the caller then aborts the whole isolation attempt (leaving a
     * partial copy would be worse than none, and it is deleted by the caller).
     *
     * Symlinks are copied as symlinks (never followed) so a link farm or a
     * loop cannot explode the budget; sockets/device nodes are skipped.
     */
    fun copyTree(src: File, dst: File, maxFiles: Int = MAX_FILES, maxBytes: Long = MAX_BYTES): Result {
        if (!src.isDirectory) return Result(false, failure = "workspace root is not a directory")
        var files = 0
        var bytes = 0L
        var failed: String? = null

        fun walk(from: File, to: File, depth: Int) {
            if (failed != null || depth > 32) return
            val children = from.listFiles() ?: return
            for (child in children) {
                if (failed != null) return
                if (child.name in SKIP_DIRS) continue
                val target = File(to, child.name)
                when {
                    child.isDirectory -> {
                        if (!target.isDirectory && !target.mkdirs()) {
                            failed = "could not create ${target.name}"
                            return
                        }
                        walk(child, target, depth + 1)
                    }
                    Files.isSymbolicLink(child.toPath()) -> {
                        if (++files > maxFiles) {
                            failed = "more than $maxFiles files"
                            return
                        }
                        val linkTarget = runCatching { Files.readSymbolicLink(child.toPath()) }
                            .getOrElse { failed = "unreadable symlink ${child.name}"; return }
                        runCatching {
                            if (Files.exists(target.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                                Files.delete(target.toPath())
                            }
                            Files.createSymbolicLink(target.toPath(), linkTarget)
                        }.onFailure { failed = "symlink ${child.name}" }
                    }
                    child.isFile -> {
                        if (++files > maxFiles) {
                            failed = "more than $maxFiles files"
                            return
                        }
                        bytes += child.length()
                        if (bytes > maxBytes) {
                            failed = "more than ${maxBytes / (1024 * 1024)} MB"
                            return
                        }
                        runCatching {
                            Files.copy(
                                child.toPath(),
                                target.toPath(),
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.COPY_ATTRIBUTES,
                            )
                        }.onFailure {
                            failed = "copy of ${child.name}: ${(it as? IOException)?.message ?: it.message}"
                        }
                    }
                    // Sockets / fifos / device nodes: nothing to copy, and a
                    // child cannot meaningfully recreate them.
                    else -> Unit
                }
            }
        }

        return runCatching {
            dst.mkdirs()
            walk(src, dst, 0)
            val reason = failed
            if (reason == null) {
                Result(true, files = files, bytes = bytes)
            } else {
                runCatching { dst.deleteRecursively() }
                Result(false, failure = reason, files = files, bytes = bytes)
            }
        }.getOrElse {
            runCatching { dst.deleteRecursively() }
            Result(false, failure = it.message ?: "copy failed")
        }
    }

    /**
     * What the child is told about its copy. Two rules that matter:
     *  - writes go to the COPY only (a write back into the shared tree
     *    re-creates the very race this feature exists to prevent);
     *  - the run must END with a manifest of what it changed, because the
     *    parent cannot diff the tree itself without reading every file.
     */
    fun briefBlock(
        copyRoot: String,
        sharedRoot: String,
        header: String = "# Your isolated working copy",
    ): String {
        if (copyRoot.isBlank()) return ""
        return "$header\n\n" +
            "Everything under `$sharedRoot` was copied for THIS run only: `$copyRoot`.\n" +
            "Other sub-agents are writing to their own copies at the same time.\n\n" +
            "- Read either tree, but WRITE ONLY under `$copyRoot`.\n" +
            "- Do not `cd` into `$sharedRoot` and edit there — that bypasses the isolation.\n" +
            "- Finish your report with a `changed:` section listing every file you created " +
            "or modified, as copy-relative paths (`src/foo.kt`, not absolute). The parent " +
            "applies the ones it wants; unreported changes are lost work.\n" +
            "- `.git` is not copied: version-control operations are the parent's job."
    }

    /**
     * Bounded, deterministic diff used by the parent (and by the report) to
     * decide what to apply.
     *
     * Reports: new files (not present in the original) and modified files
     * (different length, or different last-modified second — mtime granularity
     * on Android is 1 s, so a same-second same-length edit can be missed; the
     * child's own `changed:` list is the authoritative source, this is the
     * safety net). Deletions are NOT reported: a copy cannot tell "the child
     * deleted it" from "it was never copied" without a full manifest.
     */
    fun diffSummary(original: File, copy: File, maxEntries: Int = 40): String {
        if (!copy.isDirectory) return ""
        val changed = mutableListOf<String>()
        fun walk(base: File, rel: String, depth: Int) {
            if (depth > 32) return
            val children = base.listFiles() ?: return
            for (child in children) {
                if (child.name in SKIP_DIRS) continue
                val relPath = if (rel.isEmpty()) child.name else "$rel/${child.name}"
                when {
                    child.isDirectory -> walk(child, relPath, depth + 1)
                    child.isFile -> {
                        val srcFile = File(original, relPath)
                        val isNew = !srcFile.exists()
                        val modified = !isNew && (
                            srcFile.length() != child.length() ||
                                (srcFile.lastModified() / 1000) != (child.lastModified() / 1000)
                            )
                        if (isNew || modified) changed += (if (isNew) "+ " else "~ ") + relPath
                    }
                    else -> Unit
                }
                if (changed.size >= maxEntries) return
            }
        }
        walk(copy, "", 0)
        if (changed.isEmpty()) return ""
        val sb = StringBuilder("diff: ${changed.size} change(s) in this run's isolated copy\n")
        changed.forEach { sb.append(it).append('\n') }
        sb.append("Apply with: cp -a <isoRoot>/<path> <workspace>/<path>")
        return sb.toString()
    }
}