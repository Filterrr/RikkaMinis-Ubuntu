package com.openminis.app.sandbox

import android.content.Context
import java.io.File

object PRootKernel {
    lateinit var root: File
    fun resolveSessionHostPath(sessionId: String, path: String, context: Context): File? {
        require(sessionId.isNotBlank())
        val base = File(root, sessionId).canonicalFile
        val target = File(base, path.removePrefix("/")).canonicalFile
        require(target.toPath().startsWith(base.toPath())) { "Test path escaped root: $path" }
        return target
    }
}
object ExecutionCoordinator {
    data class Result(val output: String, val exitCode: Int)
    suspend fun execute(sessionId: String, command: String, timeout: Long,
                        lineCallback: (String) -> Unit): Result =
        error("Unexpected shell execution in offline regression: $command")
}
