package com.rikkaminis.desktop

import com.openminis.core.HostToolPolicy
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** A reviewed host shell, NOT an OS sandbox. Project directory is only the initial cwd. */
class ApprovedCommandExecutor {
    /**
     * [submit] must call its factory exactly once while holding the caller's lifecycle lock,
     * after checking approval/root identity, and register the returned process before unlocking.
     * Only process creation/registration happens there; stdin, capture and waiting happen here.
     */
    fun execute(directory: String, arguments: JsonObject, submit: (() -> Process) -> Process): JsonObject {
        val command = HostToolPolicy.commandArguments(arguments)
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        val environment = safeEnvironment(System.getenv(), windows)
        val shell = if (windows) {
            val systemRoot = environment.getValue("SystemRoot")
            listOf("$systemRoot\\System32\\cmd.exe", "/d", "/s", "/c", command.command)
        } else listOf("/bin/sh", "-c", command.command)
        val builder = ProcessBuilder(shell).directory(File(directory))
        builder.environment().apply { clear(); putAll(environment) }
        val started = System.nanoTime()
        val deadline = started + TimeUnit.SECONDS.toNanos(command.timeoutSeconds.toLong())
        val spawned = AtomicReference<Process?>()
        val factoryUsed = AtomicBoolean()
        var stdout: Capture? = null
        var stderr: Capture? = null
        var completed = false
        try {
            val process = submit {
                check(factoryUsed.compareAndSet(false, true)) { "Command process factory must be invoked exactly once" }
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                builder.start().also { spawned.set(it) }
            }
            check(process === spawned.get()) { "Command submission must return the created process" }
            process.outputStream.close() // Noninteractive, only after the caller registered cancellation.
            stdout = Capture(process.inputStream, "approved-command-stdout")
            stderr = Capture(process.errorStream, "approved-command-stderr")
            stdout.start()
            stderr.start()
            var timedOut = false
            while (process.isAlive || !stdout.finished || !stderr.finished) {
                if (Thread.interrupted()) throw InterruptedException()
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) { timedOut = true; break }
                // A child can retain a pipe after the shell exits: the same deadline bounds drain.
                val slice = minOf(remaining, TimeUnit.MILLISECONDS.toNanos(20))
                if (process.isAlive) process.waitFor(slice, TimeUnit.NANOSECONDS)
                else if (!stdout.finished) stdout.await(slice)
                else stderr.await(slice)
            }
            if (Thread.interrupted()) throw InterruptedException()
            if (timedOut) cancel(process)
            val out = stdout.snapshot()
            val err = stderr.snapshot()
            val exitCode = if (process.isAlive) JsonNull else JsonPrimitive(process.exitValue())
            val result = buildJsonObject {
                put("stdout", out.text)
                put("stderr", err.text)
                put("exitCode", exitCode)
                put("durationMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started))
                put("timedOut", timedOut)
                put("stdoutTruncated", out.truncated)
                put("stderrTruncated", err.truncated)
                put("truncated", out.truncated || err.truncated)
                put("outputEncoding", "UTF-8 with replacement for invalid or incomplete sequences")
            }
            completed = true
            return result
        } finally {
            // Also handles submit throwing after creating a process but before returning it.
            spawned.get()?.let { process ->
                if (!completed) cancel(process)
                // Closing a pipe can wait for a reader's monitor while a descendant holds it open.
                // Never perform that close, or an unbounded join, on the execution/Store thread.
                stdout?.stop()
                stderr?.stop()
                closeAsynchronously(process)
            }
        }
    }

    /** Best effort only. No waiting or stream I/O: safe to call under the Store lifecycle lock. */
    fun cancel(process: Process) {
        try {
            process.toHandle().descendants().use { descendants ->
                descendants.forEach { child ->
                    try { child.destroyForcibly() } catch (_: Exception) { /* Already gone or inaccessible. */ }
                }
            }
        } catch (_: Exception) { /* Some Process implementations cannot enumerate descendants. */ }
        try { process.destroyForcibly() } catch (_: Exception) { /* Best effort; no rollback guarantee. */ }
    }

    private fun closeAsynchronously(process: Process) {
        Thread({
            for (stream in listOf(process.outputStream, process.inputStream, process.errorStream)) {
                try { stream.close() } catch (_: Exception) { /* Pipe may already be closed. */ }
            }
        }, "approved-command-close").apply { isDaemon = true; start() }
    }

    private class Capture(private val stream: InputStream, private val name: String) {
        private val bytes = ByteArrayOutputStream()
        private val done = CountDownLatch(1)
        private val stopped = AtomicBoolean()
        private var overflow = false
        val finished: Boolean get() = done.count == 0L
        fun start() {
            Thread({
                try {
                    val buffer = ByteArray(8192)
                    while (!stopped.get()) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        synchronized(bytes) {
                            val keep = minOf(count, OUTPUT_LIMIT_BYTES - bytes.size())
                            if (keep > 0) bytes.write(buffer, 0, keep)
                            if (keep < count) overflow = true
                        }
                    }
                } catch (_: Exception) { /* Cancellation closes pipes; partial output is still useful. */ }
                finally { done.countDown() }
            }, name).apply { isDaemon = true; start() }
        }
        fun await(nanos: Long) { done.await(nanos, TimeUnit.NANOSECONDS) }
        fun stop() { stopped.set(true) }
        fun snapshot(): Output = synchronized(bytes) {
            val text = bytes.toString(StandardCharsets.UTF_8)
            // Invalid bytes expand to three-byte replacement characters; bound returned UTF-8 too.
            var index = 0
            var encodedBytes = 0
            while (index < text.length) {
                val point = text.codePointAt(index)
                val width = when { point <= 0x7f -> 1; point <= 0x7ff -> 2; point <= 0xffff -> 3; else -> 4 }
                if (encodedBytes + width > OUTPUT_LIMIT_BYTES) break
                encodedBytes += width
                index += Character.charCount(point)
            }
            Output(text.substring(0, index), overflow || index < text.length)
        }
    }

    private data class Output(val text: String, val truncated: Boolean)

    companion object {
        const val OUTPUT_LIMIT_BYTES = 64 * 1024

        /** Deliberately exclude HOME, application state, credentials and shell startup variables. */
        internal fun safeEnvironment(inherited: Map<String, String>, windows: Boolean): Map<String, String> {
            val clean = linkedMapOf<String, String>()
            fun safe(value: String) = value.length <= 4096 && value.none { it.code < 32 || it.code == 127 }
            if (windows) {
                val root = inherited.entries.firstOrNull { it.key.equals("SystemRoot", true) }?.value
                    ?.takeIf { safe(it) && Regex("[A-Za-z]:[\\\\/].*").matches(it) }
                    ?: "C:\\Windows"
                clean["SystemRoot"] = root
                clean["WINDIR"] = root
                clean["COMSPEC"] = "$root\\System32\\cmd.exe"
                clean["PATHEXT"] = ".COM;.EXE;.BAT;.CMD"
                clean["PATH"] = "$root\\System32;$root;$root\\System32\\Wbem"
            } else {
                clean["PATH"] = "/usr/bin:/bin:/usr/sbin:/sbin"
            }
            // Exact locale names only. LC_* in general would include loader-like future variables.
            val locales = setOf("LANG", "LC_ALL", "LC_CTYPE", "LC_COLLATE", "LC_MESSAGES", "LC_MONETARY",
                "LC_NUMERIC", "LC_TIME", "LC_ADDRESS", "LC_IDENTIFICATION", "LC_MEASUREMENT", "LC_NAME", "LC_PAPER", "LC_TELEPHONE")
            for (key in locales) inherited[key]?.takeIf {
                it.length <= 128 && Regex("[A-Za-z0-9_.@-]+").matches(it)
            }?.let { clean[key] = it }
            for (key in listOf("TMP", "TEMP", "TMPDIR")) {
                inherited.entries.firstOrNull { it.key.equals(key, ignoreCase = windows) }?.value
                    ?.takeIf { safe(it) && (if (windows) Regex("[A-Za-z]:[\\\\/].*").matches(it) else it.startsWith("/")) }
                    ?.let { clean[key] = it }
            }
            return clean
        }
    }
}
