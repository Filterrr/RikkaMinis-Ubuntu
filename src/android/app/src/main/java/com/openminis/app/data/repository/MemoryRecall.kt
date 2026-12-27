package com.openminis.app.data.repository

import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.PriorityQueue

/** Local, bounded retrieval. A result never crosses a timestamp boundary. */
internal object MemoryRecall {
    private const val MAX_LINE = 2048
    private const val MAX_CANDIDATES = 60
    private const val WINDOW = 5
    private const val TRUNCATED = "\n[Truncated search output.]"
    private val timestamp = Regex("^\\s*<!-- (\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}) -->\\s*$")
    private val token = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}_+.-]*")
    private val hanRun = Regex("\\p{IsHan}+")
    private val synonyms = listOf(
        setOf("构建", "编译", "打包", "build", "compile"),
        setOf("失败", "报错", "异常", "failed", "error"),
        setOf("复盘", "回顾", "review"),
        setOf("召回", "检索", "搜索", "recall", "search"),
        setOf("部署", "发布", "deploy", "release"),
    )
    private val byTerm = synonyms.flatMap { words -> words.map { it to words - it } }.toMap()
    private fun clean(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    private fun grams(value: String): Set<String> = hanRun.findAll(value)
        .flatMap { run -> run.value.windowed(2).asSequence() }.toSet()

    private data class Term(val text: String, val alternatives: Set<String>, val grams: Set<String>)
    private data class Line(val text: String, val clipped: Boolean)
    private data class Score(val tier: Int, val exact: Int, val direct: Int, val evidence: Int)
    private data class Hit(val file: String, val time: String, val row: Long, val lines: List<Line>, val score: Score) {
        val text = lines.joinToString("\n") { it.text }.trimEnd()
    }
    private val relevance = compareBy<Hit>({ it.score.tier }, { it.score.exact }, { it.score.direct }, { it.score.evidence })
        .thenBy { it.time }.thenBy { it.file }.thenBy { it.row }
    private fun score(window: List<Line>, terms: List<Term>): Score? {
        val body = clean(window.joinToString("\n") { it.text })
        var exact = 0
        var direct = 0
        var evidence = 0
        val usedGrams = mutableSetOf<String>()
        for (term in terms) {
            val plain = term.text in body
            if (plain || term.alternatives.any { it in body }) {
                if (plain) exact++
                direct++
            } else if (term.grams.size >= 2) {
                val matched = term.grams.filter { it in body && it !in usedGrams }
                if (matched.size >= 2 && matched.size * 3 >= term.grams.size * 2) {
                    usedGrams += matched
                    evidence++
                }
            }
        }
        return when {
            exact == terms.size -> Score(3, exact, direct, evidence)
            direct == terms.size -> Score(2, exact, direct, evidence)
            direct + evidence > 0 && (direct + evidence) * 2 >= terms.size -> Score(1, exact, direct, evidence)
            else -> null
        }
    }

    fun search(files: List<Pair<String, File>>, keywords: String, maxLines: Int, maxBytes: Int): String {
        val bytes = maxBytes.coerceIn(0, 30 * 1024)
        val lineBudget = maxLines.coerceIn(0, 60)
        val empty = "No matching memory entries."
        if (keywords.length > 256 || lineBudget == 0) return utf8Prefix(empty, bytes)
        val words = token.findAll(clean(keywords)).map { it.value.trimEnd('.') }.distinct().take(25).toList()
        if (words.size !in 1..24) return utf8Prefix(empty, bytes)
        val terms = words.map { Term(it, byTerm[it].orEmpty(), grams(it)) }
        val best = PriorityQueue(relevance)
        val seen = mutableMapOf<String, Hit>()
        var droppedTier = 0
        for ((name, file) in files) {
            try {
                scan(file, name, terms) { hit ->
                    val previous = seen[hit.text]
                    if (previous != null) {
                        if (relevance.compare(hit, previous) <= 0) return@scan
                        best.remove(previous)
                    }
                    if (best.size == MAX_CANDIDATES) {
                        val worst = best.peek()!!
                        if (relevance.compare(hit, worst) <= 0) {
                            droppedTier = maxOf(droppedTier, hit.score.tier)
                            return@scan
                        }
                        best.poll()
                        seen.remove(worst.text)
                        droppedTier = maxOf(droppedTier, worst.score.tier)
                    }
                    best += hit
                    seen[hit.text] = hit
                }
            } catch (_: java.io.IOException) { /* An unavailable log doesn't hide other results. */ }
        }
        val top = best.maxWithOrNull(relevance)?.score?.tier ?: return utf8Prefix(empty, bytes)
        val output = StringBuilder()
        var remaining = bytes - TRUNCATED.toByteArray().size
        var lines = 0
        var truncated = droppedTier >= top
        for (hit in best.filter { it.score.tier == top }.sortedWith(relevance.reversed())) {
            val body = hit.text.lines()
            if (lines == lineBudget || remaining <= 0) { truncated = true; break }
            val sliced = body.take(lineBudget - lines)
            val label = when (top) { 1 -> " — partial match"; 2 -> " — synonym match"; else -> "" }
            val chunk = (if (lines == 0) "" else "\n\n") + "[${hit.file}$label]\n" + sliced.joinToString("\n")
            val prefix = utf8Prefix(chunk, remaining)
            output.append(prefix)
            remaining -= prefix.toByteArray().size
            lines += sliced.size
            if (hit.lines.any { it.clipped }) truncated = true
            if (sliced.size < body.size || prefix != chunk) { truncated = true; break }
        }
        if (truncated) output.append(utf8Prefix(TRUNCATED, bytes - output.toString().toByteArray().size))
        return output.toString().trimStart('\n')
    }

    // Keep one best window per entry. Blocks for legacy text have overlapping bounded windows.
    private fun scan(file: File, name: String, terms: List<Term>, emit: (Hit) -> Unit) {
        var time = ""
        var row = 0L
        var entry: Hit? = null
        val window = ArrayDeque<Line>(WINDOW)
        fun flush() { entry?.let(emit); entry = null; window.clear() }
        fun accept(line: Line) {
            row++
            val stamp = if (!line.clipped) timestamp.matchEntire(line.text) else null
            if (stamp != null) { flush(); time = stamp.groupValues[1]; return }
            if (window.size >= WINDOW) window.removeFirst()
            window.addLast(line)
            val list = window.toList()
            val rank = score(list, terms)
            if (rank != null) {
                val hit = Hit(name, time, row, list, rank)
                val previous = entry
                // At equal relevance prefer the earliest complete context, so the entry heading survives.
                if (previous == null || previous.score != hit.score && relevance.compare(hit, previous) > 0 ||
                    previous.score == hit.score && hit.text.startsWith(previous.text) && hit.text.length > previous.text.length) {
                    entry = hit
                }
            }
            if (time.isEmpty() && row % WINDOW == 0L) {
                entry?.let(emit)
                entry = null
            }
        }
        file.reader(Charsets.UTF_8).buffered().use { input ->
            val buf = CharArray(4096)
            val line = StringBuilder(MAX_LINE)
            var cut = false
            var cr = false
            fun endLine() {
                if (line.lastOrNull()?.isHighSurrogate() == true) { line.setLength(line.length - 1); cut = true }
                accept(Line(line.toString(), cut))
                line.clear(); cut = false
            }
            while (true) {
                val count = input.read(buf)
                if (count < 0) break
                for (i in 0 until count) {
                    val c = buf[i]
                    if (c == '\n' && cr) { cr = false; continue }
                    cr = c == '\r'
                    when {
                        c == '\n' || cr -> endLine()
                        line.length < MAX_LINE -> line.append(c)
                        else -> cut = true
                    }
                }
            }
            if (line.isNotEmpty() || cut) endLine()
        }
        flush()
    }

    private fun utf8Prefix(text: String, bytes: Int): String {
        var end = 0
        var remaining = bytes
        while (end < text.length) {
            val cp = text.codePointAt(end)
            val size = when { cp <= 0x7f -> 1; cp <= 0x7ff -> 2; cp <= 0xffff -> 3; else -> 4 }
            if (remaining < size) break
            remaining -= size
            end += Character.charCount(cp)
        }
        return text.substring(0, end)
    }
}
