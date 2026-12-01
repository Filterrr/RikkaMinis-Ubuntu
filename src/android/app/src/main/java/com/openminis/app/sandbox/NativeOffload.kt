package com.openminis.app.sandbox

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.util.Log
import com.openminis.app.BuildConfig
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Hard cap on the total encoded size of a single incoming offload request
 * frame (header + argv + env + cwd) read from the unix socket. The per-field
 * limits in [readLEString] bound individual strings but not the aggregate:
 * a hostile or buggy guest could stream thousands of near-1 MiB entries
 * and OOM the host while the arg/env maps grow. Mirrors the shell-output
 * cap precedent ([PersistentShell.MAX_OUTPUT_CHARS]) — real offload
 * requests are a few KB, so 1 MiB is generous headroom.
 */
internal const val MAX_REQUEST_BYTES = 1024 * 1024  // 1 MiB

/**
 * Monotonic byte counter for decoding one offload request frame. Aborts
 * with [IllegalStateException] as soon as the cumulative frame size
 * exceeds [maxBytes] — before the offending string is materialized —
 * so oversized requests fail fast instead of ballooning host memory.
 */
internal class OffloadRequestBudget(private val maxBytes: Int) {
    /** Cumulative bytes charged for the current frame. */
    var total: Int = 0
        private set

    /** Charge [bytes] toward the budget; throws once the cap is exceeded. */
    fun charge(bytes: Int) {
        total += bytes
        check(total <= maxBytes) {
            "offload request too large: $total bytes > $maxBytes limit"
        }
    }
}

internal fun DataInputStream.readLEInt(budget: OffloadRequestBudget): Int {
    budget.charge(4)
    val buf = ByteArray(4)
    readFully(buf)
    return ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).int
}

internal fun DataInputStream.readLEString(budget: OffloadRequestBudget): String {
    val len = readLEInt(budget)
    if (len < 0 || len > 1 shl 20) throw IllegalStateException("bad string len $len")
    if (len == 0) return ""
    budget.charge(len)
    val buf = ByteArray(len)
    readFully(buf)
    return String(buf, Charsets.UTF_8)
}

/**
 * Host-side endpoint of the proot `native_offload` extension.
 *
 * The guest issues `execve("<handler-name>", argv, envp)`; the proot
 * extension sends argv/env/cwd over an abstract unix socket to this
 * server. The server dispatches to the registered [NativeOffloadHandler],
 * writes the handler's combined output into a tmpfile inside the guest's
 * /tmp, and replies with `(exit_code, guest_tmpfile_path)`. The extension
 * then rewrites the execve into `/bin/cat <tmpfile>` so the guest sees
 * the handler output as plain stdout.
 *
 * Mirrors iOS `native_offload_add_handler` + `native_offload_exec`.
 */
data class NativeOffloadRequest(
    val pid: Int,
    val argv: List<String>,
    val env: Map<String, String>,
    val cwd: String,
    /**
     * T340: chat session id forwarded by the agent shell via the
     * `MINIS_CHAT_SESSION_ID` env var. Lets [OffloadPermissionManager]
     * scope ASK_ONCE grants/denials per-chat-session instead of using
     * a single process-wide bucket. Null when the offload originates
     * outside a chat (e.g. interactive terminal) — handlers fall back
     * to `OFFLOAD_GLOBAL_SESSION_ID` in that case.
     */
    val sessionId: String? = null,
)

data class NativeOffloadResult(
    val exitCode: Int,
    val output: String,
)

fun interface NativeOffloadHandler {
    fun handle(request: NativeOffloadRequest): NativeOffloadResult
}

/** [T-native-offload-peer-uid] Only this app's own uid may use the offload socket. */
internal object PeerCheck {
    fun allowed(peerUid: Int, myUid: Int): Boolean = peerUid >= 0 && peerUid == myUid
}

/** [T-offload-cloexec-api29] Os.fcntlInt is public SDK API from 30 (R) on. */
internal fun canSetCloseOnExec(sdkInt: Int): Boolean = sdkInt >= 30

object NativeOffloadServer {
    private const val TAG = "NativeOffloadServer"
    private const val SOCKET_BASE = "native-offload"
    private const val MAGIC_REQ = 0x46464F4E  // 'N' 'O' 'F' 'F' little-endian
    private const val MAGIC_RSP = 0x52464F4E  // 'N' 'O' 'F' 'R'
    private const val VERSION = 1

    // [native-rss-tool-guard] Maximum concurrent native-offload worker
    // threads. Matches the shell coordinator's MAX_CONCURRENT_SHELLS so a
    // burst of concurrent offload requests never exceeds the concurrency the
    // rest of the memory-budget machinery was sized for.
    internal const val MAX_CONCURRENT_WORKERS = 2

    // [dual-appid] The abstract unix socket name MUST be unique per install
    // identity (applicationId), otherwise a co-existing lab build
    // (com.openminis.app.lab) and the stable build (com.openminis.app) fight
    // over the same abstract socket name and one of them fails to bind
    // ("failed to bind abstract socket 'native-offload' ... previous process
    // holding the namespace?") and crashes in MinisApp.onCreate. Keying the
    // name off BuildConfig.APPLICATION_ID makes each install bind its own
    // socket. libproot's native_offload extension is fully parameterized over
    // this name (received via `--native-offload=<name>:<handlers>` in
    // PRootKernel), so the Kotlin and C sides stay consistent.
    private val SOCKET_NAME =
        SOCKET_BASE + "-" + BuildConfig.APPLICATION_ID.replace('.', '_')

    val socketName: String = SOCKET_NAME

    private val handlers = ConcurrentHashMap<String, NativeOffloadHandler>()
    private val counter = AtomicLong(0)

    /**
     * [GH #453] Most offload calls served at once; one more is answered
     * "busy" (exit 75) instead of getting a thread. Each call holds a worker
     * thread (about 1 MB of stack) until its handler returns, and the protocol
     * has no cancel message, so a handler that never returns used to leak its
     * thread for the life of the process. The known never-returning waits are
     * now bounded (OffloadPermissionManager.DECISION_TIMEOUT_MS), but the long
     * legitimate ones remain - `minis-scheduled run` waits for a whole agent
     * run (up to ~90 min), `model_use` for a full model reply, and each
     * sub-agent's shell can have one in flight. 128 is far above what those
     * need together and far below where thread creation fails, so this only
     * ever turns an unknown leak into a visible, logged error instead of a
     * crash. Rejecting rather than queueing: a queue behind stuck handlers
     * would hang every later command.
     */
    internal const val MAX_CONCURRENT_CALLS = 128

    /** [GH #453] Exit code of a call refused at [MAX_CONCURRENT_CALLS] (EX_TEMPFAIL). */
    internal const val EXIT_BUSY = 75

    internal val inFlight = OffloadInFlight()
    private val lastBusyLogMs = AtomicLong(0)
    @Volatile
    private var serverSocket: LocalServerSocket? = null
    private var acceptThread: Thread? = null

    // [T-offload-tmpfile-leak] Response tmpfiles written to rootfs /tmp,
    // tracked by a bounded ledger ([OffloadTmpFileLedger], audit-RC7) instead
    // of the old single-slot `lastTmpHost`. Without tracking, the rootfs /tmp
    // (a tmpfs = RAM-backed) accumulates one .native-offload-* file per call
    // forever — with large outputs (logcat, ps) that is real RAM the UI
    // process never gets back. The single-slot design also raced under
    // concurrent sessions (leaked files / deleted not-yet-cat'd files); the
    // ledger keeps the newest files and evicts oldest-first under one lock.
    private val tmpLedger = OffloadTmpFileLedger()

    // [native-rss-tool-guard / D-2] Bounded worker concurrency. Previously each
    // accepted connection spawned an unbounded `thread {}` — with several
    // concurrent sessions each offloading repeatedly, the per-thread native
    // stack + handler allocations accumulate in the main process with no
    // backpressure. Cap concurrent worker threads to the same bound as the
    // shell coordinator; excess requests queue on the semaphore instead of
    // spawning a new OS thread.
    // [D-2] sized at start() from the shared ConcurrencyPrefs cap (kept aligned
    // with SessionConcurrencyManager / ExecutionCoordinator). @Volatile because
    // it is replaced once in start(); never resized at runtime.
    @Volatile
    private var workerConcurrency = java.util.concurrent.Semaphore(MAX_CONCURRENT_WORKERS, true)

    @Volatile
    private var rootfsTmpDir: File? = null

    val registeredHandlers: Set<String> get() = handlers.keys.toSet()

    fun register(name: String, handler: NativeOffloadHandler) {
        require(name.isNotEmpty())
        handlers[name] = handler
        Log.d(TAG, "register '$name' (total=${handlers.size})")
    }

    /**
     * Bind the server. Never throws and never sleeps on the caller's thread.
     *
     * [T-native-offload-bind] One synchronous attempt, as before, so on the
     * normal path the socket is listening before onCreate returns and before
     * any shell can start. If that attempt fails (the name is held by
     * someone else), the app keeps running without native offload: the
     * offload CLIs report themselves unavailable (see [awaitListening] and
     * the handler stubs) and a daemon thread retries the bind in the
     * background until it succeeds. Previously this threw from
     * Application.onCreate after ~1.55 s of sleeps on the main thread, and a
     * name held for longer than that put the app into an endless crash loop.
     */
    @Synchronized
    fun start(rootfsDir: File) {
        rootfsTmpDir = File(rootfsDir, "tmp")
        // [D-2] size the offload worker cap from the shared ConcurrencyPrefs
        // knob (runs after ConcurrencyPrefs.prime in MinisApp.onCreate), kept
        // aligned with the shell coordinator + session slot cap.
        workerConcurrency = java.util.concurrent.Semaphore(
            com.openminis.app.data.ConcurrencyPrefs.maxConcurrentSessions(),
            true,
        )
        if (serverSocket != null) return

        val s = tryBind(attempt = 1)
        if (s != null) {
            onBound(s)
            return
        }
        degradedSinceMs = android.os.SystemClock.uptimeMillis()
        Log.w(TAG, "native offload unavailable: '$socketName' is held by another process; " +
            "offload CLIs report unavailable, retrying the bind in the background")
        retryThread = thread(name = "native-offload-rebind", isDaemon = true) { retryBindLoop() }
    }

    /**
     * Wait up to [timeoutMs] for the server to be listening. Returns at once
     * when it already is (the normal case), when no bind is pending, on the
     * main thread, or once [AWAIT_WINDOW_MS] have passed since the first
     * bind failed. Shell launchers pass `--native-offload` only when this
     * returns true: a proot pointed at a name nobody of ours serves either
     * fails each offload silently or, when another process holds the name
     * without accepting, blocks in connect/read forever.
     */
    fun awaitListening(timeoutMs: Long = AWAIT_LISTENING_MS): Boolean {
        if (serverSocket != null) return true
        if (retryThread == null) return false
        if (android.os.Looper.getMainLooper()?.isCurrentThread == true) return false
        val sinceFail = android.os.SystemClock.uptimeMillis() - degradedSinceMs
        if (sinceFail > AWAIT_WINDOW_MS) return false
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, AWAIT_WINDOW_MS - sinceFail)
        while (serverSocket == null && retryThread != null && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(50) } catch (_: InterruptedException) { break }
        }
        return serverSocket != null
    }

    private fun tryBind(attempt: Int): LocalServerSocket? =
        try {
            LocalServerSocket(socketName)
        } catch (e: java.io.IOException) {
            if (attempt <= RETRY_DELAYS_MS.size + 1 || attempt % 10 == 0) {
                Log.w(TAG, "bind '$socketName' attempt $attempt failed: ${e.message}")
            }
            null
        }

    /**
     * [T-native-offload-cloexec] Keep the listening socket out of every
     * process we exec. Without FD_CLOEXEC the terminal's proot and every
     * guest process under it (fork+execve in pty_bridge.c) held the bound
     * name, so one of them outliving the app would keep the name taken and
     * every later launch would find it in use. Nothing needs to inherit it:
     * proot connects by name.
     */
    private fun setCloseOnExec(s: LocalServerSocket) {
        // [T-offload-cloexec-api29] Os.fcntlInt is public only from API 30. On
        // 26-29 it is a greylisted hidden method: linking it throws
        // NoSuchMethodError - an Error, not an Exception - which killed the
        // process from the bind-retry thread the first time a shell started
        // (Android 10, 1.15-beta.3). Below 30 the socket stays inheritable, as
        // it was before f61d6f472; a stale holder of the name is already
        // handled by the bind-retry loop.
        if (!canSetCloseOnExec(android.os.Build.VERSION.SDK_INT)) {
            Log.i(TAG, "FD_CLOEXEC on the offload socket skipped below API 30")
            return
        }
        try {
            android.system.Os.fcntlInt(s.fileDescriptor, android.system.OsConstants.F_SETFD, android.system.OsConstants.FD_CLOEXEC)
        } catch (t: Throwable) {
            Log.w(TAG, "FD_CLOEXEC on the offload socket failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun retryBindLoop() {
        var attempt = 1
        while (true) {
            val delay = RETRY_DELAYS_MS.getOrElse(attempt - 1) { RETRY_STEADY_MS }
            try {
                Thread.sleep(delay)
            } catch (_: InterruptedException) {
                return
            }
            attempt++
            val s = tryBind(attempt) ?: continue
            synchronized(this) {
                retryThread = null
                degradedSinceMs = 0L
                onBound(s)
            }
            Log.i(TAG, "native offload recovered after $attempt bind attempts")
            return
        }
    }

    private fun onBound(s: LocalServerSocket) {
        setCloseOnExec(s)
        serverSocket = s
        acceptThread = thread(name = "native-offload-accept", isDaemon = true) {
            runAcceptLoop(s)
        }
        Log.i(TAG, "listening on abstract socket '$socketName' " +
            "handlers=${handlers.keys.sorted()} tmpDir=${rootfsTmpDir?.absolutePath}")

        // [T-android-offload-tmp-leak] Sweep reply files orphaned by earlier
        // app processes. See sweepStaleReplies for why this is safe here and
        // why the mechanism leaks in the first place.
        sweepStaleReplies(all = true)
    }

    /**
     * [T-android-offload-tmp-leak] Delete `.native-offload-*` reply files.
     *
     * WHY THESE LEAK. Each offload call writes the handler's combined output to
     * `<rootfs>/tmp/.native-offload-<pid>-<seq>` and returns the GUEST path;
     * proot's native_offload extension then rewrites the tracee's execve into
     * `/bin/cat <tmpfile>`. So the host cannot delete the file at reply time —
     * `cat` has not run yet, and deleting it would turn every offload call into
     * "No such file or directory". Nothing else ever removed them either
     * (`delete`/`cleanup` were zero occurrences in this file), so one file
     * accumulated per offload call, forever: measured on a dev device, 35 files
     * spanning 12 days and surviving many app restarts, growing +1 per call.
     * On a heavy user's device this reached thousands of files / GBs, showing
     * up as an inflated "Shell container" figure on the storage screen.
     *
     * WHY DELETING IS SAFE HERE.
     *  - [all] = true is used at server start. Any file present then belongs to
     *    a PREVIOUS app process: its tracee died with that process, so no `cat`
     *    can still be pending on it.
     *  - [all] = false keeps files younger than [REPLY_TTL_MS] and is used
     *    opportunistically while serving. The TTL is what makes it safe: it only
     *    ever removes files far older than the microseconds between writing the
     *    reply and the rewritten `cat` reading it. A pathologically stopped
     *    tracee (SIGSTOP between execve-enter and the read) is the sole way to
     *    exceed it, and that already means the caller is not reading its output.
     *
     * Failures are logged and swallowed: a leaked temp file must never break an
     * offload call.
     */
    private fun sweepStaleReplies(all: Boolean) {
        val dir = rootfsTmpDir ?: return
        try {
            val cutoff = System.currentTimeMillis() - REPLY_TTL_MS
            var removed = 0
            var bytes = 0L
            dir.listFiles { f -> f.isFile && f.name.startsWith(REPLY_PREFIX) }?.forEach { f ->
                if (!all && f.lastModified() > cutoff) return@forEach
                val len = f.length()
                if (f.delete()) {
                    removed++
                    bytes += len
                }
            }
            if (removed > 0) {
                Log.i(TAG, "swept $removed stale reply file(s), freed ${bytes / 1024}KB (all=$all)")
            }
        } catch (e: Exception) {
            Log.w(TAG, "sweepStaleReplies failed: ${e.message}")
        }
    }

    @Synchronized
    fun stop() {
        retryThread?.interrupt()
        retryThread = null
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        acceptThread = null
        // [audit-RC7] Server is going away — no guest will ever cat the
        // tracked tmpfiles again. Reclaim them now instead of leaking RAM
        // until the next rootfs reset.
        tmpLedger.clearAll()
    }

    private fun runAcceptLoop(s: LocalServerSocket) {
        while (true) {
            val client = try {
                s.accept()
            } catch (e: Exception) {
                Log.i(TAG, "accept loop terminated: ${e.message}")
                return
            }
            Log.d(TAG, "accepted client from proot extension")
            thread(name = "native-offload-worker", isDaemon = true) {
                // [native-rss-tool-guard] Bounded concurrency: acquire the
                // worker slot BEFORE reading the frame so a burst of
                // concurrent offload requests queues here instead of each
                // spawning an unbounded handler thread that bloats native
                // heap. The slot is released on every exit path (success,
                // decode error, handler throw) so one bad client can't leak
                // the worker permit.
                val acquired = try {
                    workerConcurrency.acquire()
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    runCatching { client.close() }
                    return@thread
                }
                try {
                    handleClient(client)
                } catch (e: Exception) {
                    Log.w(TAG, "worker error: ${e.message}", e)
                } finally {
                    workerConcurrency.release()
                    try { client.close() } catch (_: Exception) {}
                }
            } catch (t: Throwable) {
                // pthread_create failed (GH #453's OutOfMemoryError): refuse
                // this call and keep accepting rather than lose the server.
                inFlight.release()
                Log.w(TAG, "could not start an offload worker: $t")
                try { client.close() } catch (_: Exception) {}
            }
        }
    }

    /**
     * [GH #453] Answer a call over [MAX_CONCURRENT_CALLS] on the accept thread:
     * read its request (proot sends it at once; 2 s read timeout), reply busy
     * with the commands currently holding the slots.
     */
    private fun rejectBusy(client: LocalSocket) {
        val busy = inFlight.summary()
        val now = System.currentTimeMillis()
        val last = lastBusyLogMs.get()
        if (now - last > 60_000 && lastBusyLogMs.compareAndSet(last, now)) {
            Log.w(TAG, "[GH453] refusing offload call: $MAX_CONCURRENT_CALLS calls in flight ($busy)")
        }
        try {
            client.soTimeout = 2_000
            val peerUid = try { client.peerCredentials.uid } catch (e: Exception) { -1 }
            if (!PeerCheck.allowed(peerUid, android.os.Process.myUid())) return
            val request = readRequest(DataInputStream(client.inputStream)) ?: return
            writeReply(
                DataOutputStream(client.outputStream),
                request.pid,
                NativeOffloadResult(
                    exitCode = EXIT_BUSY,
                    output = "native_offload: busy - $MAX_CONCURRENT_CALLS offload calls are still running ($busy). " +
                        "Try again when some finish.\n",
                ),
            )
        } catch (e: Exception) {
            Log.w(TAG, "busy reply failed: ${e.message}")
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

        // Bounded frame decode: every byte read (header, argv, env, cwd)
        // is charged against MAX_REQUEST_BYTES and aborts the request the
        // moment the cumulative size exceeds it — an oversized/hostile
        // frame is rejected with a logged error instead of allocating
        // unbounded arg/env strings on the host.
        val budget = OffloadRequestBudget(MAX_REQUEST_BYTES)
        val magic = input.readLEInt(budget)
        if (magic != MAGIC_REQ) {
            Log.w(TAG, "bad magic: 0x${magic.toUInt().toString(16)}")
            return null
        }
        val version = input.readLEInt(budget)
        if (version != VERSION) {
            Log.w(TAG, "unsupported version $version")
            return null
        }

        val pid = input.readLEInt(budget)
        val argc = input.readLEInt(budget)
        if (argc < 0 || argc > 256) throw IllegalStateException("bad argc=$argc")
        val argv = ArrayList<String>(argc)
        repeat(argc) { argv.add(input.readLEString(budget)) }

        val envc = input.readLEInt(budget)
        if (envc < 0 || envc > 4096) throw IllegalStateException("bad envc=$envc")
        val env = LinkedHashMap<String, String>(envc)
        repeat(envc) {
            val s = input.readLEString(budget)
            val eq = s.indexOf('=')
            if (eq >= 0) env[s.substring(0, eq)] = s.substring(eq + 1) else env[s] = ""
        }
        val cwd = input.readLEString(budget)

        val name = argv.firstOrNull().orEmpty().substringAfterLast('/')
        Log.d(TAG, "recv pid=$pid name='$name' argc=$argc argv=$argv cwd=$cwd envc=$envc")

        val t0 = System.nanoTime()
        val handler = handlers[name]

        // [offload-rss] 打点定位：handler 执行前后各读一次主进程 VmRSS，
        // 把增量归因到具体 handler 名（model-use/sessions/browser-use/weather …）。
        // 泄漏的 mmap / thread-stack / mapped-tmpfile 增长正是 2026-08-17/19 SIGABRT 的形态，
        // 但之前这条 native-offload 路径没有任何 RSS 归因——这是「泄漏涨在哪个 handler」的盲区。
        // 打点零副作用（OffloadRssProbe 读 /proc 失败返回 0），不影响 handler 结果。
        val rssBeforeKb = OffloadRssProbe.rssKb()
        val result = if (handler == null) {
            Log.w(TAG, "no handler registered for '$name' (known=${handlers.keys})")
            NativeOffloadResult(exitCode = 127, output = "native_offload: no handler for '$name'\n")
        } else {
            try {
                handler.handle(NativeOffloadRequest(
                    pid = pid,
                    argv = argv,
                    env = env,
                    cwd = cwd,
                    sessionId = env["MINIS_CHAT_SESSION_ID"]?.takeIf { it.isNotEmpty() },
                ))
            } catch (e: Exception) {
                Log.w(TAG, "handler '$name' threw: ${e.message}", e)
                NativeOffloadResult(exitCode = 1, output = "native_offload: ${e.message}\n")
            }
        }
        val rssAfterKb = OffloadRssProbe.rssKb()
        if (handler != null) {
            OffloadRssProbe.record(name, rssBeforeKb, rssAfterKb)
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000

        val tmpDir = rootfsTmpDir ?: throw IllegalStateException("server not started")
        tmpDir.mkdirs()

        // [audit-RC7] Register the new tmpfile in the bounded ledger. The
        // ledger evicts (deletes) the oldest tracked file once it exceeds
        // capacity — an evicted file has survived several full reply→cat
        // cycles, so the guest has long consumed it. Deletion happens for
        // exactly one thread per file (ledger-internal lock): no orphan, no
        // double-delete, no deleting a file the guest hasn't cat'd yet.
        val seq = counter.incrementAndGet()
        val tmpHost = File(tmpDir, "$REPLY_PREFIX$pid-$seq")
        tmpHost.writeText(result.output)
        tmpLedger.rotate(tmpHost)
        val tmpGuest = "/tmp/${tmpHost.name}"

        // [T-android-offload-tmp-leak] Bound growth WITHIN a long-running
        // process. The start-time sweep only catches files from previous
        // processes, but a single session can issue thousands of offload calls
        // (agent loops shelling out repeatedly), so without this the leak simply
        // moves from "across restarts" to "within one run". Age-gated, so the
        // file just written — and any other still awaiting its `cat` — is never
        // touched. Sampled rather than run per reply to keep the hot path cheap.
        if (seq % SWEEP_EVERY_N_REPLIES == 0L) sweepStaleReplies(all = false)

        output.writeLEInt(MAGIC_RSP)
        output.writeLEInt(result.exitCode)
        output.writeLEString(tmpGuest)
        output.flush()
        return tmpGuest
    }

    // ---- little-endian helpers ----

    private fun DataOutputStream.writeLEInt(v: Int) {
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()
        write(buf)
    }

    private fun DataOutputStream.writeLEString(s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        writeLEInt(bytes.size)
        if (bytes.isNotEmpty()) write(bytes)
    }
}
