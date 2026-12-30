package com.openminis.app.data.repository

/** Optional, request-local scorer. Receives no file handles, scope IDs, stored labels or timestamps. */
internal fun interface RecallSimilarity {
    fun scores(query: String, records: List<String>): FloatArray
}

/** Constraints derived once from a short Chinese question. Scores never override a contradiction. */
internal class RecallLens private constructor(private val query: String) {
    companion object {
        const val LIMIT = 8
        private val asks = Regex("[?？]|什么|多少|多久|哪里|哪儿|几点|几天|何时|谁|哪[款家天位个种项]|多[长厚高深重宽]|分别|各(?!种|类|地|位)|列出|对比|对照|比较|都给我说|都报")
        private val han = Regex("\\p{IsHan}+")
        private val title = Regex("《([^《》]{1,32})》")
        private val serial = Regex("[a-z0-9][a-z0-9_.+:/-]*")
        private const val DIGIT = "[零〇一二两三四五六七八九十百千万亿0-9]"
        private val genericCount = Regex("一[组队]|两[组队期档区班]")
        private val namedItem = Regex("(?:叫做|叫|名为)([\\p{IsHan}]{2,8}?)的")
        private val ordinalBoundary = Regex("(?<!$DIGIT)(?<![a-z])(?:第)?$DIGIT{1,12}(?:号楼|号线|号机|号车|号门|号仓|号店|号房|号柜|号口|楼|栋|层|单元|车间|期|组|队|版|区|路|班|幕|章|册|档|代|轮车)")
        private val weekday = Regex("(?:周|星期|礼拜)([一二三四五六日天])")
        private val noise = Regex("这学期|本学期|[这本]周(?=[一二三四五六日])|在用|同样开在|同样|每周|按现在的安排|我要给|我得给|做|租|我那把|我在|我去|比比|帮忙|想对照一下|对照一下|看看|帮我查|请查|查询|参加|我说的是|请问|我报了|我那张|我在用|查一下|问下|帮我|给我|想给|看看|到底|究竟|这届|这轮|当前|这次|现在|这期|本次|去年|今年|那款|那台|那个|那件|那张|那套|那种|那家|这款|这个|这台|上次|下次|什么时候|什么|多少|多久|怎么|哪个|哪里|哪儿|可不可以|可以|最多|最少|分别|各自|请把|[的在我去给把从是了和与跟要请到得有用]")
        private val qualified = Regex("(?:(?:哪种|什么|哪款)([\\p{IsHan}])(?=[?,。!呀呢啊]|$))")
        // Equivalent names only within one dimension. Different dimensions are conjunctive.
        private val exclusive = listOf(
            listOf("人工费|手工费|工钱|工时费|劳务费", "材料费|物料费|配件费"),
            listOf("押金|保证金", "租金|租费", "订金|定金"),
            listOf("截止|截至|最晚|最迟|结束报名|停止报名|关闭报名", "开始报名|开放报名|报名开始|报名开放"),
            listOf("首班|第一班", "末班|最后一班"), listOf("首重", "续重", "限重"),
            listOf("周末", "工作日|平日"), listOf("上次|上一次|最近一次", "下次|下一次"),
            listOf("成人|成年", "儿童|孩子|少儿|小孩", "少年"),
            listOf("离线|脱机|断网", "联网|在线"), listOf("正式环境|生产环境", "预发环境", "测试环境", "开发环境"),
            listOf("入场|进场|入场口|入口", "散场|出场|出口|离场"),
            listOf("入门|初级|初阶", "进阶|高级"), listOf("上午|早市|早间", "下午", "晚上|夜间|晚市|夜里", "中午|午市|午间"),
            listOf("夜间|晚上|夜里", "白天|日间"), listOf("纸质|纸本", "电子稿|电子版|电子件"),
            listOf("首播", "重播"), listOf("宅配|送到家", "自提"), listOf("看台", "内场"),
            listOf("上限|至多|最多", "下限|至少|最少"), listOf("上行", "下行"),
            listOf("春季", "秋季", "冬季", "夏季"), listOf("上册", "下册"),
            listOf("长柄", "短柄"), listOf("前端", "后端"), listOf("导入", "导出"),
            listOf("月卡", "季卡", "年卡", "次卡"), listOf("不含早", "含早餐|含双早"),
            listOf("大包间", "小包间"), listOf("南口", "北口", "东口", "西口"),
            listOf("靠过道|靠走道", "靠窗"), listOf("过夜|一夜|每晚|夜里", "白天|日间"),
            listOf("下载", "上传"), listOf("发车|出发", "到达|到站"),
        ).map { group -> group.map(::Regex) }
        private val fields = listOf(
            "手工费|人工费|工钱|工时费|劳务费" to "人工费|工时费|手工费|工钱|劳务费",
            "押金|保证金" to "押金|保证金", "材料费|物料费" to "材料费|物料费|配件费",
            "几点|几时" to "(?:$DIGIT|半)[点时:：]|午时|早晨|中午|夜里|凌晨|傍晚|晚上|下午|上午|清晨",
            "星期几|周几|哪天|几号(?![楼车线门柜口])|几月|日期(?:是|在|为)?(?:哪|几|多少|[?]|$)" to "(?:星期|礼拜|周)[一二三四五六日天]|$DIGIT[号日月]|今天|明天|昨天|前天|明日|下月|[0-9][-/][0-9]",
            "多少钱|几元|几块钱|票价|单价|多少元" to "元|块钱|${DIGIT}块|免费|免收|[¥￥$]|人民币|usd|rmb",
            "几天|多少天|多少个?工作日|多少日" to "(?:$DIGIT|半|多)个?(?:工作日|自然日|天|日|周|月|年)|小时|星期|礼拜|不限期|永久",
            "多久|多长时间|几个?钟头|几小时|几分钟|多少分钟|多少小时|多少秒|间隔多长" to "(?:$DIGIT|半|多)(?:个?半|个)?(?:小时|钟头|时|分|秒|天|日|周|星期|工作日|月|年|刻钟|ms|h\\b|s\\b)|不限时|永久|立即|随时",
            "什么格式|哪种格式|文件格式|格式是什么" to "格式|(?<![a-z])(?:csv|jsonl?|xml|xlsx?|pdf|png|jpe?g|svg|webp|gif|txt|docx?|md|mov|mp[34]|wav|zip|tar|aac|flac)(?![a-z])|[a-z]{2,6}文件",
            "多重|重量是多少|多少公斤|几公斤" to "(?:$DIGIT|半)(?:千克|公斤|克|吨|斤|kg|g)",
            "几公里|多少公里|多少米|多宽(?!.*像素)|多高(?!.*(?:率|频|分辨))|多少厘米|米数" to "(?:$DIGIT|半)(?:公里|千米|厘米|毫米|米|尺|寸|km|m|cm|mm)",
            "几本|多少本" to "(?:$DIGIT|半)[本册]|不限量", "多少字|几字" to "$DIGIT[万千百]?字",
            "几[个名位]?人(?![民工])|几个孩子|多少[个名位]?人(?![民工])" to "$DIGIT(?:个?人|名|位|个孩子)|人数|不限人",
            "几个?袋|多少袋" to "$DIGIT[小大]?袋", "几分(?!钟)" to "(?:$DIGIT|半)分(?!钟)",
            "多少度|几度|最高温度|最低温度|温度(?:是|在|为)?(?:几|多少|[?]|$)" to "(?:$DIGIT|零下)[摄氏华氏]*度|[°℃℉]",
        ).map { Regex(it.first) to Regex(it.second) }
        private val enumerates = Regex("对照|分别|各自|各(?!种|类|地|位)|列出|比较|对比|都报|都说|又是|又用")
        private val unpriced = Regex("另计|另算|未定|待定|未公布|未确定|另行通知")
        private val durationWords = Regex("时间|多久|几天|多少天|什么时候|几点|多长|多少分钟")
        private val instances = Regex("(?:$DIGIT|半)(?:个?半|个)?(?:天|小时|分钟|分半|秒|周|工作日|月|年)")
        private val calendar = Regex("$DIGIT[号日月点时:]|(?:周|星期|礼拜)[一二三四五六日天]|明天|今天|昨天|今晚|上午|中午|下午|晚上|明日|次日|待定|未定")
        private val strictTime = Regex("什么时候|何时")
        private val person = Regex("谁|哪位")
        private val interval = Regex("隔多久|多久.{0,5}一次|间隔")
        private val length = Regex("多长(?!时间)")
        private val measure = Regex("(?:$DIGIT|半)(?:公里|[毫厘千公]?米|尺|寸|英寸|[kcm]?m)")
        private val route = Regex("从([\\p{IsHan}]{2,6}?)(?:坐|乘|到|去|发往|开往|前往)[^,。?]{0,10}?(?:去|到|前往|开往)([\\p{IsHan}]{2,6})(?=[,。?]|$)")
        private val action = listOf(
            "多少个?孩子|几个孩子" to "(?:$DIGIT[个名位]?(?:小孩|儿童|孩子)|(?:小孩|儿童|孩子).{0,9}$DIGIT[个位名])",
            "采一次样|采样间隔" to "采集|采样|取样", "无字幕" to "无字幕|不带字幕|没有字幕",
            "空车|空篮|自重" to "空重|自重|空车|空篮|不装|空载|净重",
            "校准|校验|标定" to "校准|校验|标定", "哪种证书|什么证书" to "(?:发|领|拿|得|授|获).{0,14}证书",
            "最亮|最高亮度" to "最亮|最高亮度|高亮", "领取|领到" to "领|取|发放",
            "低亮|最低亮度" to "低亮|最低亮度|微光", "开演" to "开演|开场|演出开始",
            "谁译|谁翻译" to "译",
            "末班|最后一班" to "最后一班|末班", "首班|第一班" to "第一班|首班",
        ).map { Regex(it.first) to Regex(it.second) }
        private val requiredNouns = setOf("月卡", "季卡", "年卡", "单程", "返程", "主骨", "成人", "儿童", "退款", "退票", "最高", "最低")
        private val subtopic = Regex("最后一班|第一班|开演|检票|交付|试讲|首重|续重|保管|寄存|校准|上限|下限|译者|入口|出口|开幕式|验收|发版|发布|报名|截止|开场|限时|留存|转录|导出|接收|出土|入场|借阅|申请|开始|结束|工作日|开通|付款|退款|更新|归还|取件|寄件|押金|保养|长度|宽度|重量|白天|夜间")

        fun forQuery(text: String): RecallLens? = if ((text.length in 5..96 || text.length == 4 && RecallRelation.forQuery(text) != null) && han.containsMatchIn(text) &&
            asks.containsMatchIn(text) && !text.contains('\n')) RecallLens(text) else null

        private fun identifiers(text: String) = serial.findAll(text).map { it.value.trimEnd('.') }.toSet()
        fun matchesOrdinal(scope: String, body: String): Boolean = tags(body).containsAll(tags(scope))
        private fun tags(text: String) = ordinalBoundary.findAll(text).filterNot { genericCount.matches(it.value) }.map { it.value.removePrefix("第").replace('两', '二') }.toSet()
        private fun days(text: String) = weekday.findAll(text).map { it.groupValues[1].replace('天', '日') }.toSet()
    }

    private val relation = RecallRelation.forQuery(query)
    private val price = RecallPrice.forQuery(query)
    val frame = RecallEvidence(query)
    private val list = enumerates.containsMatchIn(query)
    private val titles = title.findAll(query).map { it.groupValues[1] }.toSet()
    private val ids = identifiers(query)
    private val numbers = tags(query.replace("这一期", "本期").replace("停一期", "暂停"))
    private val dates = days(query)
    private val attribute = qualified.find(query)?.groupValues?.get(1)?.takeUnless { list || it == "字" }
    private val expected = (fields + action).filter { it.first.containsMatchIn(query) }.map { it.second }
    private val dimensions = exclusive.mapNotNull { group ->
        val chosen = group.singleOrNull { it.containsMatchIn(query) } ?: return@mapNotNull null
        chosen to group.filterNot { it === chosen }
    }
    private val words = han.findAll(query.replace(noise, " ")).map { it.value }.filter { it.length >= 2 }.toList()
    private val key = words.firstOrNull { !weekday.matches(it) && !subtopic.matches(it) }.orEmpty().take(5)
    private val grams = words.flatMap { it.windowed(2) }.toSet()
    private val concepts = subtopic.findAll(query).map { it.value }.toSet()
    private val named = namedItem.find(query)?.groupValues?.get(1)
    private val whenAsked = strictTime.containsMatchIn(query)
    private val howLong = length.containsMatchIn(query)
    private val repeat = interval.containsMatchIn(query)
    private val countable = expected.isNotEmpty() || whenAsked || howLong
    private val targetPerson = person.containsMatchIn(query)
    private val trip = route.find(query)?.groupValues
    private val tail = words.lastOrNull()?.takeIf { it.length in 2..5 && !subtopic.matches(it) }
    private val contextual = listOf("位置", "地点", "负责人", "保管", "校准", "免费", "借书", "暂停", "借阅", "替换", "期限", "生效", "每次", "最迟", "上限", "顺序", "时间", "每周").any { it in query }

    /** Explicit titles, codes and numbered objects are atomic. Multiple alternatives are checked by the pair planner. */
    fun accepts(body: String, paired: Boolean = false): Boolean {
        if (relation != null && relation.inspect(body.trim().trimEnd(';', '；').trimEnd()) == null) return false
        if (ids.isNotEmpty() && !paired && !identifiers(body).containsAll(ids)) return false
        if (titles.isNotEmpty() && (if (list && titles.size > 1) titles.none { it in body } else titles.any { it !in body })) return false
        if (trip != null && body.indexOf(trip[2]) >= 0 && body.indexOf(trip[1]) > body.indexOf(trip[2])) return false
        if (named != null && (named !in body || (named + "系列" !in body && body.substringAfter(named).take(3).endsWith("系列")))) return false
        if (numbers.isNotEmpty() && !supports(numbers, tags(body))) return false
        if (dates.isNotEmpty() && !supports(dates, days(body))) return false
        val measuredBody = body.replace(Regex("(?<=[0-9])\\s+(?=[a-z])"), "")
        // Exact relation proof already validates the complete quantity dimension,
        // including mg/毫克; generic shape hints must not narrow that grammar.
        if (relation == null && expected.any { !it.containsMatchIn(measuredBody) }) return false
        if (whenAsked && !calendar.containsMatchIn(body) && !instances.containsMatchIn(body)) return false
        if (howLong && !instances.containsMatchIn(body) && !measure.containsMatchIn(measuredBody)) return false
        if (countable && unpriced.containsMatchIn(body) && !durationWords.containsMatchIn(query)) return false
        if (attribute != null && attribute !in body) return false
        if (!list && countable && words.any { it.length in 2..4 && it in requiredNouns && it !in body }) return false
        if (dimensions.any { (want, other) -> !want.containsMatchIn(body) && other.any { it.containsMatchIn(body) } }) return false
        // Exact whole-subject relation proof is stronger than the generic
        // one-character near-name heuristic (which includes question words).
        return relation != null || price?.inspect(body) != null || named != null && named in body || !nearMiss(body)
    }

    private fun supports(want: Set<String>, found: Set<String>) = if (list && want.size > 1) want.any { it in found } else found.containsAll(want)

    // A shared generic suffix is not a name. Detect a one-character substitution in a
    // contiguous subject, even if the rest of the question is an excellent match.
    private fun nearMiss(body: String): Boolean {
        if (key.length < 2 || key in body || key.take(2) in body && key.length < 4) return false
        // The qualifier may precede a rephrased activity, e.g. a two-character brand
        // followed by different product descriptions. A matching category alone is not a brand.
        if (key.length >= 3 && key.take(2) !in body && body.take(4).startsWith(key.take(1)) &&
            key.drop(2).take(2).let { it.length == 2 && it in body }) return true
        if (key.length == 2) return key !in body && words.size >= 2 &&
            body.indices.take(7).any { i -> i < body.lastIndex && body[i] == key[0] && body[i + 1] != key[1] &&
                words.drop(1).any { it.take(2) in body } }
        for (i in 0..body.length - key.length) {
            if (body[i] != key[0] && body[i + 1] != key[1]) continue
            var mismatch = -1
            for (j in key.indices) {
                if (key[j] == body[i + j]) continue
                if (mismatch >= 0) { mismatch = -2; break }
                mismatch = j
            }
            if ((mismatch in 0..1 && key.take(2) !in body) || (mismatch == 2 && key.length >= 4 && key.take(3) !in body)) return true
        }
        return false
    }

    // Independent of labels, record positions and memory timestamps. A dense match alone
    // can never nominate a record. A weak query prefix is not a second source of evidence.
    fun support(body: String): Int {
        if (grams.size < 2 || body.length > 128) return 0
        val shared = grams.filter { it in body }
        val count = shared.flatMapTo(mutableSetOf()) { it.toList() }.size
        if (count < 4 || shared.size * 5 < grams.size) return 0
        if (key.length >= 2 && key.take(2) !in body && titles.isEmpty() && ids.isEmpty()) return 0
        if (count <= key.length && !countable && ids.isEmpty() && titles.isEmpty()) return 0
        return count
    }

    /** Only supplement a missing or single weak match. Never remove a lexical leader.
     * A missing or malformed model score falls back to exactly the lexical result. */
    fun select(raw: String, candidates: List<String>, lead: String?, scorer: RecallSimilarity): List<Int> {
        if (candidates.size !in 1..LIMIT || lead != null && (lead !in candidates || candidates.size == 1)) return emptyList()
        val base = candidates.map { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT) }
        val features = base.map { support(it) to specificity(it) }
        val pivot = candidates.indexOf(lead)
        if (pivot >= 0 && features.indices.none { it != pivot && features[it].second >= features[pivot].second - (if (repeat || list) 2 else 0) }) return emptyList()
        val scores = try {
            scorer.scores(raw, candidates)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (_: Exception) {
            return emptyList()
        } catch (_: LinkageError) {
            return emptyList()
        }
        if (scores.size != candidates.size || scores.any { !it.isFinite() || it !in -1f..1f }) return emptyList()
        val ranked = scores.indices.sortedByDescending { scores[it] + features[it].first * .008f + features[it].second * .015f }
        val first = if (pivot >= 0) pivot else ranked.first()
        if (pivot < 0 && (scores[first] < .76f || !countable && features[first].first < 6 ||
                features[first].first < 6 && !contextual && scores[first] < .82f)) return emptyList()
        val head = if (pivot < 0) listOf(first) else emptyList()
        val (extent, specific) = features[first]
        val second = ranked.firstOrNull { i ->
            val (hit, detail) = features[i]
            i != first && trip == null && scores[i] >= .74f && scores[i] >= scores[first] - .068f &&
                hit >= extent - 4 && detail >= specific - (if (repeat || list) 2 else 0) &&
                (list || countable || contextual || titles.isNotEmpty()) &&
                grams.count { it in base[first] && it in base[i] } >= 3
        } ?: return head
        return head + second
    }

    /** Rank evidence of the attribute rather than the most repetitions of the entity name. */
    fun specificity(body: String): Int {
        var score = 0
        if (key.length >= 2 && key.take(2) in body) score += 2
        if (key.length >= 3 && key.take(3) in body) score += 2
        for (term in concepts) if (term in body) score += 2
        for ((wanted, _) in dimensions) if (wanted.containsMatchIn(body)) score += 2
        if (!list && tail != null && tail in body && countable) score += 2
        if (targetPerson && ('由' in body || "负责" in body || "承接" in body || '译' in body)) score++
        if (repeat && ("每" in body || "间隔" in body || "一次" in body || "相隔" in body)) score += 3
        if (howLong && measure.containsMatchIn(body) && ("最长" in query || "长度" in query || "多长" in query) && '长' in body) score++
        return score
    }
}
