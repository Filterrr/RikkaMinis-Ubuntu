package com.openminis.app.ui.subagent

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One instance per run ID on the current navigation owner. */
internal class SubagentRunExportViewModel(application: Application) : AndroidViewModel(application) {
    private val operation = SubagentDocumentOperation<Unit>(viewModelScope)
    val state = operation.state
    fun consume(id: Long) = operation.consume(id)

    fun write(uri: Uri, text: String) {
        operation.start {
            withContext(Dispatchers.IO) {
                val stream = getApplication<Application>().contentResolver.openOutputStream(uri, "wt")
                    ?: throw java.io.IOException("No document stream")
                stream.bufferedWriter(Charsets.UTF_8).use { it.write(text) }
            }
        }
    }
}
