package com.openminis.app.tools

import android.content.Context

// Unused external executors fail closed: never pretend filesystem work ran.
private fun unexpected(name: String): ToolExecutionResult = error("Unexpected $name invocation")
object FileReadTool { const val NAME = "file_read"; fun execute(args: String, session: String, context: Context) = unexpected(NAME) }
object ReadImageTool { const val NAME = "read_image"; fun execute(args: String, session: String, context: Context) = unexpected(NAME) }
object FileWriteTool { const val NAME = "file_write"; fun execute(args: String, session: String, context: Context) = unexpected(NAME) }
object FileEditTool { const val NAME = "file_edit"; fun execute(args: String, session: String, context: Context) = unexpected(NAME) }
object ApplyPatchTool { const val NAME = "apply_patch"; fun execute(args: String, session: String, context: Context) = unexpected(NAME) }
