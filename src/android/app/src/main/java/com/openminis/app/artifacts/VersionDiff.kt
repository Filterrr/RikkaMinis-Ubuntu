package com.openminis.app.artifacts

/**
 * [P0-artifacts] 文本行级 diff —— 纯 JVM。
 *
 * 只服务"人看的变化"：短行数、有上限、不做 Myers 全量优化，超出上限
 * 就明确降级为"整体替换"，而不是悄悄截断。
 *
 * 二进制一律不走这里：大小/SHA 变化就够，内容 diff 没有意义还可能
 * 把几百 MB 读进内存。
 */
object VersionDiff {

    const val DEFAULT_MAX_LINES = 4_000
    const val DEFAULT_MAX_LINE_CHARS = 2_000
    const val MAX_DIFF_CELLS = 400_000

    enum class Op { EQUAL, ADD, DELETE }

    data class Line(val op: Op, val text: String, val oldLineNo: Int?, val newLineNo: Int?)

    data class Result(
        val lines: List<Line>,
        val added: Int,
        val deleted: Int,
        /** true = 超出预算，只给了"整体替换"。 */
        val truncated: Boolean,
        val note: String?,
        val binary: Boolean,
        val beforeSize: Long,
        val afterSize: Long,
        val beforeSha: String?,
        val afterSha: String?,
    ) {
        val hasChanges: Boolean get() = added > 0 || deleted > 0
    }

    data class TextShape(
        val bom: Boolean,
        val crlf: Boolean,
        val endsWithNewline: Boolean,
        val lines: List<String>,
    )

    /** 解析文本并记录 BOM/换行风格 —— 保存时必须原样还回去。 */
    fun parseText(bytes: ByteArray): TextShape? {
        if (!ArtifactPathPolicy.looksTextual(bytes, bytes.size)) return null
        var start = 0
        var bom = false
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            bom = true
            start = 3
        }
        val text = try {
            String(bytes, start, bytes.size - start, Charsets.UTF_8)
        } catch (e: Exception) {
            return null
        }
        val crlf = text.contains("\r\n")
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val endsWithNewline = normalized.endsWith("\n")
        val lines = if (normalized.isEmpty()) {
            emptyList()
        } else {
            normalized.removeSuffix("\n").split('\n')
        }
        return TextShape(bom, crlf, endsWithNewline, lines)
    }

    /** 把编辑后的行还原成字节：BOM + 换行风格 + 末尾换行，一个都不许丢。 */
    fun renderText(shape: TextShape, lines: List<String>): ByteArray {
        val newline = if (shape.crlf) "\r\n" else "\n"
        var body = lines.joinToString(newline)
        if (shape.endsWithNewline && lines.isNotEmpty()) body += newline
        val out = if (shape.bom) {
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body.toByteArray(Charsets.UTF_8)
        } else {
            body.toByteArray(Charsets.UTF_8)
        }
        return out
    }

    fun diff(
        before: ByteArray?,
        after: ByteArray?,
        beforeSha: String? = null,
        afterSha: String? = null,
        maxLines: Int = DEFAULT_MAX_LINES,
        maxLineChars: Int = DEFAULT_MAX_LINE_CHARS,
    ): Result {
        val beforeShape = before?.let { parseText(it) }
        val afterShape = after?.let { parseText(it) }
        if (before != null && beforeShape == null || after != null && afterShape == null) {
            // 二进制只比大小+哈希。两边都存在且哈希/大小不同就是有变化 ——
            // 不能因为"没法做行 diff"就报告"没变化"（那等于撒谎）。
            val changed = before == null || after == null ||
                (beforeSha != null && afterSha != null && !beforeSha.equals(afterSha, ignoreCase = true)) ||
                (beforeSha == null || afterSha == null) && !before.contentEquals(after)
            return Result(
                lines = emptyList(),
                added = if (before == null) 1 else if (changed) 1 else 0,
                deleted = if (after == null) 1 else if (changed) 1 else 0,
                truncated = false,
                note = "binary content: only size/hash compared",
                binary = true,
                beforeSize = before?.size?.toLong() ?: 0L,
                afterSize = after?.size?.toLong() ?: 0L,
                beforeSha = beforeSha,
                afterSha = afterSha,
            )
        }
        val oldLines = beforeShape?.lines ?: emptyList()
        val newLines = afterShape?.lines ?: emptyList()
        if (oldLines.size > maxLines || newLines.size > maxLines) {
            return Result(
                lines = emptyList(),
                added = newLines.size,
                deleted = oldLines.size,
                truncated = true,
                note = "file exceeds $maxLines lines; showing whole-file replacement",
                binary = false,
                beforeSize = before?.size?.toLong() ?: 0L,
                afterSize = after?.size?.toLong() ?: 0L,
                beforeSha = beforeSha,
                afterSha = afterSha,
            )
        }

        // [P2-artifact-diff] 比较必须用**完整**行：先 clip 再比会把
        // "前 2000 字相同、尾部不同"的两行判成 EQUAL，两版 SHA 不同却报告
        // "没有变化"。截短只用于展示。
        val clippedOld = oldLines
        val clippedNew = newLines
        val n = clippedOld.size
        val m = clippedNew.size
        if ((n + 1).toLong() * (m + 1).toLong() > MAX_DIFF_CELLS) {
            return Result(
                lines = emptyList(),
                added = m,
                deleted = n,
                truncated = true,
                note = "diff too large; showing whole-file replacement",
                binary = false,
                beforeSize = before?.size?.toLong() ?: 0L,
                afterSize = after?.size?.toLong() ?: 0L,
                beforeSha = beforeSha,
                afterSha = afterSha,
            )
        }

        // 经典 LCS 动态规划。行数上限 4000 时最坏 1600 万格，已经挡住；
        // 这里再受 MAX_DIFF_CELLS 限制。
        val lcs = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                lcs[i][j] = if (clippedOld[i] == clippedNew[j]) {
                    lcs[i + 1][j + 1] + 1
                } else {
                    maxOf(lcs[i + 1][j], lcs[i][j + 1])
                }
            }
        }
        val out = ArrayList<Line>(n + m)
        var i = 0
        var j = 0
        var added = 0
        var deleted = 0
        while (i < n && j < m) {
            when {
                clippedOld[i] == clippedNew[j] -> {
                    out += Line(Op.EQUAL, clip(clippedOld[i], maxLineChars), i + 1, j + 1)
                    i += 1
                    j += 1
                }
                lcs[i + 1][j] >= lcs[i][j + 1] -> {
                    out += Line(Op.DELETE, clip(clippedOld[i], maxLineChars), i + 1, null)
                    deleted += 1
                    i += 1
                }
                else -> {
                    out += Line(Op.ADD, clip(clippedNew[j], maxLineChars), null, j + 1)
                    added += 1
                    j += 1
                }
            }
        }
        while (i < n) {
            out += Line(Op.DELETE, clip(clippedOld[i], maxLineChars), i + 1, null)
            deleted += 1
            i += 1
        }
        while (j < m) {
            out += Line(Op.ADD, clip(clippedNew[j], maxLineChars), null, j + 1)
            added += 1
            j += 1
        }
        return Result(
            lines = out,
            added = added,
            deleted = deleted,
            truncated = false,
            note = null,
            binary = false,
            beforeSize = before?.size?.toLong() ?: 0L,
            afterSize = after?.size?.toLong() ?: 0L,
            beforeSha = beforeSha,
            afterSha = afterSha,
        )
    }

    private fun clip(line: String, maxChars: Int): String =
        if (line.length <= maxChars) line else line.substring(0, maxChars) + "…"
}
