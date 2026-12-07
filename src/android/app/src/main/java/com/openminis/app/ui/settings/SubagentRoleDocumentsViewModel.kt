package com.openminis.app.ui.settings

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.openminis.app.data.model.SubAgentDefinition
import com.openminis.app.tools.SubagentRoleTransfer
import com.openminis.app.ui.subagent.SubagentDocumentOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** Navigation-owner scoped. Uses only the Application, never the picker Activity. */
internal class SubagentRoleDocumentsViewModel(application: Application) : AndroidViewModel(application) {
    sealed interface Result {
        data object Exported : Result
        data class Imported(val result: SubagentRoleTransfer.ImportResult) : Result
    }

    private val operation = SubagentDocumentOperation<Result>(viewModelScope)
    val state = operation.state
    fun consume(id: Long) = operation.consume(id)

    fun exportRole(uri: Uri, payload: String) {
        operation.start {
            withContext(Dispatchers.IO) {
                val encoded = SubagentRoleTransfer.encode(Json.decodeFromString<SubAgentDefinition>(payload))
                getApplication<Application>().contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(encoded.toByteArray(Charsets.UTF_8))
                } ?: throw java.io.IOException("No output stream")
                Result.Exported
            }
        }
    }

    fun importRole(uri: Uri, definitions: List<SubAgentDefinition>, modelGroupIds: Set<String>) {
        // Definitions contain mutable properties: copy both each record and its tool lists BEFORE IO.
        // Do not capture Compose State or consult a changing roster from a worker thread.
        val existing = definitions.map {
            it.copy(allowedTools = it.allowedTools?.toList(), disallowedTools = it.disallowedTools.toList())
        }
        val availableModelGroupIds = modelGroupIds.toSet()
        operation.start {
            withContext(Dispatchers.IO) {
                val bytes = getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (output.size() <= SubagentRoleTransfer.MAX_BYTES) {
                        val count = input.read(buffer, 0, minOf(buffer.size, SubagentRoleTransfer.MAX_BYTES + 1 - output.size()))
                        if (count < 0) break
                        if (count == 0) {
                            val byte = input.read()
                            if (byte < 0) break
                            output.write(byte)
                        } else {
                            output.write(buffer, 0, count)
                        }
                    }
                    output.toByteArray()
                } ?: throw java.io.IOException("No input stream")
                if (bytes.size > SubagentRoleTransfer.MAX_BYTES) {
                    throw SubagentRoleTransfer.TransferException(SubagentRoleTransfer.Failure.TOO_LARGE)
                }
                val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                Result.Imported(SubagentRoleTransfer.decode(text, existing, availableModelGroupIds))
            }
        }
    }
}
