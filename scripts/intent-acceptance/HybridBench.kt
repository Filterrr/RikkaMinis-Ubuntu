package com.openminis.app.data.repository

import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import org.json.JSONObject
import org.json.JSONArray

// One synthetic daily log with independently shuffled entries. No labels given to production code.
fun main(args: Array<String>) {
    val root = Files.createTempDirectory("recall-bench-").toFile()
    val date = "2026-05-16"
    val log = File(root, "$date.md")
    val rows = File(args[0]).readLines().map { JSONObject(it) }
    val user = rows.map { it.getString("user") }
    val facts = rows.flatMap { row -> (0..3).map { row.getJSONArray("facts").getString(it) } }
    val pool = facts.shuffled(Random(args[1].toInt()))
    check(pool.size == pool.toSet().size)
    log.writeText(buildString {
        for ((i, fact) in pool.withIndex()) {
            check('\n' !in fact && !fact.startsWith('['))
            val stamp = "12:" + (i / 60).toString().padStart(2, '0') + ":" + (i % 60).toString().padStart(2, '0')
            append("<!-- $date $stamp -->\n$fact\n")
        }
    })
    check(log.length() <= 80 * 1024L)
    val files = listOf(log.name to log)
    val begin = System.nanoTime()
    val dense = args.getOrNull(2)?.let { dir -> LocalBge.load { File(dir, it).inputStream() } }
    val cost = System.nanoTime() - begin
    try {
        for ((i, q) in user.withIndex()) {
            val details = JSONArray()
            val scorer = dense?.let { model -> RecallSimilarity { query, candidates ->
                val result = model.scores(query, candidates)
                candidates.forEachIndexed { j, fact -> details.put(JSONObject().put("text", fact).put("score",result[j].toDouble())) }
                result
            } }
            val start = System.nanoTime()
            val matched = MemoryRecall.task(files, q, similarity = scorer).orEmpty()
            val elapsed = System.nanoTime() - start
            check(matched.toByteArray().size <= 4096)
            println(JSONObject().put("pair",i+1).put("user",q).put("recall",matched).put("ns",elapsed).put("scores", details).put("loadNs",cost))
        }
    } finally { dense?.close(); check(root.deleteRecursively()) }
}
