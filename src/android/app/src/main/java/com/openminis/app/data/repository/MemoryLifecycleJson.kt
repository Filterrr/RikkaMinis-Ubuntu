package com.openminis.app.data.repository

/** Tiny bounded JSON reader: no duplicate keys, coercion, comments, unknown fields or trailing text. */
internal object MemoryLifecycleJson {
    fun parse(text: String): Map<String, Any?> {
        class Reader {
            var p = 0
            var nodes = 0
            fun whitespace() { while (p < text.length && text[p] in " \n\t\r") p++ }
            fun take(c: Char) { whitespace(); require(p < text.length && text[p++] == c) { "Invalid JSON" } }
            fun string(): String {
                take('"')
                val out = StringBuilder()
                while (p < text.length) {
                    val c = text[p++]
                    if (c == '"') return out.toString()
                    require(c >= ' ') { "Control character in JSON string" }
                    if (c != '\\') out.append(c) else {
                        require(p < text.length)
                        when (val e = text[p++]) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000c')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                require(p + 4 <= text.length)
                                val hex = text.substring(p, p + 4)
                                require(hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
                                out.append(hex.toInt(16).toChar()); p += 4
                            }
                            else -> error("Invalid JSON escape")
                        }
                    }
                    require(out.length <= 1024) { "JSON string too long" }
                }
                error("Unterminated JSON string")
            }
            fun value(depth: Int): Any? {
                require(depth <= 4 && ++nodes <= 120_010) { "JSON complexity limit" }
                whitespace(); require(p < text.length)
                return when (text[p]) {
                    '{' -> {
                        p++; whitespace()
                        val map = linkedMapOf<String, Any?>()
                        if (p < text.length && text[p] == '}') { p++; map } else {
                            while (true) {
                                val key = string(); require(key !in map) { "Duplicate JSON key" }; take(':')
                                map[key] = value(depth + 1); whitespace(); require(p < text.length)
                                val end = text[p++]; if (end == '}') break; require(end == ',')
                            }
                            map
                        }
                    }
                    '[' -> {
                        p++; whitespace()
                        val list = mutableListOf<Any?>()
                        if (p < text.length && text[p] == ']') { p++; list } else {
                            while (true) {
                                require(list.size < 5000) { "Too many records" }
                                list += value(depth + 1); whitespace(); require(p < text.length)
                                val end = text[p++]; if (end == ']') break; require(end == ',')
                            }
                            list
                        }
                    }
                    '"' -> string()
                    'n' -> { require(text.startsWith("null", p)); p += 4; null }
                    else -> {
                        val start = p
                        if (text[p] == '-') p++
                        require(p < text.length && text[p] in '0'..'9')
                        if (text[p] == '0') p++ else while (p < text.length && text[p] in '0'..'9') p++
                        text.substring(start, p).toLong()
                    }
                }
            }
        }
        val reader = Reader()
        val root = reader.value(0)
        reader.whitespace(); require(reader.p == text.length && root is Map<*, *>)
        @Suppress("UNCHECKED_CAST")
        return root as Map<String, Any?>
    }
}
