package com.openminis.app.tools

import org.json.JSONObject

/** Parse the optional single-file precondition, not apply_patch's explicit per-file hashes. */
object FileHashArgument {
    const val DESCRIPTION = "Optional 64-character SHA-256 hex digest from file_read of the complete original bytes. " +
        "Omit for new files or when no hash check is intended; null or blank means omitted. " +
        "A non-empty digest must match an existing file or the operation is rejected."

    fun parseOptional(args: JSONObject): String? {
        // has() is true for JSON null; optString() can hide wrong-typed preconditions.
        if (args.isNull("expected_hash")) return null
        val value = args.get("expected_hash")
        require(value is String) {
            "expected_hash must be a SHA-256 hex digest string, or omitted/null/blank; nothing written"
        }
        return value.trim().takeIf { it.isNotEmpty() }
    }
}
