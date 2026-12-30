package com.openminis.app.data.repository

/** Bounded independent questions, or the existing conservative two-object coordination. */
internal class RecallCoverage private constructor(
    private val scopes: List<String>,
    private val models: Boolean,
    private val commonIds: Set<String>,
    private val topic: List<Set<String>>,
    private val shared: Set<String>,
    private val property: String?,
    private val noun: String?,
    private val action: String?,
    val questions: List<String>,
    private val asksDuration: Boolean,
    val explicitClauses: Boolean = false,
) {
    companion object {
        private val enumeration = Regex("对照(?:一下|下)|分别|各自|各(?!种|类|地|位)|列出|列举|对比|比较|分开列|都说说|都给我说|都报")
        private val aside = Regex("(?:^|,)(?:请|麻烦|帮我|能把|可以把)?(?:分开|分别)?(?:看看|查查|列出|列下|告诉我)?(?=[^,]{2,10}$)")
        private val conjunction = Regex("[和与跟、]")
        private val negative = Regex("不是|不要|而非|还是|或者|只问|只要|不含|除了|以及|三种|三个|三项")
        private val separator = Regex("[的,。:;?!\\s]|分别|各自|对比(?:一下|下)?|比较(?:一下|下)?|请列出|列出|想寄")
        private val rightBoundary = Regex("一[节课份条个张]|转成|烧成|[的,。:;?!\\s]|分别|各|都|每|用的|是什么|是几|哪|多少|怎么|如何|有何|要多")
        private val leftHan = Regex("\\p{IsHan}{2,}$")
        private val han = Regex("\\p{IsHan}+")
        private val rightHan = Regex("^\\p{IsHan}{2,}")
        private val compoundLeft = Regex("[a-z][a-z0-9_.+:/-]*\\s+[a-z0-9][a-z0-9_.+:/-]*$")
        private val compoundRight = Regex("^[a-z][a-z0-9_.+:/-]*\\s+[a-z0-9][a-z0-9_.+:/-]*")
        private val id = Regex("[a-z0-9][a-z0-9_.+:/-]*")
        private val preface = Regex("^(?:咱们|我们|我要|我想|要住|给我|给|想对照一下|比比|问下|请问|请把|帮我|告诉我|能把|麻烦|请|把|列全|查一下|列出|对照下|对比下|对比|比较|关于)+")
        private val promptWords = Regex("捋一下|分别|各自|各|都|请问|什么|多少|多久|哪[个种款里儿天]?|几[点号个]?|怎么|如何|两个|两场|两种|[的呀吗是在用]")
        private val attribute = Regex("^的(\\p{IsHan}{2,8}?)(?=分别|各|[,:?]|是|要|多[少久]|几[点天个])")
        private val useNoun = Regex("用(?:什么|哪种|哪款)(\\p{IsHan})(?=来着|[啊呀呢吗?,。!]|$)")
        private val actionWord = Regex("(?:分别|各自|各)(?:要|得|该)?([发放交送寄贴挂存借还])(?:到|在|给|往|哪|多|几)")
        private val elapsed = Regex("[0-9一二三四五六七八九十百两半](?:个)?(?:天|工作日|小时|分|秒|周|月)")
        private val duration = Regex("多长|总时长|全长|总长|多久|几天|几小时")
        private val useMaterial = Regex("(?:各自|各|分别)用(?:什么|哪种|哪款)(?:材料|材质|面料|原料)")
        private val request = Regex("^(?:给我|帮我|请|先|麻烦).{0,12}(?:单|吧|一下|看看|说说|列出)[,。]")
        private val sharedProperty = Regex("^([\\p{IsHan}]{2,6}?)(?=分别|各自|各[是有为]|[,:])")
        private fun pairs(text: String) = han.findAll(text.replace(promptWords, " "))
            .flatMap { it.value.windowed(2).asSequence() }.toSet()

        private val clauseBreak = Regex("[，,；;？?。]|以及|并且|还有|和")
        private val interrogative = Regex("什么|多少|多久|哪|几[点天个人本份号]|谁|何时|怎么|如何|是否|能不能|多[长重高宽深厚]")

        private fun clauseParts(text: String): List<String> {
            // Names, titles and model codes remain atomic, including punctuation.
            val stack = ArrayDeque<Char>()
            val closes = mapOf('“' to '”', '「' to '」', '‘' to '’', '《' to '》', '(' to ')', '（' to '）', '"' to '"')
            val masked = text.toCharArray()
            for ((i, c) in text.withIndex()) {
                if (stack.lastOrNull() == c) { masked[i] = 'x'; stack.removeLast(); continue }
                if (c in closes) { stack.addLast(closes.getValue(c)); masked[i] = 'x'; continue }
                if (stack.isNotEmpty()) masked[i] = 'x'
            }
            val parts = mutableListOf<String>()
            var start = 0
            for (join in clauseBreak.findAll(String(masked))) {
                val left = text.substring(start, join.range.first).trim()
                // A conjunction inside a name is not a separator. In particular,
                // never turn 和平书屋 into 平书屋 by discarding an empty prefix.
                if (join.value == "和" && !completeClause(left)) continue
                left.takeIf(String::isNotEmpty)?.let(parts::add)
                start = join.range.last + 1
            }
            text.substring(start).trim().takeIf(String::isNotEmpty)?.let(parts::add)
            if (stack.isNotEmpty() && parts.size > 1) return parts + ""
            return parts
        }

        private fun completeClause(text: String): Boolean {
            if (text.length !in 4..96 || !interrogative.containsMatchIn(text)) return false
            val content = text.replace(preface, "").trim()
            if (Regex("^(?:其|它|他们|它们|这个|那个|还有|以及|并且|的|多少|多久|谁|哪)").containsMatchIn(content)) return false
            // A property-only continuation cannot inherit a previous subject.
            val named = Regex("^.{2,48}?(?:实验室|工作室|车站|书屋|影院|工坊|画廊|营地|图书馆|博物馆|中心|出版社|剧院|服务|组件|餐厅|录音室|资料室|书店|客运|纸坊|编辑器|社)(?=.{2,})")
            val possessive = content.indexOf('的').let { it >= 2 && it < content.lastIndex - 2 }
            // A named item can omit 的: 青石背包重量是多少 is still complete.
            // Keep compound property heads atomic so 电池容量 alone cannot invent
            // an item called 电池. This is a bounded grammar, not coreference.
            val bare = Regex("^([\\p{IsHan}a-z0-9_-]{2,32}?)(电池容量|放映机分辨率|借书期限|重量|容量|分辨率|票价|价格|押金|保证金|租金|功率|长度|宽度|高度|期限)(?:是|为)?(?:多少|多久|多长|几天|几小时)[?？]?$", RegexOption.IGNORE_CASE).matchEntire(content)
            val item = bare?.groupValues?.get(1)
            val namedItem = item != null && item !in setOf("电池", "主机", "放映机", "物品", "商品", "这个", "那个", "它的", "他们", "它们")
            val relation = RecallRelation.forQuery(content) != null
            return (relation || possessive || named.containsMatchIn(content) || namedItem) && RecallLens.forQuery(text) != null
        }

        /** Recognized unsupported compounds must not become broad single-query recall. */
        fun rejectsCompound(text: String): Boolean {
            val parts = clauseParts(text)
            val asks = parts.count { interrogative.containsMatchIn(it) }
            val legacyPair = asks == 1 && parts.size == 3 && enumeration.containsMatchIn(text) &&
                conjunction.findAll(text).count() == 1 && Regex("[，,]").containsMatchIn(text) &&
                !Regex("[；;]").containsMatchIn(text)
            val recognized = parts.size >= 2 && (asks >= 2 || parts.size >= 3 && asks >= 1 && !legacyPair)
            return recognized && (text.length > 240 || parts.size !in 2..4 || parts.any { !completeClause(it) })
        }

        private fun clauses(text: String): RecallCoverage? {
            // Split only complete interrogative clauses. Bare coordinated nouns
            // still use the scope planner; do not invent an omitted subject.
            val parts = clauseParts(text)
            if (parts.size !in 2..4 || parts.any { !completeClause(it) }) return null
            return RecallCoverage(emptyList(), false, emptySet(), emptyList(), emptySet(),
                null, null, null, parts, false, explicitClauses = true)
        }

        fun plan(text: String): RecallCoverage? {
            if (text.length !in 5..240 || rejectsCompound(text)) return null
            clauses(text)?.let { return it }
            if (text.length > 72 || !enumeration.containsMatchIn(text) || negative.containsMatchIn(text)) return null
            val join = conjunction.findAll(text).singleOrNull() ?: return null
            val left = text.substring(0, join.range.first).trimEnd()
                .replace(aside) { if (it.value.startsWith(',')) "," else "" }
            val right = text.substring(join.range.last + 1).trimStart()
            val leftModel = compoundLeft.find(left)
            val rightModel = compoundRight.find(right)
            val compound = leftModel != null && rightModel != null &&
                (leftModel.value.substringBefore(' ') == rightModel.value.substringBefore(' ') ||
                    leftModel.value.last().isDigit() && rightModel.value.last().isDigit())
            val a = if (compound) leftModel else id.findAll(left).lastOrNull()?.takeIf { it.range.last == left.lastIndex }
            val b = if (compound) rightModel else id.find(right)?.takeIf { it.range.first == 0 }
            if ((a == null) != (b == null)) return null
            val first: String
            val second: String
            if (a != null && b != null) {
                first = a.value
                second = b.value
            } else {
                val lhs = leftHan.find(separator.split(left).last())?.value ?: return null
                val rhs = rightHan.find(rightBoundary.split(right, limit = 2).first())?.value ?: return null
                // With no left boundary, infer a short parallel suffix, not the entire subject.
                val separate = lhs != left && separator.containsMatchIn(left)
                val size = minOf(lhs.length, rhs.length)
                if (size > 8) return null
                val tail = if (separate && lhs.length <= 8) lhs else lhs.takeLast(size)
                first = if (!separate && tail.length >= 5 && tail.first() in "馆社店站院厂场校" &&
                    tail.drop(1).startsWith("普通")) tail.drop(1) else tail
                second = if (rhs.length - first.length >= 2 && first.last() == rhs[first.lastIndex] &&
                    first.last() != rhs.last()) rhs.take(first.length) else rhs
            }
            if (first == second || first.length > 24 || second.length > 24) return null
            val before = left.dropLast(first.length).trimEnd().trimEnd('的').replace(request, "").replace(preface, "")
            val after = right.drop(second.length).trimStart()
            // E.g. 春季训练/冬季训练. Require the common activity, but allow intervening particles.
            val suffix = if (a == null) first.commonSuffixWith(second).takeIf {
                it.length >= 2 && minOf(first.length, second.length) - it.length >= 2
            }.orEmpty() else ""
            val scopes = listOf(first, second).map { it.removeSuffix(suffix) }.let { pair ->
                // A shared measure can be written right after the second mode.
                if (!compound && pair[1].endsWith("续航") && pair[1].length >= 4 && duration.containsMatchIn(after))
                    listOf(pair[0], pair[1].dropLast(2)) else pair
            }
            if (a == null && (scopes[0] in scopes[1] || scopes[1] in scopes[0])) return null
            val shared = pairs("$before $suffix $after")
            val ids = id.findAll("$before $after").map { it.value.trimEnd('.') }.toSet()
            if (shared.isEmpty() && ids.isEmpty()) return null
            val topic = separator.split(before.trimEnd(',', ':', '?', '。')).filter { it.length >= 2 }
                .takeWhile { !enumeration.containsMatchIn(it) }.map { pairs(it) }.filter { it.isNotEmpty() }.take(2)
            val explicit = attribute.find(after)?.groupValues?.get(1)
            val prop = when {
                suffix.isNotEmpty() -> suffix
                explicit == "末班车" || explicit == "首班车" -> explicit.dropLast(1)
                explicit?.startsWith("头班") == true -> "首班"
                explicit != null -> explicit
                compound -> null
                else -> sharedProperty.find(after.removePrefix("用的"))?.groupValues?.get(1)?.takeUnless {
                    enumeration.containsMatchIn(it) || it.startsWith("都") || it.startsWith("每") || it.startsWith("能")
                }
            }
            val action = if (useMaterial.containsMatchIn(text)) "用" else actionWord.find(text)?.groupValues?.get(1)
            val questions = listOf(first, second).map { item ->
                "$before $item $after".replace(enumeration, "").trim()
            }
            return RecallCoverage(scopes, a != null, ids, topic, shared, prop,
                useNoun.find(text)?.groupValues?.get(1), action, questions, duration.containsMatchIn(text))
        }

        // Fixed messages only: user input and memory content never become prompt instructions.
        fun warning(mask: Int, count: Int = 2): String {
            require(count in 2..4)
            if (count > 2) {
                val missing = (0 until count).filter { mask and (1 shl it) == 0 }
                if (missing.isEmpty()) return ""
                return missing.joinToString("") { "第${listOf("一", "二", "三", "四")[it]}项缺少完整记录。" } +
                    "只答有据的项，明确标出缺项，不得套用其他项的值。\n"
            }
            return when (mask) {
            3 -> ""
            1 -> "第二项缺少完整记录。只答有据的项，明确标出缺项，不得套用另一项的值。\n"
            2 -> "第一项缺少完整记录。只答有据的项，明确标出缺项，不得套用另一项的值。\n"
            else -> "两项均缺少完整记录。说明证据不足，不要推断或套用。\n"
        }
        }
        fun reserve(count: Int) = (0 until (1 shl count)).maxOf { warning(it, count).toByteArray().size }
        val reserve = reserve(2)
    }

    /** Normalize only the local scoring copy. A code is never matched as a prefix. */
    fun evidence(body: String): IntArray? {
        if (explicitClauses) return IntArray(questions.size) { 1 }
        val ids = if (models || commonIds.isNotEmpty()) id.findAll(body).map { it.value.trimEnd('.') }.toSet() else emptySet()
        if (!ids.containsAll(commonIds)) return null
        val text = if (property == "末班" || property == "首班") body.replace("最后一班", "末班")
            .replace("第一班", "首班").replace("头班", "首班") else body
        val equivalent = when (property) {
            "工期", "时长", "期限" -> asksDuration && elapsed.containsMatchIn(text)
            "取件周期" -> elapsed.containsMatchIn(text) && ("可取" in text || "取件" in text)
            "收起来" -> "收纳" in text || "打包" in text
            "主题" -> "围绕" in text && "展开" in text
            "押金" -> "保证金" in text
            "保证金" -> "押金" in text
            "手工费", "人工费" -> "人工费" in text || "手工费" in text || "工钱" in text
            else -> false
        }
        val propertyPresent = property == null || property in text || equivalent ||
            property.length >= 4 && property.all { it in text } && pairs(property).count { it in text } >= 2
        if (!propertyPresent || noun != null && noun !in text) return null
        // With a shared subject before the comma, do not allow a different
        // product sharing only the organisation or a two-character prefix.
        if (!models && topic.any { part -> part.size >= 3 && part.last() !in text &&
                part.last().last() !in text && part.last().first() in text && part.last().last() in "毯卡书课报单证票瓶包件档柜镜箱班" }) return null
        val matches = scopes.map { scope ->
            when {
                models -> {
                    val parts = id.findAll(scope).map { it.value }.toList()
                    if (parts.size == 1) scope in ids else id.findAll(text).windowed(parts.size).any { tokens ->
                        tokens.map { it.value } == parts && text.substring(tokens.first().range.last + 1, tokens.last().range.first).isBlank()
                    }
                }
                scope in text -> RecallLens.matchesOrdinal(scope, text)
                scope.length >= 3 && scope.endsWith("件") && scopes.all { it.endsWith("件") } -> scope.dropLast(1) in text
                scope.endsWith("人款") -> scope.dropLast(1) in text
                scope == "单次租" -> "租用一次" in text || "按次" in text
                scope == "按月租" -> "月租" in text || "每月" in text
                scope == "按季租" -> "季租" in text || "每季" in text
                scope == "纸刊" -> "纸质版" in text || "印刷版" in text
                scope == "电子刊" -> "电子版" in text || "数字版" in text
                scope == "平日" -> "工作日" in text
                scope == "上山" && property in listOf("末班", "首班") -> "上行" in text
                scope == "下山" && property in listOf("末班", "首班") -> "下行" in text
                else -> false
            }
        }
        if (!matches[0] && !matches[1]) return null
        val hit = shared.filterTo(mutableSetOf()) { pair ->
            pair in text || (pair.endsWith('子') && pair.first() in text) ||
                (pair.endsWith('课') && pair.first() in text && '课' in text)
        }
        if (hit.isEmpty() && commonIds.isEmpty()) return null
        if (topic.any { part -> part.count { it in hit } < minOf(part.size, maxOf(2, (part.size + 1) / 2)) }) {
            // A complete model name plus independent topic evidence may survive filler around the name.
            if (!models || hit.size < 2 || topic.none { part -> part.first() in hit }) return null
        }
        val coverage = hit.flatMapTo(mutableSetOf()) { it.toList() }.size
        var rank = 1 + coverage * 8
        if (action != null && action in text) rank++
        if (asksDuration && ("全长" in text || "总时长" in text || "全程" in text)) rank++
        return IntArray(2) { side ->
            val proximity = noun?.let {
                MemoryRecall.attributeBonus(text, setOf(scopes[side].takeLast(2)), it)
            } ?: 0
            // A noun attached to an intervening component is not a property
            // of the named item. Only particles / the use verb may intervene.
            if (!matches[side] || noun != null && proximity < 3) 0 else rank + proximity
        }
    }
}
