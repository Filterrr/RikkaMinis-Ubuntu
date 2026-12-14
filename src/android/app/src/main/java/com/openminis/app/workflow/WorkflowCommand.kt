package com.openminis.app.workflow

import java.io.File
import java.util.concurrent.TimeUnit

/** Never run a template as a command. A rule selects one fixed read-only utility;
 * only a private snapshot of the registered bytes is passed to that utility. */
internal object WorkflowCommand {
    const val TIMEOUT_SECONDS = 3L
    enum class Preset(val spec: String, val argv: List<String>) {
        NONEMPTY("nonempty", listOf("test", "-s")),
        GZIP("gzip_valid", listOf("gzip", "-t"));

        companion object {
            fun find(spec: String): Preset? = entries.firstOrNull { it.spec == spec }
        }
    }

    fun approvedRunner(cache: File): AcceptanceEngine.CommandRunner = AcceptanceEngine.CommandRunner { spec, bytes ->
        val preset = Preset.find(spec) ?: return@CommandRunner null
        if (bytes.size > MAX_BYTES) return@CommandRunner null
        val snapshot = File.createTempFile("workflow-", ".bin", cache)
        try {
            snapshot.writeBytes(bytes)
            // The executable and argv are constants; no shell, workspace path, environment or stdin.
            val process = ProcessBuilder(listOf("/system/bin/toybox") + preset.argv + snapshot.absolutePath)
                .directory(cache)
                .apply { environment().clear() }
                .redirectInput(File("/dev/null"))
                .redirectOutput(File("/dev/null"))
                .redirectError(File("/dev/null"))
                .start()
            try {
                if (process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) process.exitValue() else null
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } finally {
            snapshot.delete()
        }
    }

    const val MAX_BYTES = 1_048_576
}
