package com.openminis.app.tools

/** One step in an assistant's multi-question wizard. */
data class AskUserStep(
    val question: String,
    val options: List<String> = emptyList(),
    val allowFreeText: Boolean = options.isEmpty(),
) {
    init {
        require(question.isNotBlank()) { "Question cannot be blank" }
        require(options.distinct().size == options.size) { "Choice labels must be unique" }
        require(options.isNotEmpty() || allowFreeText) { "A step needs choices or free text" }
    }
}

