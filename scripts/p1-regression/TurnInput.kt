package com.openminis.app.conversation

// TaskFocus's input shape only. TurnIntent.kt depends on the full chat model,
// which is outside this harness; project deletion uses the real ProjectReplies.
internal data class TurnInput(val text: String, val hasAttachments: Boolean = false)
