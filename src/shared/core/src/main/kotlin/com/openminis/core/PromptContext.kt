package com.openminis.core

/** Ordered prompt fragments. Only null is absent; text and prefixes are never normalized. */
object PromptContext {
    data class Fragment(
        val text: String?,
        val memory: Boolean = false,
        val prefix: String = "\n\n",
    )

    fun append(base: String, memoryOn: Boolean, fragments: List<Fragment>): String = buildString {
        append(base)
        for (fragment in fragments) {
            if (fragment.text != null && (memoryOn || !fragment.memory)) {
                append(fragment.prefix)
                append(fragment.text)
            }
        }
    }
}
