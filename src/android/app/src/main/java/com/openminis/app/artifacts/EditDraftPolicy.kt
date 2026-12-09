package com.openminis.app.artifacts

import java.io.File

/**
 * [P0-artifacts] 编辑画布的草稿层 —— 纯 JVM。
 *
 * 草稿 = `base_sha256 + 编辑后的文本`。保存时必须验证 base 仍然是磁盘上的
 * 当前内容；否则就是"拿旧底稿覆盖别人刚写的新内容"。这条规则在
 * [canSave] 里钉死，不允许调用方跳过。
 */
object EditDraftPolicy {

    /** 草稿状态。 */
    data class Draft(
        val relPath: String,
        val baseSha256: String,
        val text: String,
        val shape: VersionDiff.TextShape,
    )

    sealed interface SaveVerdict {
        data class Ready(val bytes: ByteArray) : SaveVerdict
        /** 磁盘内容已变：拒绝保存，要求用户重新加载。 */
        data class StaleBase(val actualSha256: String?) : SaveVerdict
        /** 文本超限/Hash 非法/路径非法。 */
        data class Rejected(val reason: String) : SaveVerdict
    }

    const val MAX_DRAFT_CHARS = 4L * 1024L * 1024L

    fun create(relPath: String, baseSha256: String, bytes: ByteArray): Draft? {
        if (!SelectiveRollback.isSha256(baseSha256)) return null
        if (bytes.size.toLong() > ArtifactPathPolicy.MAX_EDITABLE_TEXT_BYTES) return null
        val shape = VersionDiff.parseText(bytes) ?: return null
        return Draft(relPath, baseSha256, shape.lines.joinToString("\n"), shape)
    }

    /**
     * 检查保存条件；通过时返回**要写盘的字节**（已还原 BOM/CRLF）。
     * `currentSha` 是调用方从磁盘刚读的哈希，null = 文件已不存在。
     */
    fun canSave(draft: Draft, currentSha: String?): SaveVerdict {
        if (draft.text.length.toLong() > MAX_DRAFT_CHARS) {
            return SaveVerdict.Rejected("draft text exceeds $MAX_DRAFT_CHARS chars")
        }
        if (currentSha == null) {
            return SaveVerdict.StaleBase(null)
        }
        if (!currentSha.equals(draft.baseSha256, ignoreCase = true)) {
            return SaveVerdict.StaleBase(currentSha)
        }
        val lines = draft.text.split('\n')
        val bytes = VersionDiff.renderText(draft.shape, lines)
        if (bytes.size.toLong() > ArtifactPathPolicy.MAX_EDITABLE_TEXT_BYTES) {
            return SaveVerdict.Rejected("rendered content exceeds 512KB text limit")
        }
        return SaveVerdict.Ready(bytes)
    }

    /** 局部修改的候选边界检查：选中范围必须在原文里，且不越界。 */
    fun selectionRange(text: String, start: Int, end: Int): IntRange? {
        if (start < 0 || end < start || end > text.length) return null
        if (start == end) return null
        return start until end
    }

    /**
     * 把模型返回的"候选片段"应用到选中范围。只替换选中区间，**绝不**
     * 整文件重写 —— 模型的返回可能顺手带上上下文，整段替换会把没让改的
     * 部分也改掉。
     */
    fun applySelection(text: String, start: Int, end: Int, replacement: String): String? {
        selectionRange(text, start, end) ?: return null
        return text.substring(0, start) + replacement + text.substring(end)
    }
}
