package com.openminis.app.sandbox

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * A long-running PRoot shell process that persists across commands.
 * Agent commands are sent via stdin and output is captured using unique
 * end-of-command markers, similar to iOS ISHKernel.executeCommandAndWait.
 *
 * This ensures that environment variables, working directory, installed
 * packages, and running services all persist between commands within the
 * same session.
 */
/** Result of a single command executed in the persistent shell. */
data class CommandResult(
    val output: String,
    val exitCode: Int,
    val truncated: Boolean = false,
)

class PersistentShell(
    private val context: Context,
    private val sessionId: String,
    private val sessionBindMounts: Map<String, String>,  // linuxPath -> hostPath
) {

    companion object {
        private const val TAG = "PersistentShell"

        /**
         * [hud-truthful-sampler] Resolve the OS pid of a [ProcessBuilder]-spawned
         * child on Android. `java.lang.Process.pid()` (Java 9+) is NOT on the
         * Android compile classpath, so read the private `pid` field every
         * concrete Process impl keeps. Returns 0 when it can't be resolved.
         * Shared with [TerminalSession]/[ShellExecutor] registration paths.
         */
        fun resolvePid(proc: Process): Int {
            return try {
                val f = proc.javaClass.declaredFields.firstOrNull { it.name == "pid" }
                    ?: proc.javaClass.superclass?.declaredFields?.firstOrNull { it.name == "pid" }
                if (f == null) return 0
                f.isAccessible = true
                (f.get(proc) as? Number)?.toInt() ?: return 0
            } catch (_: Throwable) {
                0
            }
        }

        // [P2-proot-native-leak] Poll cadence for the in-command PRoot child
        // RSS monitor. Cheap /proc read; every poll catches a mid-run OOM at
        // this granularity and lets ExecutionCoordinator recycle pre-crash.
        private const val PROOT_MEM_POLL_MS = 1_000L

        // Hard cap on command output before truncation to guard against
        // runaway commands flooding the agent context window and app memory.
        // Mirrors RikkaHub's WorkspaceShellRunner.MAX_OUTPUT_CHARS.
        private const val MAX_OUTPUT_CHARS = 128 * 1024
    }

    @Volatile
    private var process: Process? = null

    /** [hud-truthful-sampler] PRoot tracer PID of the live shell (0 = unknown). */
    private var prootPid: Int = 0

    @Volatile
    private var stdinWriter: BufferedWriter? = null

    private val isStarting = AtomicBoolean(false)

    /** Pending command callback — only one command at a time. */
    @Volatile
    private var pendingCallback: CommandCallback? = null

    /**
     * [T-android-shell-marker-chunk-split] Tail of the previous read held back
     * so a marker split across two `read()` calls is still found. Only ever
     * touched by the single reader thread.
     */
    private var carryOver: String = ""

    /**
     * [T-android-shell-timeout-pgid] Whether the guest has `setsid`. Resolved
     * once per shell; when absent the wrapper is skipped and a timeout falls
     * back to recycling the shell without a targeted kill.
     */
    @Volatile
    private var setsidAvailable: Boolean = true

    /**
     * Drop our own control markers from text handed to the caller, so the
     * `__MINIS_PGID_…__` line the wrapper prints never reaches the agent or
     * the user as command output.
     */
    private fun stripControlMarkers(text: String, marker: String): String {
        val prefix = ForegroundCommandGroup.pgidMarkerPrefix(marker)
        if (!text.contains(prefix)) return text
        return text.lineSequence()
            .filterNot { it.contains(prefix) }
            .joinToString("\n")
    }

    val isAlive: Boolean
        get() = process?.isAlive == true

    /**
     * [P2-app-native-oom] Number of commands executed on this shell instance.
     * Reset to 0 by [stop]. ExecutionCoordinator uses this to recycle the
     * shell after a dense tool-call sequence (e.g. 20+ git/shell commands
     * in 2.5 minutes) to prevent app-process native heap pressure from
     * accumulating past Scudo's limit.
     */
    @Volatile
    var commandCount: Int = 0
        private set

    /**
     * [shell-generation-scheduler] Monotonic shell generation. Incremented
     * by [stop] every time the process is torn down (recycle, idle sweep,
     * user cancel). An in-flight command snapshots the generation before it
     * starts and compares after it completes — if the shell was recycled
     * mid-command, the continuation's result came from a dead/restarted
     * tracer and is discarded (reported as -1 so the coordinator retries on
     * the fresh shell).
     */
    @Volatile
    var generation: Int = 0
        private set

    /**
     * [P2-proot-native-leak] Resident set size (MB) of the live PRoot child
     * process, read from /proc/<pid>/status VmRSS. This is the authoritative
     * signal for the PRoot tracer's native leak — NOT Debug.getNativeHeap-
     * AllocatedSize(), which reports the *app* process heap and never sees
     * the leaked memory held by the forked PRoot tracer (via the PTY master
     * fd). Returns 0 when no process is alive or the file is unreadable.
     */
    fun nativeRssMB(): Long {
        val proc = process ?: return 0L
        val pid = processPid(proc)
        if (pid <= 0) return 0L
        return try {
            val status = File("/proc/$pid/status").readText()
            val m = Regex("""VmRSS:\s+(\d+) kB""").find(status) ?: return 0L
            m.groupValues[1].toLongOrNull()?.let { it / 1024L } ?: 0L
        } catch (_: Throwable) {
            0L
        }
    }

    /**
     * [P2-proot-native-leak] Resolve the PID of a [ProcessBuilder]-spawned
     * child process on Android. `java.lang.Process.pid()` (Java 9+) is NOT
     * on the Android compile classpath, so we read the private `pid` field
     * that every concrete Process impl keeps. Returns 0 if it can't be
     * resolved (caller then treats the shell as "no process to monitor").
     */
    private fun processPid(proc: Process): Int = resolvePid(proc)

    private class CommandCallback(
        val marker: String,
        val output: StringBuilder = StringBuilder(),
        val lineCallback: ((String) -> Unit)?,
        var onComplete: ((String, Int, Boolean) -> Unit)? = null,
        var truncated: Boolean = false,
    ) {
        // [fix/crash-storm-double-resume] Completion can be signalled from
        // two threads racing each other: `stop()` (running on the memory-
        // monitor coroutine after it recycles the shell) and the reader
        // loop (PersistentShell-reader thread exiting after the process is
        // killed). Both used to call `onComplete` → `cont.resume` directly,
        // so when they raced the SAME continuation got resumed twice and the
        // process crashed with IllegalStateException: Already resumed.
        // `cont.isActive` is NOT a safe guard here — after one resume() it
        // turns false only after the suspension point is deregistered, which
        // happens asynchronously on the coroutine dispatcher, leaving a
        // window where a second resume still sees isActive==true. We use an
        // atomic compare-and-set so exactly one thread wins; the loser is a
        // benign no-op (the shell is gone, the command already reported).
        private val completeOnce = java.util.concurrent.atomic.AtomicBoolean(false)

        /** Signal completion, but only the first caller wins. */
        fun finishOnce(output: String, exitCode: Int, truncated: Boolean) {
            if (completeOnce.compareAndSet(false, true)) {
                onComplete?.invoke(output, exitCode, truncated)
            }
        }
    }

    /**
     * Ensure the persistent shell process is running.
     * Idempotent — returns immediately if already alive.
     */
    suspend fun ensureStarted() {
        if (isAlive) return
        if (!isStarting.compareAndSet(false, true)) {
            // Another coroutine is already starting — wait for it
            while (isStarting.get() && !isAlive) {
                kotlinx.coroutines.delay(50)
            }
            return
        }

        try {
            withContext(Dispatchers.IO) {
                // [T-android-seccomp-selfheal / GH#186] The guest /bin/sh is
                // itself a dynamically linked binary, so on an affected kernel
                // it can die during dynamic linking before it ever reads a
                // command — the shell simply never comes up, which surfaces to
                // the user as "[Shell not running] (exit code: -1)". Give it
                // one retry with PROOT_NO_SECCOMP=1 under the same narrow
                // conditions used for one-shot commands.
                //
                // Timed around startProcess() (which sleeps 200ms before
                // returning): if the shell is already dead when it returns, it
                // died during that window, i.e. essentially instantly.
                val spawnedAt = System.currentTimeMillis()
                startProcess()
                val aliveMs = System.currentTimeMillis() - spawnedAt

                if (!useNoSeccomp && !isAlive) {
                    val exit = runCatching { process?.exitValue() }.getOrNull() ?: lastExitCode
                    if (SeccompFallbackPolicy.shouldRetryWithoutSeccomp(
                            exitCode = exit,
                            durationMs = aliveMs,
                            producedOutput = false,
                            alreadyRetried = false,
                        )
                    ) {
                        com.openminis.app.logging.AppLogger.warning(
                            TAG,
                            SeccompFallbackPolicy.retryLogLine(exit, aliveMs, "persistent shell startup"),
                        )
                        // Sticky for this shell's lifetime: every later respawn
                        // keeps the workaround instead of rediscovering it.
                        useNoSeccomp = true
                        startProcess()
                        if (isAlive) {
                            com.openminis.app.logging.AppLogger.warning(
                                TAG,
                                "[proot-retry] persistent shell came up with " +
                                    "${SeccompFallbackPolicy.NO_SECCOMP_ENV}=1 — this device " +
                                    "needs the seccomp workaround (GH#186)",
                            )
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            // [T-android-shell-spawn-outcome] Previously swallowed: the only
            // handler here was `finally { isStarting.set(false) }`, so a throw
            // out of startProcess() (ProcessBuilder.start() IOException —
            // ENOENT on the proot binary, EACCES, EAGAIN under memory
            // pressure) unwound with NOTHING written anywhere. The caller then
            // saw isAlive == false and reported the generic "[Shell not
            // running]", which is exactly the dead end the field reports keep
            // hitting. Record it and rethrow — swallowing the cause is what
            // made this class of failure undiagnosable.
            com.openminis.app.logging.AppLogger.error(
                TAG,
                "spawn threw: ${t.javaClass.simpleName}: ${t.message}",
            )
            throw t
        } finally {
            isStarting.set(false)
        }
        // [T-android-env-first-turn] A shell that just came up has an empty
        // environment, whether this was the first spawn or a respawn after a
        // death. Replay whatever snapshot the coordinator last handed us, so
        // the env cannot be lost by a process swap the caller never sees.
        // Outside the finally: only worth doing when we actually started.
        replayEnvironmentIfAny()
    }

    /**
     * [T-android-seccomp-selfheal / GH#186] Once the seccomp workaround proves
     * necessary on this device, keep it for every subsequent respawn of this
     * shell. Without stickiness the shell would crash-and-retry on every
     * restart, doubling startup latency for exactly the users already hitting
     * the bug.
     */
    @Volatile
    private var useNoSeccomp = false

    private fun startProcess() {
        Log.i(TAG, "Starting persistent shell process")

        val rootfsManager = RootfsManager.getInstance(context)

        // [T-android-shell-death-diagnosability] One-line spawn context in the
        // FILE log. Field reports of "[Shell not running] (exit code: -1)" have
        // had two distinct causes already (missing proot ELF loaders after
        // bc2566b2, and at least one custom-ROM death we couldn't classify),
        // and a user log that only says "process exited" cannot tell them
        // apart. Loader presence is the first thing to rule out: without
        // PROOT_LOADER, proot bare-execve's rootfs busybox and SELinux kills
        // it on Android 10+ (see a25d93f7).
        com.openminis.app.logging.AppLogger.info(
            TAG,
            "spawn ctx: proot=${rootfsManager.prootBinary.exists()} " +
                "rootfs=${File(rootfsManager.rootfsDir, "bin/busybox").exists()} " +
                "loader64=${PRootKernel.prootLoaderPath.isNotEmpty()} " +
                "loader32=${PRootKernel.prootLoader32Path.isNotEmpty()}",
        )
        // Fresh capture per process incarnation — a respawned shell must not
        // report its predecessor's dying output as its own.
        synchronized(outputTail) {
            outputHead.setLength(0)
            outputTail.setLength(0)
            outputTotal = 0
        }
        lastExitCode = null

        val cmd = mutableListOf<String>()
        cmd.add(rootfsManager.prootBinary.absolutePath)
        cmd.add("-0")
        // T141: see PRootKernel.buildProotCommand for rationale — translates
        // hardlinks to symlinks so apk install of binutils/gcc works.
        cmd.add("--link2symlink")
        cmd.add("-r")
        cmd.add(rootfsManager.rootfsDir.absolutePath)
        cmd.add("-b"); cmd.add("/dev")
        cmd.add("-b"); cmd.add("/proc")
        cmd.add("-b"); cmd.add("/sys")
        cmd.add("-w"); cmd.add("/root")

        // [P2-proot-resource-hygiene] Same --kill-on-exit as buildProotCommand:
        // guarantees the PRoot tracer exits when this persistent /bin/sh is
        // destroyForcibly'd (oversize recycle, idle recycle, session end). The
        // /bin/sh stays alive for the whole session so this does not shorten
        // the persistent shell's lifetime — it only ensures a clean exit of
        // the tracer (which otherwise leaks native memory at ~6GB scale).
        cmd.add("--kill-on-exit")

        // Apply this session's bind mounts (session-specific, not global)
        for ((linuxPath, hostPath) in sessionBindMounts) {
            cmd.add("-b")
            cmd.add("$hostPath:$linuxPath")
        }

        val handlers = OffloadHandlerCatalog.allHandlerNames
        if (handlers.isNotEmpty()) {
            cmd.add("--native-offload=${NativeOffloadServer.socketName}:${handlers.joinToString(",")}")
        }
        // [FEAT-261021-11] Shell transparent forwarding (see PRootKernel).
        cmd.addAll(com.openminis.app.network.ShellTransparentNet.prootArgs(rootfsManager.prootBinary))

        cmd.add("/bin/sh")

        val debugOffload = com.openminis.app.BuildConfig.DEV_TOOLS

        val processBuilder = ProcessBuilder(cmd)
        // In debug builds we want proot's native_offload stderr logs in
        // logcat, not merged into shell stdout (which would break the
        // __MINIS_DONE__ marker detection). Release keeps the original
        // merged behavior so no stderr output is lost silently.
        processBuilder.redirectErrorStream(!debugOffload)

        val env = processBuilder.environment()
        env["PROOT_TMP_DIR"] = PRootKernel.getProotTmpDir(context).absolutePath
        if (PRootKernel.nativeLibDir.isNotEmpty()) {
            env["LD_LIBRARY_PATH"] = PRootKernel.nativeLibDir
        }
        if (PRootKernel.prootLoaderPath.isNotEmpty()) {
            env["PROOT_LOADER"] = PRootKernel.prootLoaderPath
        }
        if (PRootKernel.prootLoader32Path.isNotEmpty()) {
            env["PROOT_LOADER_32"] = PRootKernel.prootLoader32Path
        }
        env["TERM"] = "dumb"
        env["PS1"] = ""  // Suppress prompt to avoid polluting output
        // Timezone: customEnvironment["TZ"] is seeded at PRootKernel.boot(),
        // but refresh it here in case the system timezone changed between boot
        // and now.
        env["TZ"] = PRootKernel.posixTz()
        if (debugOffload) env["MINIS_NOFF_DEBUG"] = "1"
        // T340: forward the chat session id to native_offload handlers via
        // proot env. NativeOffloadServer reads this off `request.env` and
        // hands it to OffloadPermissionManager so ASK_ONCE grants/denials
        // are scoped per chat session, not globally.
        env["MINIS_CHAT_SESSION_ID"] = sessionId

        for ((key, value) in PRootKernel.customEnvironment) {
            env[key] = value
        }
        // [T-net-android-phase3] Settings > Network "Shell" route: proxy
        // variables for the local entry (empty = direct, unchanged). Before
        // the caller's / user's own variables, which may override them.
        env.putAll(com.openminis.app.network.NetworkShellEnvironment.proxyVariables())

        // [T-android-seccomp-selfheal / GH#186] Applied last so nothing above
        // can clobber it once this device is known to need it.
        if (useNoSeccomp) {
            env[SeccompFallbackPolicy.NO_SECCOMP_ENV] = SeccompFallbackPolicy.NO_SECCOMP_VALUE
        }

        // [T-shell-stall-yes-head] SIGPIPE unblocked in the child; see SpawnSignalMask.
        val p = SpawnSignalMask.start(processBuilder)
        process = p
        // [hud-truthful-sampler] Register the PRoot tracer PID so the live
        // CPU/MEM HUD attributes guest CPU/RSS to the process that actually
        // runs the workload (ptrace bills guest syscalls to this tracer).
        prootPid = PersistentShell.resolvePid(p)
        if (prootPid > 0) {
            SandboxProcRegistry.register(prootPid)
        } else {
            Log.w(TAG, "Could not resolve PRoot tracer pid — HUD will under-report for this shell")
        }
        stdinWriter = BufferedWriter(OutputStreamWriter(p.outputStream, StandardCharsets.UTF_8))

        // Start background reader thread
        Thread({
            readLoop(p)
        }, "PersistentShell-reader").apply {
            isDaemon = true
            start()
        }

        // In debug, drain stderr separately into logcat.
        if (debugOffload) {
            Thread({
                val br = p.errorStream.bufferedReader(StandardCharsets.UTF_8)
                try {
                    for (line in br.lineSequence()) Log.d("PRootStderr", line)
                } catch (_: Exception) {}
            }, "PersistentShell-stderr").apply {
                isDaemon = true
                start()
            }
        }

        // Wait briefly for shell to initialize
        try {
            Thread.sleep(200)
        } catch (_: InterruptedException) {}

        // [T-android-shell-spawn-outcome] Record the OUTCOME of the spawn, not
        // just that one was attempted. "Starting persistent shell process"
        // followed by silence is the signature every field report has, and it
        // cannot distinguish "proot is running fine" from "proot exited during
        // the 200ms window" — the two cases that lead to completely different
        // investigations. Logged to the FILE log (AppLogger, not Log.i) because
        // that is what a user can actually send us; logcat is gone by then.
        val alive = isAlive
        val exit = runCatching { process?.exitValue() }.getOrNull()
        val early = synchronized(outputTail) { outputHead.toString().take(300) }
        com.openminis.app.logging.AppLogger.info(
            TAG,
            "spawn outcome: alive=$alive" +
                (if (exit != null) " exit=$exit" else "") +
                " loader=${PRootKernel.prootLoaderPath.isNotEmpty()}" +
                " noSeccomp=$useNoSeccomp" +
                (if (early.isNotEmpty()) " early=${early.replace('\n', '|')}" else ""),
        )
        Log.i(TAG, "Persistent shell started")
    }

    /**
     * [T-android-shell-death-diagnosability] Captured shell output for
     * premature-death reporting, including chunks that arrive with no pending
     * callback — which readLoop previously discarded outright. In release
     * builds stderr is merged into stdout (redirectErrorStream), so proot's
     * dying words land exactly in that discarded window.
     *
     * HEAD + rolling TAIL, not tail-only. The first crDroid field log proved
     * tail-only insufficient: proot prints its one-line cause FIRST ("proot
     * error: …") and then talloc_enable_leak_report() dumps a multi-KB
     * allocation tree at exit — which evicted the cause and left us staring at
     * HandlerEntry leak rows. The head is where the answer lives; the tail
     * still shows how it ended.
     */
    private val outputHead = StringBuilder()
    private val outputTail = StringBuilder()
    private var outputTotal = 0

    private fun appendTail(text: String) {
        synchronized(outputTail) {
            outputTotal += text.length
            if (outputHead.length < OUTPUT_HEAD_MAX) {
                outputHead.append(text.take(OUTPUT_HEAD_MAX - outputHead.length))
            }
            outputTail.append(text)
            val over = outputTail.length - OUTPUT_TAIL_MAX
            if (over > 0) outputTail.delete(0, over)
        }
    }

    /**
     * Captured output (trimmed) for premature-death reporting: the head (where
     * proot's error line lives), plus the tail when output outgrew the head
     * window, with the elided middle marked.
     */
    fun deathTail(): String = synchronized(outputTail) {
        val head = outputHead.toString().trim()
        if (outputTotal <= OUTPUT_HEAD_MAX) return head // head holds everything
        // Tail buffer starts at byte (outputTotal - tail.length); the head
        // covers [0, OUTPUT_HEAD_MAX). Drop any overlap from the tail so the
        // two windows concatenate without duplication.
        val overlap = OUTPUT_HEAD_MAX - (outputTotal - outputTail.length)
        val tail = outputTail.substring(overlap.coerceIn(0, outputTail.length)).trim()
        if (tail.isEmpty()) return head
        val elided = (-overlap).coerceAtLeast(0)
        val sep = if (elided > 0) "\n…[$elided bytes elided]…\n" else "\n"
        "$head$sep$tail"
    }

    /** Exit code of the dead shell process, when known. */
    @Volatile
    var lastExitCode: Int? = null
        private set

    private fun readLoop(p: Process) {
        // [fix/marker-chunk-boundary] Cross-chunk tail buffer. A single
        // read() can split the __MINIS_DONE_ marker across two chunks;
        // the old per-chunk indexOf never sees a split marker, so the
        // command hung until the 600s timeout. Keep the trailing
        // (markerPattern.length - 1) chars of unmatched output and
        // re-scan them combined with the next chunk.
        var tail: String = ""
        try {
            val buffer = ByteArray(4096)
            val stream = p.inputStream
            // [T-android-pshell-utf8-split] A read boundary can fall inside a
            // multi-byte character; decoding each read on its own turned both
            // halves into U+FFFD. The decoder keeps the unfinished bytes for
            // the next read. Markers are matched on the decoded text below and
            // are ASCII, so this does not change how they are found.
            val decoder = Utf8StreamDecoder()
            while (true) {
                val n = stream.read(buffer)
                // End of stream: what is left of a cut character goes through
                // the same path as any other text, once.
                val text = if (n < 0) decoder.finish() else decoder.decode(buffer, 0, n)
                if (text.isEmpty()) {
                    if (n < 0) break
                    continue
                }
                appendTail(text)

                val cb = pendingCallback
                if (cb != null) {
                    val scan = internalScanMarker(tail, text, cb.marker)
                    cb.appendOutput(scan.beforeMarker)
                    if (cb.lineCallback != null) {
                        feedLines(scan.beforeMarker, cb.lineCallback)
                    }
                    if (scan.hit) {
                        // Signal completion with truncated flag
                        cb.finishOnce(cb.output.toString(), scan.exitCode, cb.truncated)
                        pendingCallback = null
                        tail = ""
                    } else {
                        // Keep the trailing window — the marker (or its
                        // start) may be split across this chunk boundary.
                        tail = scan.keptTail
                    }
                } else {
                    // No pending callback — discard (shell prompt noise) and
                    // reset the tail so no stale bytes leak into the next cmd.
                    tail = ""
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Reader loop ended: ${e.message}")
        }

        // Process exited
        val cb = pendingCallback
        if (cb != null) {
            // EOF with no marker means the shell died — flush any withheld
            // tail (potential split-marker prefix) so the last bytes of the
            // command output aren't lost.
            if (tail.isNotEmpty()) cb.appendOutput(tail)
            cb.finishOnce(cb.output.toString(), -1, cb.truncated)
            pendingCallback = null
        }

        // [T-android-shell-death-diagnosability] Name the cause in the FILE
        // log. exitValue distinguishes death classes (signal deaths are
        // 128+n: 132=SIGILL, 139=SIGSEGV, 159=SIGSYS/seccomp), and the tail
        // carries proot's own error line in release builds. Without these,
        // a field log reads "started → exited" 25ms apart and is
        // unactionable — precisely the shape of the crDroid report.
        val exit = runCatching { p.waitFor() }.getOrNull()
        lastExitCode = exit
        val tail = deathTail()
        com.openminis.app.logging.AppLogger.error(
            TAG,
            "shell process exited code=$exit" +
                (if (tail.isNotEmpty()) " capture=${tail.take(1200)}" else " capture=(no output)"),
        )

        process = null
        stdinWriter = null
        Log.i(TAG, "Persistent shell process exited")

        // [hud-truthful-sampler] The shell died outside stop() (OOM kill,
        // --kill-on-exit cascade) — drop it from the HUD registry so the
        // sampler doesn't keep probing a dead /proc entry.
        if (prootPid > 0) {
            SandboxProcRegistry.unregister(prootPid)
            prootPid = 0
        }
    }

    private fun feedLines(text: String, callback: (String) -> Unit) {
        val lines = text.split('\n')
        for (i in lines.indices) {
            val line = lines[i].replace("\r", "")
            if (line.isNotEmpty() && (i < lines.size - 1 || text.endsWith('\n'))) {
                callback(line)
            } else if (line.isNotEmpty() && i == lines.size - 1) {
                // Partial line — still feed it for real-time updates
                callback(line)
            }
        }
    }

    /**
     * Append [text] to [output], capping at [maxChars]. Returns `true` when
     * truncation occurred (the append was clipped or skipped entirely).
     * Delegates to the top-level [internalTruncateOutput] for JVM testability.
     */
    private fun CommandCallback.appendOutput(text: String) {
        if (internalTruncateOutput(output, text, MAX_OUTPUT_CHARS)) {
            truncated = true
        }
    }

    /**
     * Execute a command in the persistent shell and wait for completion.
     *
     * Wraps the command with a unique marker to detect output boundaries:
     *   {command}; echo "__MINIS_DONE_{marker}_EXIT_$?__"
     *
     * @return Pair of (output, exitCode)
     */
    suspend fun executeCommand(
        command: String,
        timeout: Long = 600_000L,
        lineCallback: ((String) -> Unit)? = null,
        memoryMonitor: ((Long) -> Unit)? = null,
    ): CommandResult {
        ensureStarted()

        val writer = stdinWriter
        if (writer == null || !isAlive) {
            return CommandResult("[Shell not running]", -1)
        }

        // [P2-app-native-oom] Track command count for dense-call recycling.
        commandCount++
        // [shell-generation-scheduler] Snapshot the shell generation so a
        // mid-command recycle (memory monitor, idle sweep, user cancel) can
        // be detected — the continuation's result then belongs to a dead
        // tracer and must not be trusted.
        val genAtStart = generation

        val marker = UUID.randomUUID().toString().take(8)

        // [T-termux-terminal-engine] Pass command via heredoc with a quoted
        // delimiter so the shell performs ZERO expansion on the command body.
        // Single quotes, double quotes, backslashes, dollar signs, backticks
        // all pass through literally — no escape nesting, no quoting hell.
        // Exit code is captured via $? immediately after eval.
        val heredocDelimiter = "ENDOFMINISCMD_${marker}"
        val wrappedCommand = buildString {
            append("eval \"\$(cat <<'$heredocDelimiter'\n")
            append(command)
            if (!command.endsWith('\n')) append('\n')
            append("$heredocDelimiter\n")
            append(")\"\n")
            append("RET=\$?\n")
            append("echo \"__MINIS_DONE_${marker}_EXIT_\${RET}__\"\n")
        }

        return withContext(Dispatchers.IO) {
            // [P2-proot-native-leak] In-flight memory monitor: poll the real
            // PRoot child RSS while the command runs and surface it to the
            // coordinator so a crossing of the high-water mark can recycle
            // the shell BEFORE the child OOMs. Cheap — a /proc read per tick.
            val monitorJob = if (memoryMonitor != null) {
                launch {
                    while (isActive) {
                        val rss = nativeRssMB()
                        if (rss > 0L) memoryMonitor(rss)
                        delay(PROOT_MEM_POLL_MS)
                    }
                }
            } else null

            val result: CommandResult? = withTimeoutOrNull(timeout) {
                suspendCancellableCoroutine { cont ->
                    val cb = CommandCallback(
                        marker = marker,
                        lineCallback = lineCallback,
                    )
                    cb.onComplete = { output, exitCode, truncated ->
                        if (cont.isActive) {
                            cont.resume(CommandResult(output, exitCode, truncated))
                        }
                    }
                    pendingCallback = cb

                    cont.invokeOnCancellation {
                        pendingCallback = null
                    }

                    try {
                        writer.write(wrappedCommand)
                        writer.flush()
                    } catch (e: Exception) {
                        pendingCallback = null
                        if (cont.isActive) {
                            cont.resume(CommandResult("[Write error: ${e.message}]", -1))
                        }
                    }
                }
            }

            monitorJob?.cancel()

            // [shell-generation-scheduler] The shell was recycled while this
            // command was in flight (memory-monitor recycle, idle sweep, user
            // cancel). Its output came from a dead tracer — report the death
            // (exitCode -1) so the coordinator's retry logic rebuilds the
            // shell and re-runs instead of trusting stale output.
            if (genAtStart != generation) {
                return@withContext CommandResult(
                    result?.output.orEmpty(),
                    -1,
                    result?.truncated ?: false,
                )
            }

            if (result == null) {
                // [T-android-shell-timeout-pgid] Issue #358. The old code
                // here did nothing but drop the callback — "cancel pending,
                // but don't kill the shell" — and the runaway kept running in
                // this REUSED shell, still writing to stdout. /bin/sh reads
                // stdin serially, so every later command in the session just
                // queued behind it and burned its own timeout, `echo alive`
                // included. That is the reported permanent wedge.
                val cb = pendingCallback
                pendingCallback = null
                CommandResult("[Command timed out after ${timeout / 1000}s]", 124)
            } else {
                result
            }
        }
    }

    /**
     * Apply environment variables to the running shell.
     *
     * The shell is long-lived and reused across commands, so a stale `export`
     * from a previous turn lingers until something overwrites it. Caller can
     * supply [previousKeys] — the set of variable names injected on the prior
     * call — so any name absent from the new [envVars] is `unset` first. That
     * gives whole-snapshot semantics matching the per-command isolation iOS
     * gets for free with one `/bin/sh` process per command.
     *
     * Empty default for [previousKeys] preserves the original behaviour for
     * system broadcasts (TZ, proxy) that are only meant to overlay specific
     * keys, never wipe the user's env-var snapshot.
     */
    suspend fun applyEnvironment(
        envVars: Map<String, String>,
        previousKeys: Set<String> = emptySet(),
    ) {
        // [T-android-env-first-turn] Remember the snapshot BEFORE the liveness
        // check, and remember it even if the write below fails.
        //
        // This is the first-turn bug. The old code opened with
        // `if (!isAlive) return` and told the caller nothing, so on a cold
        // start the sequence was:
        //
        //   1. the lease spawns shell #1 while PROOT_LOADER is still unset,
        //      and SELinux kills it (`execve("/bin/sh"): Permission denied`);
        //   2. the coordinator exports the user's env into that corpse — this
        //      method returns silently, and the coordinator nonetheless records
        //      the keys in lastInjectedKeys as though they had landed;
        //   3. executeCommand() calls ensureStarted(), which quietly spawns
        //      shell #2 — a brand new process that never saw an `export`.
        //
        // The command then ran with no env at all, which is exactly the
        // reported "first tool call has no environment variables, retrying
        // works". Retrying worked because by then a live shell existed and
        // step 2 actually wrote to it.
        //
        // Holding the snapshot on the shell lets startProcess() replay it into
        // whatever process comes up next, so a respawn can no longer silently
        // drop the user's environment.
        pendingEnv = envVars
        pendingEnvPreviousKeys = previousKeys
        if (!isAlive) return
        writeEnvironment(envVars, previousKeys)
    }

    /**
     * [T-android-env-first-turn] The snapshot last handed to
     * [applyEnvironment], replayed by [startProcess] into every subsequent
     * shell incarnation.
     */
    private var pendingEnv: Map<String, String> = emptyMap()
    private var pendingEnvPreviousKeys: Set<String> = emptySet()

    /** Actually write the exports. Assumes the shell is up. */
    private suspend fun writeEnvironment(
        envVars: Map<String, String>,
        previousKeys: Set<String>,
    ) {
        val writer = stdinWriter ?: return
        withContext(Dispatchers.IO) {
            try {
                for (key in previousKeys - envVars.keys) {
                    writer.write("unset $key\n")
                }
                for ((key, value) in envVars) {
                    // Escape single quotes in values
                    val escaped = value.replace("'", "'\\''")
                    writer.write("export $key='$escaped'\n")
                }
                writer.flush()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to apply env vars: ${e.message}")
            }
        }
    }

    /**
     * [T-android-env-first-turn] Re-export the remembered snapshot into a
     * freshly spawned process. A respawn is a NEW `/bin/sh` with an empty
     * environment, so without this the exports written to the previous
     * incarnation are simply gone.
     *
     * `previousKeys` is deliberately empty: the new process has nothing to
     * unset, and replaying the old unset list would be a no-op at best.
     */
    private suspend fun replayEnvironmentIfAny() {
        if (pendingEnv.isEmpty()) return
        if (!isAlive) return
        writeEnvironment(pendingEnv, previousKeys = emptySet())
    }

    /**
     * [T-stop-choice] "Stop Current Tool Only": kill the command running now
     * and nothing else - the shell stays, and so does any work detached with
     * setsid/nohup (it left this command's group; see ForegroundCommandGroup).
     *
     * The signal goes from the host: proot does not virtualise pids, so the
     * group id the wrapper reported is the host's. Writing a kill into stdin,
     * as the timeout path does, cannot work here because `/bin/sh` reads its
     * next line only after the foreground command returns. Once the group is
     * dead the shell prints the done marker as usual and the call returns with
     * whatever the command had written.
     *
     * Without a group id (no setsid in the guest, or the wrapper has not
     * reported yet) this one shell is recycled instead.
     *
     * @return whether a command was running.
     */
    fun interruptForeground(): Boolean {
        val cb = pendingCallback ?: return false
        val pgid = cb.pgid
        if (pgid != null && pgid > 1) {
            val sent = runCatching {
                android.system.Os.kill(-pgid, android.system.OsConstants.SIGKILL)
            }.onFailure { Log.w(TAG, "interrupt: kill -$pgid failed: ${it.message}") }.isSuccess
            if (sent) {
                Log.i(TAG, "[stop-tool] killed foreground process group $pgid")
                return true
            }
        }
        Log.i(TAG, "[stop-tool] no process group to kill (pgid=$pgid) - recycling this shell")
        stop()
        return true
    }

    /**
     * Stop the persistent shell.
     */
    fun stop() {
        generation++
        // [hud-truthful-sampler] Drop the tracer from the HUD registry.
        if (prootPid > 0) {
            SandboxProcRegistry.unregister(prootPid)
            prootPid = 0
        }
        try { stdinWriter?.close() } catch (_: Exception) {}
        stdinWriter = null
        val proc = process
        process = null
        if (proc != null) {
            // [P2-pipe-leak] 关闭所有流防止管道泄漏
            try { proc.inputStream.close() } catch (_: Exception) {}
            try { proc.outputStream.close() } catch (_: Exception) {}
            try { proc.errorStream.close() } catch (_: Exception) {}
            // [fix/stop-lag] `destroyForcibly()` only sends SIGKILL — the PRoot
            // tracer's process-tree teardown takes 1–2 s on long tasks. The old
            // code synchronously `waitFor(3s)` here, and this path runs on the
            // UI main thread (cancelStream → stopCurrentCommand → stop), so a
            // user tapping Stop froze for 1–2 s. Now: SIGKILL then return
            // immediately; a daemon reaper does a bounded waitFor to reap the
            // zombie, and readLoop() also clears `process`/`pendingCallback` at
            // EOF, so nothing depends on this wait having happened here.
            proc.destroyForcibly()
            val reaper = Thread({
                try { proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
            }, "PersistentShell-reaper")
            reaper.isDaemon = true
            reaper.start()
        }
        pendingCallback?.let {
            it.finishOnce(it.output.toString(), -1, it.truncated)
        }
        pendingCallback = null
        commandCount = 0
        Log.i(TAG, "Persistent shell stopped")
    }
}

/**
 * Pure function: parse the exit code from a `__MINIS_DONE_{marker}_EXIT_{code}__`
 * marker string. Returns -1 when no valid code is found.
 *
 * Extracted as a top-level function so it can be JVM-tested without loading
 * [PersistentShell] (which depends on `android.content.Context`).
 */
internal fun internalParseMinisExitCode(text: String, marker: String): Int {
    val regex = Regex("__MINIS_DONE_${Regex.escape(marker)}_EXIT_(\\d+)__")
    val match = regex.find(text)
    return match?.groupValues?.get(1)?.toIntOrNull() ?: -1
}

/**
 * Pure function: append [text] to [output], capping at [maxChars]. Returns
 * `true` when truncation occurred (the append was clipped or skipped entirely).
 * The process should continue reading (to avoid pipe back-pressure), but no
 * further text is accumulated.
 *
 * Extracted as a top-level function so it can be JVM-tested without loading
 * [PersistentShell] (which depends on `android.content.Context`).
 */
internal fun internalTruncateOutput(output: StringBuilder, text: String, maxChars: Int): Boolean {
    val remaining = maxChars - output.length
    if (remaining <= 0) return true
    if (text.length > remaining) {
        output.append(text, 0, remaining)
        return true
    }
    output.append(text)
    return false
}

/**
 * Cross-chunk scan for the completion marker. `text` is the latest chunk
 * read from the shell's stdout; `tail` is the trailing window withheld from
 * the PREVIOUS chunk (it may hold the start of a marker that got split).
 *
 * Hit  → [MarkerScanResult.beforeMarker] = all output before the marker,
 *        [MarkerScanResult.exitCode] = parsed exit code, `keptTail` empty.
 * Miss → [MarkerScanResult.beforeMarker] = output safe to flush now,
 *        [MarkerScanResult.keptTail] = last (markerPattern.length - 1)
 *        chars that could be a split marker prefix (must be re-scanned with
 *        the next chunk).
 *
 * Extracted as a pure function so the split-marker behaviour is JVM-testable
 * without Android deps (see [internalParseMinisExitCode]).
 */
internal data class MarkerScanResult(
    val hit: Boolean,
    val beforeMarker: String,
    val exitCode: Int,
    val keptTail: String,
)

internal fun internalScanMarker(tail: String, text: String, marker: String): MarkerScanResult {
    val markerPattern = "__MINIS_DONE_${marker}_EXIT_"
    val combined = if (tail.isEmpty()) text else tail + text
    val idx = combined.indexOf(markerPattern)
    return if (idx >= 0) {
        MarkerScanResult(
            hit = true,
            beforeMarker = combined.substring(0, idx),
            exitCode = internalParseMinisExitCode(combined.substring(idx), marker),
            keptTail = "",
        )
    } else {
        val keepLen = (markerPattern.length - 1).coerceAtMost(combined.length)
        val flushEnd = combined.length - keepLen
        MarkerScanResult(
            hit = false,
            beforeMarker = combined.substring(0, flushEnd),
            exitCode = -1,
            keptTail = combined.substring(flushEnd),
        )
    }
}
