package com.openminis.app.ui.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** UI-thread-only coalescing of expensive draft/menu effects, NEVER the owner text.
 * The editor publishes text + approval revision synchronously before calling submit.
 * External rewrites cancel this slot; even a late cancelled/ABA task cannot replay it.
 */
internal class ComposerInputEffects(
    private val scope: CoroutineScope,
    private val currentText: () -> String,
    private val apply: (String, Int) -> Unit,
    private val awaitQuiet: suspend () -> Unit = { delay(150) },
) {
    private class Edit(val text: String, var caret: Int)
    private var pending: Edit? = null
    private var job: Job? = null

    fun submit(text: String, caret: Int, debounce: Boolean) {
        cancel()
        val edit = Edit(text, caret.coerceIn(0, text.length))
        pending = edit
        if (debounce) {
            job = scope.launch {
                awaitQuiet()
                drain(edit)
            }
        } else drain(edit)
    }

    /** Selection changes keep the same pending edit/deadline, without disk writes. */
    fun updateCaret(text: String, caret: Int): Boolean {
        val edit = pending ?: return false
        if (edit.text != text || currentText() != text) return false
        edit.caret = caret.coerceIn(0, text.length)
        return true
    }

    /** Sending must observe the latest visible draft and settle its effects once. */
    fun flush() {
        val edit = pending ?: return
        job?.cancel()
        job = null
        drain(edit)
    }

    /** setInputText owns external replacement/clear; no old draft may win later. */
    fun cancel() {
        pending = null
        job?.cancel()
        job = null
    }

    private fun drain(edit: Edit) {
        if (pending !== edit) return
        pending = null
        job = null
        if (currentText() == edit.text) apply(edit.text, edit.caret)
    }
}
