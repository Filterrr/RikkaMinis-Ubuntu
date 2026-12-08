package com.openminis.app.data.search

/**
 * [T-session-search-fts] 会话搜索的纯逻辑层：消息正文 -> 可索引 token 流，
 * 用户关键词 -> FTS MATCH 表达式。
 *
 * 为什么要这层：仓库原来的搜索是 `parts_json LIKE '%kw%'`，中文能"碰巧"
 * 命中（子串匹配），但代价是全表扫、每条消息在 Kotlin 侧再解析一次 JSON。
 * SQLite 的 FTS4 默认 unicode61 分词器对 CJK **按连续字块**切词：
 * 「上下文压缩」是**一个** token，搜「压缩」永远 0 命中——直接把 LIKE 换成
 * MATCH 会让所有中文搜索静默失效。这不是优化，是倒退。
 *
 * 解法：索引侧把每个 CJK 字单独成词（bigram 太脆，单字最稳且用户就是这么
 * 记东西的），查询侧把关键词同样拆成单字序列、用短语（"压 缩"）匹配。
 * 单字短语 = 子串语义，和原来 LIKE 的结果集一致，但走倒排索引。
 *
 * 全 ASCII 的关键词保持原样（只走 `prefix*` 前缀匹配），不改变英文用户
 * 现在的行为习惯。
 */
object MessageSearchIndex {

    /**
     * 单个 CJK 字（或假名/谚文音节）作为一个 token 的判定。
     *
     * 覆盖范围与 [com.openminis.app.data.TokenEstimator.isCjk] 保持同一套
     * 区段，但**排除标点**：标点拆成单字 token 只会带来噪声（「，」「。」
     * 出现在几乎每句话里），而分词器本来就会把它们当分隔符。
     */
    fun isCjkWord(codePoint: Int): Boolean = when (codePoint) {
        in 0x3040..0x30FF -> true   // 平假名 / 片假名
        in 0x3100..0x312F -> true   // 注音符号
        in 0x3130..0x318F -> true   // 谚文兼容字母
        in 0x3400..0x4DBF -> true   // 汉字扩展 A
        in 0x4E00..0x9FFF -> true   // 汉字基本区
        in 0xA960..0xA97F -> true   // 谚文扩展 A
        in 0xAC00..0xD7AF -> true   // 谚文音节
        in 0xF900..0xFAFF -> true   // CJK 兼容汉字
        in 0xFF66..0xFF9D -> true   // 半角片假名
        in 0x20000..0x2FA1F -> true // 汉字扩展 B~F、兼容补充
        in 0x30000..0x3134F -> true // 汉字扩展 G~H
        else -> false
    }

    /**
     * 把一段正文变成 FTS 的 `body` 列内容。
     *
     * 规则：
     *  - 每个 CJK 字输出为独立 token（空格分隔）。
     *  - 非 CJK 的连续串保持原样（unicode61 自己会按空白/标点切）。
     *  - 换行、制表、连续空白全部折叠成单个空格——FTS4 的 c 列不做压缩，
     *    不折叠的话索引体积会随原文本的排版垃圾一起膨胀。
     *
     * 注意：这个函数**不做大小写折叠**，unicode61 的 tokenizer 自己会做。
     */
    fun indexBody(text: String): String {
        if (text.isBlank()) return ""
        val sb = StringBuilder(text.length + text.length / 2)
        var i = 0
        val len = text.length
        // 上一个输出是否是「需要分隔符」的 token 末尾。CJK 单字前后都必须
        // 断开，否则会粘成一个长 token。
        var pendingSeparator = false
        while (i < len) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            val cjk = isCjkWord(cp)
            // 与 unicode61 的分词边界保持一致：只有「字母 / 数字」才是 token
            // 字符，标点、全角逗号、emoji 全部是分隔符。不一致的话索引里会
            // 多出 tokenizer 根本不认的 token，查询侧永远匹配不到。
            val wordy = cjk || Character.isLetterOrDigit(cp)
            if (!wordy) {
                pendingSeparator = true
            } else if (cjk) {
                if (sb.isNotEmpty() && (pendingSeparator || !isSpaceChar(sb.last()))) {
                    sb.append(' ')
                }
                sb.appendCodePoint(cp)
                pendingSeparator = true
            } else {
                if (pendingSeparator && sb.isNotEmpty()) sb.append(' ')
                sb.appendCodePoint(cp)
                pendingSeparator = false
            }
            i += charCount
        }
        return sb.toString().trim()
    }

    /**
     * 把用户输入的关键词列表编译成 FTS MATCH 表达式。
     *
     * 语义与旧实现保持一致：**多个关键词是 AND**，每个关键词内部是子串
     * （CJK）或前缀（纯 ASCII）。空关键词被丢弃；全部为空则返回 null，
     * 调用方应跳过 MATCH（SQLite 对空 MATCH 会报 malformed expression）。
     *
     * 为什么纯 ASCII 用 `kw*` 而不是 `"kw"`：用户搜 `compres` 是想找
     * `compression`，LIKE '%compres%' 能命中，MATCH 精确 token 命中不了。
     * 前缀匹配是 LIKE 语义最接近的替代，且能用索引。
     * 反过来，**引号内前缀无效**（实测 `"compres"*` 命中 0），所以 ASCII
     * 分支绝不能加引号。
     *
     * 安全：所有 token 都经过 [quotePhrase] 处理（引号加倍），FTS 的操作符
     * 关键字（AND/OR/NOT/NEAR）在双引号内一律按字面量处理，用户输入
     * `and` 不会变成语法错误——实测裸 `AND` 会直接抛 malformed MATCH。
     */
    fun buildMatchExpression(keywords: List<String>): String? {
        val clauses = mutableListOf<String>()
        for (raw in keywords) {
            val kw = raw.trim()
            if (kw.isEmpty()) continue
            val clause = keywordClause(kw)
            if (clause.isNotEmpty()) clauses += clause
        }
        if (clauses.isEmpty()) return null
        return clauses.joinToString(" AND ")
    }

    /** 单个关键词 -> 一个 MATCH 子句（CJK 短语 / ASCII 前缀）。 */
    fun keywordClause(keyword: String): String {
        val tokens = mutableListOf<String>()
        val asciiRun = StringBuilder()
        var i = 0
        val len = keyword.length

        fun flushAscii() {
            if (asciiRun.isEmpty()) return
            // 一段 ASCII 里可能仍夹着 unicode61 会切断的符号（. _ - / 等），
            // 交给 [asciiTokens] 再切一层，避免把 `expected_hash` 当成一个
            // token 去匹配（索引侧它们就是两个 token）。
            tokens += asciiTokens(asciiRun.toString())
            asciiRun.setLength(0)
        }

        while (i < len) {
            val cp = keyword.codePointAt(i)
            if (isCjkWord(cp)) {
                flushAscii()
                tokens += String(Character.toChars(cp))
            } else {
                asciiRun.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        flushAscii()
        if (tokens.isEmpty()) return ""

        // 全部 CJK：短语匹配 = 原子串语义。
        // 含 ASCII：CJK 部分用短语，ASCII 部分用前缀——两者用 AND 连起来，
        // 保持「每个关键词必须出现」的语义。
        val hasAscii = tokens.any { !isSingleCjkToken(it) }
        return if (!hasAscii) {
            quotePhrase(tokens.joinToString(" "))
        } else {
            // 混合关键词（如「压缩ratio」）：把 CJK 连续段收成短语，
            // ASCII 段各自前缀匹配，最后 AND。
            val parts = mutableListOf<String>()
            val cjkRun = mutableListOf<String>()
            for (t in tokens) {
                if (isSingleCjkToken(t)) {
                    cjkRun += t
                } else {
                    if (cjkRun.isNotEmpty()) {
                        parts += quotePhrase(cjkRun.joinToString(" "))
                        cjkRun.clear()
                    }
                    parts += asciiPrefix(t)
                }
            }
            if (cjkRun.isNotEmpty()) parts += quotePhrase(cjkRun.joinToString(" "))
            if (parts.size == 1) parts[0] else "(" + parts.joinToString(" AND ") + ")"
        }
    }

    /** 单字 CJK token 判定（长度 1 且是 CJK）。 */
    private fun isSingleCjkToken(token: String): Boolean {
        if (token.length != 1) return false
        return isCjkWord(token.codePointAt(0))
    }

    private fun asciiPrefix(token: String): String {
        // 前缀星号只对裸 token 有效，因此这里可能产生多个 `a* AND b*`。
        val parts = asciiTokens(token)
        if (parts.isEmpty()) return ""
        if (parts.size == 1) return "${parts[0]}*"
        return "(" + parts.joinToString(" AND ") { "$it*" } + ")"
    }

    /**
     * 按 unicode61 的边界规则切 ASCII 串。实测 `expected_hash` 在索引里
     * 是两个 token（`_` 是分隔符），查询侧必须同样切开，否则永远匹配不上。
     * 保留字母、数字、以及 >= 0x80 的非 CJK 字符（带重音的拉丁字母等，
     * unicode61 会把它们当字母）。
     */
    internal fun asciiTokens(raw: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            val keep = Character.isLetterOrDigit(cp) || cp >= 0x80
            if (keep) {
                sb.appendCodePoint(cp)
            } else if (sb.isNotEmpty()) {
                out += sb.toString()
                sb.setLength(0)
            }
            i += Character.charCount(cp)
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }

    /** FTS 短语：双引号包裹，内部双引号加倍转义。 */
    internal fun quotePhrase(phrase: String): String =
        "\"" + phrase.replace("\"", "\"\"") + "\""

    private fun isSeparator(cp: Int): Boolean = when (cp) {
        ' '.code, '\t'.code, '\n'.code, '\r'.code, 0x3000, 0x00A0 -> true
        else -> Character.isWhitespace(cp)
    }

    private fun isSpaceChar(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r'

    /**
     * 索引正文的长度上限。消息 parts_json 本身已被 500 KB 截断，但抽出来的
     * 纯文本仍可能很长（一次 browser_use dump 就是几十万字符）。索引只需要
     * 覆盖可搜索的前缀，超长尾部对检索价值极低，却会让 FTS 索引体积翻倍。
     * 200 KB 纯文本 ≈ 一本中篇小说的正文，远超正常会话单条消息。
     */
    const val MAX_INDEX_BODY_CHARS = 200_000

    /** 截断并归一化，索引侧统一入口。 */
    fun indexBodyCapped(text: String): String {
        val t = if (text.length > MAX_INDEX_BODY_CHARS) text.take(MAX_INDEX_BODY_CHARS) else text
        return indexBody(t)
    }
}
