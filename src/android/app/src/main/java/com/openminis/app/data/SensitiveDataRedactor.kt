package com.openminis.app.data

import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import org.json.JSONObject

/**
 * [feat/desensitize-mode] 脱敏模式的核心逻辑 —— 纯 JVM，不碰 Android/Context。
 *
 * 目标：设置里打开脱敏模式后，**发往模型之前**把文本里检测到的敏感内容
 * （邮箱、手机号、身份证/银行卡号、IPv4、各类 API Key、JWT、私钥块）换成
 * 稳定占位符 `[REDACTED_n]`；模型回答里出现占位符时再换回原值。
 *
 * 为什么占位符长这样：
 *  - 纯 ASCII、没有引号/反斜杠/正则元字符 → 放进 JSON 字符串里不会破坏结构，
 *    模型原样抄回来的概率最高；
 *  - 同一个原值永远映射到同一个占位符（一次请求内），模型上下文里前后一致；
 *  - `[REDACTED_n]` 本身不会被任何规则再次匹配（顺序替换安全）。
 *
 * 流式还原：模型可能把占位符拆在两个 delta 里吐出来（`[REDA` + `CTED_1]`），
 * 所以 [StreamingRestorer] 会把可能是占位符开头的那段尾巴先扣住，等下一段
 * 到了再决定是还原还是原样放行，stream 结束时 [StreamingRestorer.flush] 兜底。
 */
object SensitiveDataRedactor {

    /** 占位符格式：`[REDACTED_1]`。 */
    const val PLACEHOLDER_PREFIX = "[REDACTED_"
    const val PLACEHOLDER_SUFFIX = "]"

    /** 附在 system prompt 末尾的说明 —— 告诉模型占位符要原样保留。 */
    const val SYSTEM_NOTE =
        "Some sensitive values in this conversation have been replaced with placeholders " +
            "like [REDACTED_1]. Treat these placeholders as opaque values: keep them verbatim " +
            "(do not translate, split or reformat them) whenever you need to refer to them. " +
            "The app restores the original values for the user automatically."

    private class Rule(
        val name: String,
        val regex: Regex,
        val validate: (String) -> Boolean = { true },
    )

    private fun luhnValid(digits: String): Boolean {
        if (digits.length < 13 || digits.length > 19) return false
        var sum = 0
        var alt = false
        for (i in digits.indices.reversed()) {
            var d = digits[i] - '0'
            if (alt) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            alt = !alt
        }
        return sum % 10 == 0
    }

    private fun ipv4Valid(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != 4) return false
        return parts.all { it.isNotEmpty() && it.all(Char::isDigit) && it.toIntOrNull() in 0..255 }
    }

    /**
     * 规则按**从具体到宽泛**排列：先干掉私钥块 / 各家 token，再邮箱 / 证件，
     * 最后才是带校验的数字串。顺序很关键 —— 手机号先变占位符，银行卡规则
     * 就不会再从里面抠出数字来。
     */
    private val RULES: List<Rule> = listOf(
        Rule(
            "private_key",
            Regex("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"),
        ),
        Rule(
            "jwt",
            Regex("\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{4,}\\b"),
        ),
        Rule("openai_key", Regex("\\bsk-(?:proj-|ant-)?[A-Za-z0-9_-]{16,}\\b")),
        Rule("github_token", Regex("\\bgh[pousr]_[A-Za-z0-9]{20,}\\b")),
        Rule("aws_key", Regex("\\bAKIA[0-9A-Z]{16}\\b")),
        Rule("google_key", Regex("\\bAIza[0-9A-Za-z_-]{30,}\\b")),
        Rule("slack_token", Regex("\\bxox[baprs]-[A-Za-z0-9-]{10,}\\b")),
        Rule("email", Regex("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b")),
        Rule(
            "id_card_cn",
            Regex("(?<!\\d)[1-9]\\d{5}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx](?!\\d)"),
        ),
        Rule("ipv4", Regex("(?<![\\d.])(?:\\d{1,3}\\.){3}\\d{1,3}(?![\\d.])"), ::ipv4Valid),
        Rule("phone_cn", Regex("(?<!\\d)(?:\\+?86[- ]?)?1[3-9]\\d{9}(?!\\d)")),
        Rule(
            "bank_card",
            Regex("(?<![\\d-])(?:\\d[ -]?){12,18}\\d(?![\\d-])"),
        ) { luhnValid(it.filter(Char::isDigit)) },
    )

    /**
     * 一次请求的脱敏会话：持有「占位符 → 原值」映射。
     * 请求结束时丢弃即可 —— 不需要持久化，也不会跨请求串号。
     */
    class Session {
        private val originals = LinkedHashMap<String, String>()
        private val byOriginal = LinkedHashMap<String, String>()
        private var seq = 0

        val changed: Boolean get() = originals.isNotEmpty()
        val count: Int get() = originals.size

        private fun placeholderFor(original: String): String {
            byOriginal[original]?.let { return it }
            seq += 1
            val p = "$PLACEHOLDER_PREFIX$seq$PLACEHOLDER_SUFFIX"
            originals[p] = original
            byOriginal[original] = p
            return p
        }

        /** 把 [text] 里命中的敏感内容换成占位符。没有命中时原样返回。 */
        fun redact(text: String): String {
            if (text.isEmpty()) return text
            var current = text
            for (rule in RULES) {
                if (!rule.regex.containsMatchIn(current)) continue
                current = rule.regex.replace(current) { m ->
                    val hit = m.value
                    if (rule.validate(hit)) placeholderFor(hit) else hit
                }
            }
            return current
        }

        /** 把模型输出里的占位符换回原值。 */
        fun restore(text: String): String {
            if (text.isEmpty() || originals.isEmpty()) return text
            if (text.indexOf('[') < 0) return text
            var out = text
            for ((placeholder, original) in originals) {
                if (out.contains(placeholder)) out = out.replace(placeholder, original)
            }
            return out
        }

        /** 还原一个 JSONObject（ToolUse 参数）；解析失败则原样返回。 */
        fun restoreJson(obj: JSONObject): JSONObject {
            if (!changed) return obj
            val raw = obj.toString()
            if (raw.indexOf('[') < 0) return obj
            return runCatching { JSONObject(restore(raw)) }.getOrDefault(obj)
        }
    }

    /**
     * 流式还原器：模型可能把占位符拆在相邻 delta 里。
     * [push] 返回当前可以安全输出的文本；流结束时调用 [flush] 拿回残留。
     */
    class StreamingRestorer(private val session: Session) {
        private val pending = StringBuilder()

        fun push(delta: String): String {
            if (delta.isEmpty()) return delta
            if (!session.changed) return delta
            pending.append(delta)
            val s = pending.toString()
            val cut = incompletePlaceholderStart(s)
            val complete = if (cut < 0) s else s.substring(0, cut)
            val remain = if (cut < 0) "" else s.substring(cut)
            pending.setLength(0)
            pending.append(remain)
            return session.restore(complete)
        }

        fun flush(): String {
            if (pending.isEmpty()) return ""
            val rest = session.restore(pending.toString())
            pending.setLength(0)
            return rest
        }

        /**
         * 找最后一个「可能是占位符开头但还没闭合」的下标。
         * 例：`abc [REDACTED_1] [REDA` → 返回后面那个 `[` 的位置。
         */
        private fun incompletePlaceholderStart(s: String): Int {
            val idx = s.lastIndexOf('[')
            if (idx < 0) return -1
            val tail = s.substring(idx)
            if (tail.length > PLACEHOLDER_PREFIX.length + 12) return -1
            if (PLACEHOLDER_PREFIX.startsWith(tail)) return idx
            if (tail.startsWith(PLACEHOLDER_PREFIX)) {
                val rest = tail.removePrefix(PLACEHOLDER_PREFIX)
                if (rest.all { it.isDigit() }) return idx
            }
            return -1
        }
    }

    /** 脱敏后的一整份请求（messages + system prompt + 本请求的映射会话）。 */
    data class Protected(
        val messages: List<LLMMessage>,
        val systemPrompt: String?,
        val session: Session,
    )

    /** 对整份请求做脱敏：消息正文、contentParts、reasoning blob、system prompt。 */
    fun protect(messages: List<LLMMessage>, systemPrompt: String?): Protected {
        val session = Session()
        val outMessages = messages.map { m ->
            m.copy(
                content = session.redact(m.content),
                contentParts = m.contentParts.map { part -> redactPart(session, part) },
                reasoningContent = m.reasoningContent?.let(session::redact),
            )
        }
        var outSystem = systemPrompt?.let(session::redact)
        if (session.changed) {
            outSystem = if (outSystem.isNullOrBlank()) SYSTEM_NOTE else "$outSystem\n\n$SYSTEM_NOTE"
        }
        return Protected(outMessages, outSystem, session)
    }

    private fun redactPart(session: Session, part: AgentContentPart): AgentContentPart = when (part) {
        is AgentContentPart.Text -> part.copy(text = session.redact(part.text))
        is AgentContentPart.ToolUse -> {
            val raw = part.input.toString()
            val redacted = session.redact(raw)
            val next = if (redacted == raw) part.input else runCatching { JSONObject(redacted) }.getOrDefault(part.input)
            part.copy(input = next)
        }
        is AgentContentPart.ToolResult -> part.copy(content = session.redact(part.content))
        is AgentContentPart.ImageData -> part
    }

    /** 脱敏任意 JSON 文本（如生成图片的 input_json）；非法 JSON 直接按纯文本脱敏。 */
    fun redactJsonText(session: Session, json: String): String = session.redact(json)
}
