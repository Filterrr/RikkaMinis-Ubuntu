package com.openminis.app.data

import kotlin.math.max

/**
 * 脚本感知的 token 估算器（纯 JVM，无 Android 依赖，可单测）。
 *
 * 为什么需要它：仓库里曾有 **三套** 独立估算口径——`ContextCompactor` 用
 * chars/4、`SubagentHistoryBudget` 用 chars/3.5、`ChatViewModel.estimateContextTokens`
 * 又一次 chars/3.5。三套都默认「4 个字符 ≈ 1 token」，这对英文成立，对中文是
 * **灾难性低估**：cl100k 一族对常用汉字普遍 1~2 token/字，按 4 字符 1 token 算，
 * 一段 4000 字的中文对话会被估成 1000 token，实际可能 5000+。后果不是数字难看，
 * 而是：压缩决策误判「尾部还小，先不压」→ 一路撞到 provider 的硬上限才被动
 * 拆请求，长会话直接断流。
 *
 * 设计取舍：
 *  - **只修 CJK，不动 ASCII**。ASCII 仍按各调用方原有的密度（3.5 或 4）计算，
 *    这样既有单测（大量 chars/N 断言）全部保持原语义，改动面收敛到「叠加
 *    中文权重」这一件事上。估算器不值得为了统一而重写所有阈值。
 *  - **宁可高估**。宁可在 80% 时压一次，也不要在 105% 时炸一次。
 *  - **按 code point 迭代**。emoji / 扩展区汉字是代理对，按 Char 数会把一个
 *    字符算成两个。
 */
object TokenEstimator {

    /**
     * 每个 CJK code point 折算的 token 数。
     *
     * cl100k / o200k 对常用汉字多在 1.0~1.7 token/字之间（生僻字更贵）。
     * 取 1.5 是保守值：高估的代价只是提前压缩，低估的代价是爆窗断流。
     */
    const val CJK_TOKENS_PER_CHAR = 1.5

    /** 文本的字符构成计数。让调用方能在自己的循环里累加，避免多次遍历。 */
    data class Counts(
        /** 非 CJK 的 UTF-16 单元数（ASCII 与拉丁扩展都按原密度折算）。 */
        val asciiUnits: Int = 0,
        /** CJK code point 数（已按代理对归并）。 */
        val cjkCodePoints: Int = 0,
    ) {
        operator fun plus(other: Counts): Counts = Counts(
            asciiUnits = asciiUnits + other.asciiUnits,
            cjkCodePoints = cjkCodePoints + other.cjkCodePoints,
        )
    }

    /**
     * 估算一段文本的 token 数。
     *
     * @param asciiCharsPerToken 调用方原有的非 CJK 密度（主链路 3.5，压缩决策 4）。
     *   保留这个参数是为了不改动既有阈值与既有单测语义。
     */
    fun estimate(text: String, asciiCharsPerToken: Double = DEFAULT_ASCII_CHARS_PER_TOKEN): Int {
        if (text.isEmpty()) return 0
        return fromCounts(count(text), asciiCharsPerToken)
    }

    /** 把预先统计好的 [Counts] 折算成 token。 */
    fun fromCounts(counts: Counts, asciiCharsPerToken: Double = DEFAULT_ASCII_CHARS_PER_TOKEN): Int {
        if (asciiCharsPerToken <= 0.0) return 0
        val asciiTokens = counts.asciiUnits / asciiCharsPerToken
        val cjkTokens = counts.cjkCodePoints * CJK_TOKENS_PER_CHAR
        val total = asciiTokens + cjkTokens
        // 非空文本至少算 1 token，避免「一堆短消息加起来是 0」把估算抹平。
        return if (total <= 0.0) 0 else max(1, kotlin.math.ceil(total).toInt())
    }

    /** 统计一段文本的 CJK / 非 CJK 构成。 */
    fun count(text: String): Counts {
        var ascii = 0
        var cjk = 0
        var i = 0
        val len = text.length
        while (i < len) {
            val cp = text.codePointAt(i)
            if (isCjk(cp)) cjk++ else ascii++
            i += Character.charCount(cp)
        }
        return Counts(asciiUnits = ascii, cjkCodePoints = cjk)
    }

    /**
     * 是否按 CJK 密度计费。覆盖：CJK 标点、假名、注音、谚文、汉字（含扩展
     * A/B+）、兼容汉字、全角形式。这些区段在西文 tokenizer 里基本都是
     * 「一字一 token 起步」，按 ASCII 密度算必然低估。
     */
    fun isCjk(codePoint: Int): Boolean = when (codePoint) {
        in 0x2E80..0x2EFF -> true   // CJK 部首补充
        in 0x2F00..0x2FDF -> true   // 康熙部首
        in 0x3000..0x303F -> true   // CJK 符号和标点（含全角空格、。、「」）
        in 0x3040..0x30FF -> true   // 平假名 / 片假名
        in 0x3100..0x312F -> true   // 注音符号
        in 0x3130..0x318F -> true   // 谚文兼容字母
        in 0x31C0..0x31EF -> true   // CJK 笔画
        in 0x3200..0x33FF -> true   // 带圈 CJK、CJK 兼容
        in 0x3400..0x4DBF -> true   // 汉字扩展 A
        in 0x4E00..0x9FFF -> true   // 汉字基本区
        in 0xA960..0xA97F -> true   // 谚文扩展 A
        in 0xAC00..0xD7AF -> true   // 谚文音节
        in 0xF900..0xFAFF -> true   // CJK 兼容汉字
        in 0xFE10..0xFE1F -> true   // 竖排标点
        in 0xFE30..0xFE4F -> true   // CJK 兼容形式
        in 0xFF00..0xFFEF -> true   // 全角 ASCII / 全角标点
        in 0x20000..0x2FA1F -> true // 汉字扩展 B~F、兼容补充
        in 0x30000..0x3134F -> true // 汉字扩展 G~H
        else -> false
    }

    /** 默认非 CJK 密度：主链路与子 agent 都是 3.5 字符/token。 */
    const val DEFAULT_ASCII_CHARS_PER_TOKEN = 3.5

    /**
     * 兼容路径：纯 ASCII 文本沿用调用方原来的整数截断语义（`chars / N`，
     * 向下取整），只有出现 CJK 时才切到加权版本。
     *
     * 为什么需要这条：仓库里围绕 chars/N 写了一批精确断言的单测
     * （例如 `"abc"` → 0、`"abcd"` → 1）。统一估算器如果在纯英文场景下
     * 改成向上取整，这些断言会集体变红，而它们测的是既有行为、不是本次
     * 要改的东西。把「修 CJK 低估」和「改 ASCII 舍入」拆开，改动才可审计。
     */
    fun estimateCompat(text: String, asciiCharsPerToken: Double = DEFAULT_ASCII_CHARS_PER_TOKEN): Int {
        val counts = count(text)
        if (counts.cjkCodePoints == 0) {
            if (asciiCharsPerToken <= 0.0) return 0
            return (counts.asciiUnits / asciiCharsPerToken).toInt()
        }
        return fromCounts(counts, asciiCharsPerToken)
    }

    /** [estimateCompat] 的累加版：先跨消息统计构成，最后只折算一次。 */
    fun fromCountsCompat(
        counts: Counts,
        asciiCharsPerToken: Double = DEFAULT_ASCII_CHARS_PER_TOKEN,
    ): Int {
        if (counts.cjkCodePoints == 0) {
            if (asciiCharsPerToken <= 0.0) return 0
            return (counts.asciiUnits / asciiCharsPerToken).toInt()
        }
        return fromCounts(counts, asciiCharsPerToken)
    }
}
