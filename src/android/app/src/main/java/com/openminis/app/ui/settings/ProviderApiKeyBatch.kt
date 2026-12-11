package com.openminis.app.ui.settings

/** Split pasted API keys into clean, non-empty lines, preserving order. */
internal fun parseApiKeyBatch(input: String): List<String> = input
    .lineSequence()
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .toList()
