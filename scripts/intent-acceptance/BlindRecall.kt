package com.openminis.app.conversation

import com.openminis.app.data.repository.MemoryRecall
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject

/** Feed ONLY the question and the rotated facts to production code. Labels are read afterwards. */
fun main(args: Array<String>) {
    val root = Files.createTempDirectory("memory-blind-").toFile()
    try {
        val date = "2026-05-16"
        val log = File(root, "$date.md")
        val rows = File(args.single()).readLines()
        for ((i, line) in rows.withIndex()) {
            val input = JSONObject(line)
            val facts = input.getJSONArray("facts")
            val user = input.getString("user")
            val order = listOf(0, 3, 1, 2)
            val variants = (0..3).map { shift ->
                log.writeText(buildString {
                    for (j in order.indices) {
                        val fact = facts.getString(order[(j + i / 4 + shift) % 4])
                        append("<!-- $date ${10 + j}:00:00 -->\n$fact\n")
                    }
                })
                MemoryRecall.task(listOf(log.name to log), user).orEmpty()
            }
            val values = input.getJSONArray("values")
            val selections = variants.map { text -> (0..3).filter { values.getString(it) in text.substringAfter("permission):\n", "") } }
            check(variants.all { it.toByteArray().size <= 4096 })
            val output = JSONObject().put("pair", i + 1).put("user", user).put("type", input.getString("type"))
                .put("recall", variants.first()).put("a", values.getString(0)).put("b", values.getString(1))
                .put("noise", JSONArray().put(values.getString(2)).put(values.getString(3)))
                .put("orderStable", selections.distinct().size == 1)
            println(output)
        }
    } finally { check(root.deleteRecursively()) }
}
