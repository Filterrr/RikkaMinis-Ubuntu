package com.openminis.app.ui.settings

/**
 * Split pasted API keys into clean lines, preserving the user's order but
 * dropping duplicates. A repeated key would just sit in the rotation list and
 * be retried as if it were a second account, so it is removed before saving.
 */
internal fun parseApiKeyBatch(input: String): List<String> = input
    .lineSequence()
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .distinct()
    .toList()