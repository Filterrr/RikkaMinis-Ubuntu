package com.openminis.app.workflow

import java.io.File

/**
 * [P3-workflow] 验收引擎 —— 纯逻辑，无 Android、无 DB。
 *
 * 存在的全部理由一句话：**执行 SUCCEEDED ≠ 验收 PASS**。子代理说"我做完了"
 * 是模型的自我报告，历史上有专门的坑（UNSTARTED 返回 success，见
 * `SubagentRunAssessment`）。真正的结论必须由应用侧对**本次产物**做确定性
 * 检查得出。
 *
 * 五类规则 v1，刻意都只看"能不能机械判定"的东西：
 *   - file_exists：路径存在且是普通文件（不跟随符号链接）；
 *   - sha256_equals：内容哈希等于期望；
 *   - json_assert：顶层字段类型/存在/数值范围（严格解析，坏 JSON = ERROR）；
 *   - csv_shape：表头精确匹配、列数、最少行数；
 *   - text_contains：显式配置的必需子串（可选，默认不启用）。
 *
 * 三种结论分开：PASS / FAIL / ERROR。**ERROR 不等于 FAIL**：文件读不到、
 * JSON 坏掉是"没测成"，不是"不达标"。把两者混起来会让用户以为产物有问题，
 * 实际是检查本身没跑成（路径写错、编码坏了）。
 */
object AcceptanceEngine {

    enum class Verdict { PASS, FAIL, ERROR, SKIPPED }

    /** 规则类型。未知值降级成 UNKNOWN，由调用方判 ERROR，不静默跳过。 */
    enum class Kind(val wire: String) {
        FILE_EXISTS("file_exists"),
        SHA256_EQUALS("sha256_equals"),
        JSON_ASSERT("json_assert"),
        CSV_SHAPE("csv_shape"),
        TEXT_CONTAINS("text_contains"),
        UNKNOWN("unknown");

        companion object {
            fun fromWire(raw: String?): Kind =
                entries.firstOrNull { it.wire == raw?.trim()?.lowercase() } ?: UNKNOWN
        }
    }

    /** 一条规则的判定输入。`spec` 是模板里存的参数串。 */
    data class Check(
        val checkId: String,
        val kind: Kind,
        val spec: String,
        /** 相对于受管根的目标路径；纯表达式类规则可为空。 */
        val relPath: String? = null,
        val required: Boolean = true,
    )

    data class Outcome(
        val checkId: String,
        val verdict: Verdict,
        val detail: String,
        val evidenceSha256: String? = null,
    )

    /** 一次验收的汇总。 */
    data class Report(val outcomes: List<Outcome>) {
        val failed: List<Outcome> get() = outcomes.filter { it.verdict == Verdict.FAIL }
        val errored: List<Outcome> get() = outcomes.filter { it.verdict == Verdict.ERROR }

        /**
         * 整体结论：只有**必需检查全部 PASS** 才算通过。
         * 任一 ERROR 或 FAIL 都挡住下游 —— 前者是"没测成"，也不许放行。
         */
        val verdict: Verdict
            get() = when {
                outcomes.isEmpty() -> Verdict.SKIPPED
                outcomes.any { it.verdict == Verdict.FAIL } -> Verdict.FAIL
                outcomes.any { it.verdict == Verdict.ERROR } -> Verdict.ERROR
                else -> Verdict.PASS
            }

        val passed: Boolean get() = verdict == Verdict.PASS
    }

    /** 读文件的能力由调用方注入 —— 纯逻辑不认识 Context 也不该认识。 */
    fun interface Reader {
        fun read(relPath: String): ByteArray?
    }

    fun run(checks: List<Check>, root: File, reader: Reader): Report {
        val outcomes = checks.map { check ->
            if (!check.required) {
                Outcome(check.checkId, Verdict.SKIPPED, "not required")
            } else {
                evaluate(check, root, reader)
            }
        }
        // 非必需但执行过的检查也参与"有没有 FAIL"的判断没意义；只保留展示。
        return Report(outcomes)
    }

    private fun evaluate(check: Check, root: File, reader: Reader): Outcome {
        return when (check.kind) {
            Kind.FILE_EXISTS -> {
                val rel = check.relPath ?: return Outcome(check.checkId, Verdict.ERROR, "file_exists needs a path")
                // 路径解析失败（越界/链接/目录）是 ERROR：那是检查写错了。
                // 路径合法但文件不在是 FAIL：那才是"没达标"。两者混在一起，
                // 用户会去修一个本来没问题的产物。
                // [P2-workflow-file] 存在性检查必须和内容检查走**同一个**
                // reader：reader 认的是本次 attempt 登记的产物（先按 sha 读
                // blob，再回落受管根/子代理目录）。原来直接 resolvePath(root)
                // 读会话根，子代理写在 subagents/<runId>/ 的交付物永远 FAIL，
                // 而会话根残留的同名旧文件又会 PASS 并给出旧 sha。
                // 路径策略必须先过：reader 可能按 sha 读 blob，绕过它就会让
                // `../` 之类的非法路径拿到 PASS。越界/链接/目录 = ERROR（检查
                // 写错了），路径合法但读不到 = FAIL（产物没达标）。
                if (resolvePath(root, rel) == null) {
                    return Outcome(check.checkId, Verdict.ERROR, "unsafe path: $rel")
                }
                val bytes = reader.read(rel)
                if (bytes != null) {
                    Outcome(
                        check.checkId, Verdict.PASS, "file exists",
                        evidenceSha256 = sha256(bytes),
                    )
                } else {
                    Outcome(check.checkId, Verdict.FAIL, "missing file: $rel")
                }
            }
            Kind.SHA256_EQUALS -> {
                val rel = check.relPath ?: return Outcome(check.checkId, Verdict.ERROR, "sha256_equals needs a path")
                val expected = check.spec.trim().lowercase()
                if (!isSha256(expected)) {
                    return Outcome(check.checkId, Verdict.ERROR, "spec is not a sha256 digest")
                }
                val bytes = reader.read(rel)
                    ?: return Outcome(check.checkId, Verdict.ERROR, "cannot read: $rel")
                val actual = sha256(bytes)
                if (actual == expected) {
                    Outcome(check.checkId, Verdict.PASS, "digest matches", evidenceSha256 = actual)
                } else {
                    // FAIL 而不是 ERROR：读到了内容，只是不是期望的那份。
                    Outcome(check.checkId, Verdict.FAIL, "digest mismatch (got ${actual.take(12)}…)", evidenceSha256 = actual)
                }
            }
            Kind.JSON_ASSERT -> evaluateJson(check, reader)
            Kind.CSV_SHAPE -> evaluateCsv(check, reader)
            Kind.TEXT_CONTAINS -> {
                val rel = check.relPath ?: return Outcome(check.checkId, Verdict.ERROR, "text_contains needs a path")
                if (check.spec.isEmpty()) {
                    return Outcome(check.checkId, Verdict.ERROR, "spec is empty")
                }
                val bytes = reader.read(rel)
                    ?: return Outcome(check.checkId, Verdict.ERROR, "cannot read: $rel")
                val text = try {
                    String(bytes, Charsets.UTF_8)
                } catch (e: Exception) {
                    return Outcome(check.checkId, Verdict.ERROR, "not decodable as UTF-8")
                }
                if (text.contains(check.spec)) {
                    Outcome(check.checkId, Verdict.PASS, "contains required text", evidenceSha256 = sha256(bytes))
                } else {
                    Outcome(check.checkId, Verdict.FAIL, "missing required text", evidenceSha256 = sha256(bytes))
                }
            }
            Kind.UNKNOWN -> Outcome(check.checkId, Verdict.ERROR, "unknown check kind")
        }
    }

    /**
     * json_assert 的 spec 语法（刻意小到能写清楚）：
     *
     *     path=status type=string
     *     path=count  type=number min=1 max=100
     *     path=items  type=array  minLen=1
     *     path=ok     type=bool
     *     path=name   type=string equals=done
     *
     * 只支持**点号路径 + 数组下标**（`items.0.name`），不支持表达式。
     * 顶层之外的字段一律视为"按点号逐层走"。
     */
    private fun evaluateJson(check: Check, reader: Reader): Outcome {
        val rel = check.relPath ?: return Outcome(check.checkId, Verdict.ERROR, "json_assert needs a path")
        val bytes = reader.read(rel)
            ?: return Outcome(check.checkId, Verdict.ERROR, "cannot read: $rel")
        val text = try {
            String(bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            return Outcome(check.checkId, Verdict.ERROR, "not decodable as UTF-8")
        }
        val parsed = JsonLite.parse(text)
            ?: return Outcome(check.checkId, Verdict.ERROR, "invalid JSON")
        val spec = Spec.parse(check.spec)
            ?: return Outcome(check.checkId, Verdict.ERROR, "malformed json_assert spec")
        val path = spec["path"] ?: return Outcome(check.checkId, Verdict.ERROR, "json_assert needs path=")
        val node = JsonLite.atPath(parsed, path)
            ?: return Outcome(check.checkId, Verdict.FAIL, "missing path: $path")
        val wantType = spec["type"]
        if (wantType != null) {
            val actual = JsonLite.typeOf(node)
            if (actual != wantType && !(wantType == "number" && actual == "number")) {
                return Outcome(check.checkId, Verdict.FAIL, "type is $actual, expected $wantType")
            }
        }
        spec["equals"]?.let { want ->
            val actual = JsonLite.scalarText(node)
            if (actual != want) return Outcome(check.checkId, Verdict.FAIL, "value is $actual, expected $want")
        }
        if (spec.containsKey("min") || spec.containsKey("max")) {
            val num = JsonLite.asNumber(node)
                ?: return Outcome(check.checkId, Verdict.FAIL, "not a number at $path")
            spec["min"]?.let { raw ->
                val min = raw.toDoubleOrNull()
                    ?: return Outcome(check.checkId, Verdict.ERROR, "min= is not a number")
                if (num < min) return Outcome(check.checkId, Verdict.FAIL, "value $num < min $min")
            }
            spec["max"]?.let { raw ->
                val max = raw.toDoubleOrNull()
                    ?: return Outcome(check.checkId, Verdict.ERROR, "max= is not a number")
                if (num > max) return Outcome(check.checkId, Verdict.FAIL, "value $num > max $max")
            }
        }
        spec["minLen"]?.let { raw ->
            val minLen = raw.toIntOrNull()
                ?: return Outcome(check.checkId, Verdict.ERROR, "minLen= is not an integer")
            val len = JsonLite.lengthOf(node)
                ?: return Outcome(check.checkId, Verdict.FAIL, "not an array/string at $path")
            if (len < minLen) return Outcome(check.checkId, Verdict.FAIL, "length $len < minLen $minLen")
        }
        return Outcome(check.checkId, Verdict.PASS, "json assertion holds", evidenceSha256 = sha256(bytes))
    }

    /**
     * csv_shape 的 spec：`header=a,b,c rows=10`
     *  - header 必须**精确匹配**（大小写、顺序都算），少了列就是下游会炸；
     *  - rows 是最少数据行数（不含表头）。
     *
     * 不用第三方 CSV 解析器：v1 只支持无引号包裹的简单表头。遇到带引号的
     * 复杂 CSV 会判 ERROR 而不是悄悄猜 —— 猜错比拒绝更糟。
     */
    private fun evaluateCsv(check: Check, reader: Reader): Outcome {
        val rel = check.relPath ?: return Outcome(check.checkId, Verdict.ERROR, "csv_shape needs a path")
        val bytes = reader.read(rel)
            ?: return Outcome(check.checkId, Verdict.ERROR, "cannot read: $rel")
        val text = try {
            String(bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            return Outcome(check.checkId, Verdict.ERROR, "not decodable as UTF-8")
        }
        val lines = text.replace("\r\n", "\n").split('\n').filter { it.isNotBlank() }
        if (lines.isEmpty()) return Outcome(check.checkId, Verdict.FAIL, "empty file")
        val header = lines.first()
        if (header.contains('"')) {
            return Outcome(check.checkId, Verdict.ERROR, "quoted CSV headers are not supported in v1")
        }
        val spec = Spec.parse(check.spec)
            ?: return Outcome(check.checkId, Verdict.ERROR, "malformed csv_shape spec")
        spec["header"]?.let { expected ->
            if (header.trim() != expected.trim()) {
                return Outcome(
                    check.checkId, Verdict.FAIL,
                    "header is '$header', expected '$expected'",
                )
            }
        }
        spec["rows"]?.let { raw ->
            val min = raw.toIntOrNull()
                ?: return Outcome(check.checkId, Verdict.ERROR, "rows= is not an integer")
            val actual = lines.size - 1
            if (actual < min) {
                return Outcome(check.checkId, Verdict.FAIL, "only $actual data row(s), expected >= $min")
            }
        }
        return Outcome(check.checkId, Verdict.PASS, "csv shape holds", evidenceSha256 = sha256(bytes))
    }

    // ---- helpers --------------------------------------------------------

    fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun hashOf(file: File): String? = try {
        sha256(file.readBytes())
    } catch (e: Exception) {
        null
    }

    fun isSha256(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

    /**
     * 只做**路径安全**判定（越界/符号链接/目录段都是 null），不管文件在不在。
     * 存在性是另一回事：不存在 = FAIL（没达标），非法 = ERROR（检查写错了）。
     */
    private fun resolvePath(root: File, relPath: String): File? =
        com.openminis.app.artifacts.ArtifactPathPolicy.resolveWithin(root, relPath)

    /** `k=v k=v` 形式的简易参数表。引号内的空格不切分。 */
    private object Spec {
        fun parse(raw: String): Map<String, String>? {
            val out = LinkedHashMap<String, String>()
            var i = 0
            val sb = StringBuilder()
            val n = raw.length
            fun flush() {
                val token = sb.toString().trim()
                sb.setLength(0)
                if (token.isEmpty()) return
                val eq = token.indexOf('=')
                if (eq <= 0) return
                out[token.substring(0, eq).trim().lowercase()] = token.substring(eq + 1).trim()
            }
            var quote = false
            while (i < n) {
                val c = raw[i]
                when {
                    c == '"' -> quote = !quote
                    c.isWhitespace() && !quote -> flush()
                    else -> sb.append(c)
                }
                i += 1
            }
            flush()
            return if (out.isEmpty()) null else out
        }
    }

    /**
     * 极简 JSON 解析器（对象/数组/字符串/数字/布尔/null）。为什么不用
     * org.json：它是 Android 依赖，纯 JVM 测试里要额外桩；而且这里只需要
     * "读值"，不需要序列化。"不完整/坏掉"一律返回 null = ERROR。
     */
    internal object JsonLite {
        sealed interface Node
        data class Obj(val fields: Map<String, Node>) : Node
        data class Arr(val items: List<Node>) : Node
        data class Str(val value: String) : Node
        data class Num(val value: Double) : Node
        data class Bool(val value: Boolean) : Node
        object Null : Node

        fun parse(text: String): Node? {
            val p = P(text)
            val node = p.value() ?: return null
            p.skipWs()
            return if (p.atEnd()) node else null
        }

        fun atPath(node: Node, path: String): Node? {
            var cur = node
            for (seg in path.split('.')) {
                if (seg.isEmpty()) return null
                cur = when (cur) {
                    is Obj -> cur.fields[seg] ?: return null
                    is Arr -> seg.toIntOrNull()?.let { cur.items.getOrNull(it) } ?: return null
                    else -> return null
                }
            }
            return cur
        }

        fun typeOf(node: Node): String = when (node) {
            is Obj -> "object"
            is Arr -> "array"
            is Str -> "string"
            is Num -> "number"
            is Bool -> "bool"
            Null -> "null"
        }

        fun scalarText(node: Node): String = when (node) {
            is Str -> node.value
            is Num -> if (node.value == node.value.toLong().toDouble()) {
                node.value.toLong().toString()
            } else {
                node.value.toString()
            }
            is Bool -> if (node.value) "true" else "false"
            Null -> "null"
            else -> typeOf(node)
        }

        fun asNumber(node: Node): Double? = (node as? Num)?.value
        fun lengthOf(node: Node): Int? = when (node) {
            is Arr -> node.items.size
            is Str -> node.value.length
            else -> null
        }

        private class P(val s: String) {
            var i = 0
            fun atEnd() = i >= s.length
            fun skipWs() {
                while (i < s.length && s[i].isWhitespace()) i += 1
            }

            fun value(): Node? {
                skipWs()
                if (atEnd()) return null
                return when (s[i]) {
                    '{' -> obj()
                    '[' -> arr()
                    '"' -> str()?.let { Str(it) }
                    't' -> lit("true", Bool(true))
                    'f' -> lit("false", Bool(false))
                    'n' -> lit("null", Null)
                    else -> num()
                }
            }

            fun lit(word: String, node: Node): Node? {
                if (s.startsWith(word, i)) {
                    i += word.length
                    return node
                }
                return null
            }

            fun obj(): Node? {
                i += 1 // {
                val map = LinkedHashMap<String, Node>()
                skipWs()
                if (!atEnd() && s[i] == '}') {
                    i += 1
                    return Obj(map)
                }
                while (true) {
                    skipWs()
                    val key = str() ?: return null
                    skipWs()
                    if (atEnd() || s[i] != ':') return null
                    i += 1
                    val v = value() ?: return null
                    map[key] = v
                    skipWs()
                    if (atEnd()) return null
                    when (s[i]) {
                        ',' -> i += 1
                        '}' -> {
                            i += 1
                            return Obj(map)
                        }
                        else -> return null
                    }
                }
            }

            fun arr(): Node? {
                i += 1 // [
                val items = ArrayList<Node>()
                skipWs()
                if (!atEnd() && s[i] == ']') {
                    i += 1
                    return Arr(items)
                }
                while (true) {
                    val v = value() ?: return null
                    items += v
                    skipWs()
                    if (atEnd()) return null
                    when (s[i]) {
                        ',' -> i += 1
                        ']' -> {
                            i += 1
                            return Arr(items)
                        }
                        else -> return null
                    }
                }
            }

            fun str(): String? {
                if (atEnd() || s[i] != '"') return null
                i += 1
                val sb = StringBuilder()
                while (i < s.length) {
                    val c = s[i]
                    when {
                        c == '\\' -> {
                            i += 1
                            if (atEnd()) return null
                            when (s[i]) {
                                '"' -> sb.append('"')
                                '\\' -> sb.append('\\')
                                '/' -> sb.append('/')
                                'n' -> sb.append('\n')
                                't' -> sb.append('\t')
                                'r' -> sb.append('\r')
                                'b' -> sb.append('\b')
                                'f' -> sb.append('\u000C')
                                'u' -> {
                                    if (i + 4 >= s.length) return null
                                    val hex = s.substring(i + 1, i + 5)
                                    val code = hex.toIntOrNull(16) ?: return null
                                    sb.append(code.toChar())
                                    i += 4
                                }
                                else -> return null
                            }
                            i += 1
                        }
                        c == '"' -> {
                            i += 1
                            return sb.toString()
                        }
                        else -> {
                            sb.append(c)
                            i += 1
                        }
                    }
                }
                return null
            }

            fun num(): Node? {
                val start = i
                if (!atEnd() && (s[i] == '-' || s[i] == '+')) i += 1
                var digits = false
                while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' ||
                        s[i] == '-' || s[i] == '+')
                ) {
                    if (s[i].isDigit()) digits = true
                    i += 1
                }
                if (!digits) return null
                val raw = s.substring(start, i)
                val value = raw.toDoubleOrNull() ?: return null
                return Num(value)
            }
        }
    }
}