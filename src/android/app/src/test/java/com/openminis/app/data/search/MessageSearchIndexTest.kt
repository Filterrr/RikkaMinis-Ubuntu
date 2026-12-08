package com.openminis.app.data.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [T-session-search-fts] 纯逻辑：正文分词 + 查询表达式编译。 */
class MessageSearchIndexTest {

    // ---- indexBody ----

    @Test
    fun `cjk text becomes one token per character`() {
        assertEquals("上 下 文 压 缩", MessageSearchIndex.indexBody("上下文压缩"))
    }

    @Test
    fun `ascii words survive as words`() {
        assertEquals("compression ratio", MessageSearchIndex.indexBody("compression ratio"))
    }

    @Test
    fun `underscore splits like the tokenizer does`() {
        // unicode61 把 `_` 当分隔符，索引侧必须一致，否则查询永远不命中。
        assertEquals("expected hash fix", MessageSearchIndex.indexBody("expected_hash fix"))
    }

    @Test
    fun `punctuation is a separator not a token`() {
        // 全角逗号如果进了索引，就是 tokenizer 根本不认的鬼 token。
        assertEquals("你 好 世 界", MessageSearchIndex.indexBody("你好，世界"))
        assertEquals("a b", MessageSearchIndex.indexBody("a(.,;:!?)b"))
    }

    @Test
    fun `whitespace collapses`() {
        assertEquals("a b c", MessageSearchIndex.indexBody("a\n\n\t b   c"))
    }

    @Test
    fun `mixed script keeps both sides`() {
        assertEquals("压 缩 ratio 上 升", MessageSearchIndex.indexBody("压缩 ratio 上升"))
    }

    @Test
    fun `kana and hangul split per character`() {
        assertEquals("テ ス ト", MessageSearchIndex.indexBody("テスト"))
        assertEquals("한 국 어", MessageSearchIndex.indexBody("한국어"))
    }

    @Test
    fun `emoji does not become a token`() {
        assertEquals("emoji test", MessageSearchIndex.indexBody("emoji😀test"))
    }

    @Test
    fun `empty stays empty`() {
        assertEquals("", MessageSearchIndex.indexBody(""))
        assertEquals("", MessageSearchIndex.indexBody("   \n\t "))
    }

    // ---- keywordClause ----

    @Test
    fun `cjk keyword becomes a phrase`() {
        assertEquals("\"压 缩\"", MessageSearchIndex.keywordClause("压缩"))
    }

    @Test
    fun `ascii keyword becomes a prefix`() {
        // 用户在搜「compres」时想要「compression」。
        assertEquals("compres*", MessageSearchIndex.keywordClause("compres"))
    }

    @Test
    fun `ascii keyword with separators splits into AND of prefixes`() {
        assertEquals("(expected* AND hash*)", MessageSearchIndex.keywordClause("expected_hash"))
    }

    @Test
    fun `mixed keyword combines phrase and prefix`() {
        assertEquals("(\"压 缩\" AND ratio*)", MessageSearchIndex.keywordClause("压缩ratio"))
    }

    @Test
    fun `quotes in keyword cannot break the expression`() {
        val clause = MessageSearchIndex.keywordClause("a\"b")
        assertTrue(clause, clause.contains("a*"))
        assertTrue(clause, clause.contains("b*"))
    }

    @Test
    fun `operator words become prefixes, not bare keywords`() {
        // 裸 `AND` 直接抛 malformed MATCH（实测），加星号后是普通 token。
        assertEquals("AND*", MessageSearchIndex.keywordClause("AND"))
        assertEquals("OR*", MessageSearchIndex.keywordClause("OR"))
        assertEquals("NOT*", MessageSearchIndex.keywordClause("NOT"))
    }

    // ---- buildMatchExpression ----

    @Test
    fun `empty keyword list yields null`() {
        assertNull(MessageSearchIndex.buildMatchExpression(emptyList()))
        assertNull(MessageSearchIndex.buildMatchExpression(listOf("", "  ", "\n")))
    }

    @Test
    fun `keywords are ANDed`() {
        assertEquals(
            "\"压 缩\" AND hash*",
            MessageSearchIndex.buildMatchExpression(listOf("压缩", "hash")),
        )
    }

    @Test
    fun `blank keywords are skipped between real ones`() {
        assertEquals(
            "\"压 缩\" AND hash*",
            MessageSearchIndex.buildMatchExpression(listOf("", "压缩", "  ", "hash")),
        )
    }

    // ---- caps ----

    @Test
    fun `index body is capped`() {
        val huge = "a".repeat(MessageSearchIndex.MAX_INDEX_BODY_CHARS + 10_000)
        assertTrue(MessageSearchIndex.indexBodyCapped(huge).length <= MessageSearchIndex.MAX_INDEX_BODY_CHARS + 1)
    }
}
