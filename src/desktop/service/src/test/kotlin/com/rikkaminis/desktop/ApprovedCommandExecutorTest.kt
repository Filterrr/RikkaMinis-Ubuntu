package com.rikkaminis.desktop

import kotlinx.serialization.json.*
import org.junit.Assume.assumeFalse
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.*

class ApprovedCommandExecutorTest {
    private val executor = ApprovedCommandExecutor()
    private fun args(command: String, seconds: Int = 5) = buildJsonObject {
        put("command", command)
        put("timeoutSeconds", seconds)
    }
    private fun posix() = assumeFalse(System.getProperty("os.name").startsWith("Windows", true))
    private fun fixture(block: (Path) -> Unit) {
        val root = Files.createTempDirectory("approved-command-test-").toRealPath()
        try { block(root) } finally {
            Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
    }
    private fun run(root: Path, command: String, seconds: Int = 5): JsonObject =
        executor.execute(root.toString(), args(command, seconds)) { start -> start() }
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.flag(key: String) = getValue(key).jsonPrimitive.boolean

    @Test fun capturesStreamsExitCodeAndMetadata() = fixture { root ->
        posix()
        val result = run(root, "printf 'hello'; printf 'problem' >&2; exit 7")
        assertEquals("hello", result.text("stdout"))
        assertEquals("problem", result.text("stderr"))
        assertEquals(7, result.getValue("exitCode").jsonPrimitive.int)
        assertTrue(result.getValue("durationMs").jsonPrimitive.long >= 0)
        assertFalse(result.flag("timedOut"))
        assertFalse(result.flag("truncated"))
    }

    @Test fun capsEachStreamWhileDrainingBothToCompletion() = fixture { root ->
        posix()
        val result = run(root, "printf '%070000d' 0; printf '%070000d' 0 >&2", 10)
        assertEquals(ApprovedCommandExecutor.OUTPUT_LIMIT_BYTES, result.text("stdout").toByteArray().size)
        assertEquals(ApprovedCommandExecutor.OUTPUT_LIMIT_BYTES, result.text("stderr").toByteArray().size)
        assertTrue(result.flag("stdoutTruncated"))
        assertTrue(result.flag("stderrTruncated"))
        assertTrue(result.flag("truncated"))
        assertFalse(result.flag("timedOut"))
        assertEquals(0, result.getValue("exitCode").jsonPrimitive.int)
    }

    @Test fun exactOutputLimitIsNotTruncatedAndInvalidUtf8IsLabelled() = fixture { root ->
        posix()
        val exact = run(root, "printf '%065536d' 0")
        assertEquals(65536, exact.text("stdout").length)
        assertFalse(exact.flag("stdoutTruncated"))
        val invalid = run(root, "printf '\\377\\303('")
        assertTrue(invalid.text("stdout").contains('\uFFFD'))
        assertTrue(invalid.text("outputEncoding").contains("replacement"))
    }

    @Test fun startsInGivenDirectoryClosesStdinAndDoesNotModifyFiles() = fixture { root ->
        posix()
        val cwd = run(root, "pwd")
        assertEquals(root.toString(), cwd.text("stdout").trimEnd())
        val eof = run(root, "if IFS= read -r line; then printf unexpected; else printf eof; fi")
        assertEquals("eof", eof.text("stdout"))
        assertFalse(eof.flag("timedOut"))
        Files.list(root).use { assertEquals(0L, it.count()) }
    }

    @Test fun rebuildsMinimalEnvironmentRatherThanInheritingCredentialsOrStartupHooks() = fixture { root ->
        val supplied = mapOf("PATH" to "/untrusted/path", "HOME" to "/secret/home", "HOST_TOOL_SECRET_SENTINEL" to "secret",
            "AWS_SECRET_ACCESS_KEY" to "secret", "BASH_ENV" to "/startup", "LD_PRELOAD" to "/inject",
            "LANG" to "en_US.UTF-8", "LC_ALL" to "../unsafe", "LC_SECRET" to "secret", "TMPDIR" to "/tmp/approved-command-fixture")
        val environment = ApprovedCommandExecutor.safeEnvironment(supplied, windows = false)
        assertEquals(setOf("PATH", "LANG", "TMPDIR"), environment.keys)
        assertEquals("/usr/bin:/bin:/usr/sbin:/sbin", environment["PATH"])
        assertEquals("/tmp/approved-command-fixture", environment["TMPDIR"])
        posix()
        val result = run(root, "printf '%s|%s|%s' \"\${HOST_TOOL_SECRET_SENTINEL-unset}\" \"\${HOME-unset}\" \"\${PATH-unset}\"")
        assertEquals("unset|unset|/usr/bin:/bin:/usr/sbin:/sbin", result.text("stdout"))
    }

    @Test fun buildsExplicitWindowsShellEnvironmentWithoutUserPathOrComspec() {
        val environment = ApprovedCommandExecutor.safeEnvironment(mapOf("SystemRoot" to "D:\\Windows", "PATH" to "C:\\evil",
            "COMSPEC" to "C:\\evil.exe", "PATHEXT" to ".EVIL", "TEMP" to "D:\\Temp", "USERNAME" to "secret"), windows = true)
        assertEquals("D:\\Windows\\System32\\cmd.exe", environment["COMSPEC"])
        assertEquals("D:\\Windows", environment["WINDIR"])
        assertEquals(".COM;.EXE;.BAT;.CMD", environment["PATHEXT"])
        assertEquals("D:\\Temp", environment["TEMP"])
        assertFalse(environment.getValue("PATH").contains("evil"))
        assertFalse(environment.containsKey("USERNAME"))
    }

    @Test fun timesOutAndReturnsWithoutWaitingForLongRunningChild() = fixture { root ->
        posix()
        val spawned = AtomicReference<Process>()
        val before = System.nanoTime()
        val result = executor.execute(root.toString(), args("printf started; sleep 15", 1)) { start -> start().also(spawned::set) }
        assertTrue(result.flag("timedOut"))
        assertTrue(result.text("stdout").startsWith("started"))
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before) < 4000)
        assertTrue(spawned.get().waitFor(2, TimeUnit.SECONDS), "Root process must terminate after timeout")
    }

    @Test fun deadlineAlsoBoundsDescendantsHoldingOutputPipesAfterShellExits() = fixture { root ->
        posix()
        val before = System.nanoTime()
        val result = run(root, "sleep 3 & printf parent-exited; sleep 0.2", 1)
        assertEquals("parent-exited", result.text("stdout"))
        assertTrue(result.flag("timedOut"))
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before) < 2500,
            "Pipe draining must not wait for the orphan child to exit")
    }

    @Test fun interruptionCancelsProcessAndPropagatesInsteadOfReturningSuccessfulResult() = fixture { root ->
        posix()
        val registered = CountDownLatch(1)
        val spawned = AtomicReference<Process>()
        val failure = AtomicReference<Throwable>()
        val worker = thread(name = "approved-command-interrupt-test", isDaemon = true) {
            try {
                executor.execute(root.toString(), args("sleep 15", 30)) { start ->
                    start().also { spawned.set(it); registered.countDown() }
                }
                failure.set(AssertionError("Interrupted execution must not return a successful result"))
            } catch (error: Throwable) { failure.set(error) }
        }
        try {
            assertTrue(registered.await(3, TimeUnit.SECONDS))
            worker.interrupt()
            worker.join(3000)
            assertFalse(worker.isAlive)
            assertIs<InterruptedException>(failure.get())
            assertTrue(spawned.get().waitFor(2, TimeUnit.SECONDS))
        } finally { worker.interrupt(); spawned.get()?.let(executor::cancel) }
    }

    @Test fun failedRegistrationAfterSpawningStillCancelsTheCreatedProcess() = fixture { root ->
        posix()
        val spawned = AtomicReference<Process>()
        assertFailsWith<IllegalStateException> {
            executor.execute(root.toString(), args("sleep 15")) { start ->
                spawned.set(start())
                throw IllegalStateException("Synthetic registration failure")
            }
        }
        assertTrue(spawned.get().waitFor(2, TimeUnit.SECONDS))
    }

    @Test fun rejectedSubmissionNeverStartsAndRepeatedFactoryInvocationCannotStartTwice() = fixture { root ->
        posix()
        val submissions = AtomicInteger()
        assertFailsWith<IllegalStateException> {
            executor.execute(root.toString(), args("printf rejected")) {
                submissions.incrementAndGet()
                throw IllegalStateException("Synthetic approval rejection")
            }
        }
        assertEquals(1, submissions.get())
        val spawned = AtomicReference<Process>()
        assertFailsWith<IllegalStateException> {
            executor.execute(root.toString(), args("sleep 15")) { start ->
                spawned.set(start())
                start()
            }
        }
        assertTrue(spawned.get().waitFor(2, TimeUnit.SECONDS))
    }

    @Test fun validatesArgumentsBeforeSubmissionAndNeverSilentlyClampsTimeout() = fixture { root ->
        var submissions = 0
        val invalid = listOf(args("printf nope", 0), args("printf nope", 121), args("x".repeat(16385)),
            buildJsonObject { put("command", "printf nope"); put("timeoutSeconds", "5") },
            buildJsonObject { put("command", "printf nope"); put("timeoutSeconds", 5); put("extra", true) })
        for (arguments in invalid) {
            assertFails {
                executor.execute(root.toString(), arguments) { start -> submissions++; start() }
            }
        }
        assertEquals(0, submissions)
    }

    @Test fun replacementDecodingCannotExpandOutputBeyondByteLimit() = fixture { root ->
        posix()
        val result = run(root, "i=0; while [ \"\$i\" -lt 22000 ]; do printf '\\377'; i=\$((i+1)); done", 10)
        assertTrue(result.text("stdout").toByteArray(Charsets.UTF_8).size <= 65536)
        assertTrue(result.flag("stdoutTruncated"))
        assertFalse(result.flag("timedOut"))
    }

    @Test fun alreadyInterruptedExecutionNeverInvokesSubmission() = fixture { root ->
        var submitted = false
        Thread.currentThread().interrupt()
        try {
            assertFailsWith<InterruptedException> {
                executor.execute(root.toString(), args("printf nope")) { start -> submitted = true; start() }
            }
            assertFalse(submitted)
        } finally { Thread.interrupted() }
    }

    @Test fun cancellationDoesNotWaitForRootProcess() = fixture { root ->
        posix()
        val process = ProcessBuilder("/bin/sh", "-c", "sleep 15").directory(root.toFile()).start()
        try {
            val before = System.nanoTime()
            executor.cancel(process)
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before) < 1000)
            assertTrue(process.waitFor(2, TimeUnit.SECONDS))
        } finally { process.destroyForcibly() }
    }
}
