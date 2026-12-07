package com.openminis.app.ui.subagent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A retained operation's result is state, not a lossy event sent to the old composition. */
internal class SubagentDocumentOperation<T>(private val scope: CoroutineScope) {
    sealed interface Outcome<out T> {
        data class Success<T>(val value: T) : Outcome<T>
        data class Failure(val error: Exception) : Outcome<Nothing>
        data object Cancelled : Outcome<Nothing>
    }
    data class Completion<T>(val id: Long, val outcome: Outcome<T>)
    data class State<T>(val busy: Boolean = false, val completion: Completion<T>? = null)

    private val mutableState = MutableStateFlow(State<T>())
    val state: StateFlow<State<T>> = mutableState.asStateFlow()
    private var sequence = 0L

    /** One request at a time, including an unconsumed result. Call from the UI thread. */
    fun start(block: suspend () -> T): Job? {
        if (mutableState.value.busy || mutableState.value.completion != null) return null
        val id = ++sequence
        mutableState.value = State(busy = true)
        return scope.launch {
            val outcome = try {
                Outcome.Success(block())
            } catch (cancelled: CancellationException) {
                // Cancellation is never reported as a successful write.
                mutableState.value = State(completion = Completion(id, Outcome.Cancelled))
                throw cancelled
            } catch (error: Exception) {
                Outcome.Failure(error)
            }
            mutableState.value = State(completion = Completion(id, outcome))
        }
    }

    /** An old/recomposed collector cannot accidentally consume a newer completion. */
    fun consume(id: Long) {
        if (mutableState.value.completion?.id == id) mutableState.value = State()
    }
}
