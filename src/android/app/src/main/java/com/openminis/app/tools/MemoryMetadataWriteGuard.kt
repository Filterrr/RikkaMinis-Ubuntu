package com.openminis.app.tools

import java.io.File

/** App-owned lifecycle authority is not model-editable, even through a canonical alias. */
object MemoryMetadataWriteGuard {
    fun requireWritable(vararg paths: String) {
        require(paths.none { File(it.replace('\\', '/')).name == ".memory-lifecycle.json" }) {
            "Lifecycle metadata cannot be written by model file tools; use manual memory management or backup restore"
        }
    }
}
