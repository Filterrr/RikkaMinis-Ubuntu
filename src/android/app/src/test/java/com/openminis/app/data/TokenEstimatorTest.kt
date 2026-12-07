package com.openminis.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [T-cjk-token-estimate] 中文 token 估算的统一口径。
 *
 * 背景：旧实现是 `chars / 4`（压缩器）和 `chars / 3.5`（子 agent），对中文
 * 低估 2.5~4 倍。长中文会话里「尾部还小、先不压缩」的判断会一直误判，
 * 最后撞 provider 硬上限才被动处理。本测试锁住三件事：
 *
 *  1. CJK 按字计费，不再被当成 4 字符 1 token；
 *  2. 纯 ASCII 的旧舍入语义不变（既有单测依赖它）；
 *  3. 混合文本两者都算对。
 */
class TokenEstimatorTest {

    // ── 字符分类 ──────────────────────────────────────────────────────────

    @Test
    fun `ASCII only text counts no CJK`() {
        val c = TokenEstimator.count("hello world")
        assertEquals(11, c.asciiUnits)
        assertEquals(0, c.cjkCodePoints)
    }

    @Test
    fun `Chinese text counts as CJK code points`() {
        val c = TokenEstimator.count("老子今天不想写代码")
        assertEquals(9, c.cjkCodePoints)
        assertEquals(0, c.asciiUnits)
    }

    @Test
    fun `full-width punctuation is not billed as English`() {
        // 「，」「。」在 cl100k 里各占一个 token，不能按 ASCII 密度折算。
        val c = TokenEstimator.count("，。！？")
        assertEquals(4, c.cjkCodePoints)
        assertEquals(0, c.asciiUnits)
    }

    @Test
    fun `mixed text splits into both buckets`() {
        val c = TokenEstimator.count("fix 这个 bug")
        // "fix " + " bug" = 8 个 ASCII 单元；"这个" = 2 个汉字
        assertEquals(8, c.asciiUnits)
        assertEquals(2, c.cjkCodePoints)
    }

    // ── 估算 ──────────────────────────────────────────────────────────────

    @Test
    fun `Chinese is priced per character not per four characters`() {
        val text = "这是一段足够长的中文用来验证估算不会低估"
        val tokens = TokenEstimator.estimate(text)
        // 20 个汉字 → 至少 20 token；旧口径只会给 5，低估 4 倍。
        assertTrue("expected >= 20 tokens, got $tokens", tokens >= 20)
        // 也不该离谱到 2 倍以上。
        assertTrue("expected <= 40 tokens, got $tokens", tokens <= 40)
    }

    @Test
    fun `ASCII estimate keeps the legacy floor semantics`() {
        // 这三个正是 ContextCompactor 既有单测里的断言值。
        assertEquals(0, TokenEstimator.estimateCompat("abc", 4.0))
        assertEquals(1, TokenEstimator.estimateCompat("abcd", 4.0))
        assertEquals(10, TokenEstimator.estimateCompat("a".repeat(40), 4.0))
    }

    @Test
    fun `ASCII estimate keeps 3_5 density for the subagent budget`() {
        // SubagentHistoryBudget 用 3.5：3500 字符 → 1000 token。
        assertEquals(1000, TokenEstimator.estimateCompat("a".repeat(3500), 3.5))
    }

    @Test
    fun `mixed text is priced higher than the pure ASCII density would suggest`() {
        val asciiOnly = "a".repeat(100)
        val mixed = "a".repeat(50) + "中".repeat(50)
        val asciiTokens = TokenEstimator.estimate(asciiOnly)
        val mixedTokens = TokenEstimator.estimate(mixed)
        assertTrue(
            "mixed ($mixedTokens) must exceed ascii-only ($asciiTokens) for the same char count",
            mixedTokens > asciiTokens,
        )
    }

    @Test
    fun `empty text is zero`() {
        assertEquals(0, TokenEstimator.estimate(""))
        assertEquals(0, TokenEstimator.fromCounts(TokenEstimator.Counts()))
    }

    @Test
    fun `counts accumulate across parts`() {
        var c = TokenEstimator.Counts()
        c += TokenEstimator.count("abc")
        c += TokenEstimator.count("中文")
        assertEquals(3, c.asciiUnits)
        assertEquals(2, c.cjkCodePoints)
    }

    @Test
    fun `surrogate pair CJK counts once not twice`() {
        // 𠀀 U+20000（汉字扩展 B）是代理对，按 Char 数会算两个字符。
        val c = TokenEstimator.count("\uD840\uDC00")
        assertEquals(1, c.cjkCodePoints)
        assertEquals(0, c.asciiUnits)
    }

    @Test
    fun `compat path switches to weighted mode when CJK appears`() {
        // 纯 ASCII 与旧语义一致；掺了中文之后必须显著变大。
        val ascii = TokenEstimator.estimateCompat("a".repeat(40), 4.0)
        val mixed = TokenEstimator.estimateCompat("a".repeat(20) + "中".repeat(20), 4.0)
        assertEquals(10, ascii)
        assertTrue("mixed ($mixed) must exceed ascii ($ascii)", mixed > ascii)
    }
}
