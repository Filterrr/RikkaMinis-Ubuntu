package com.openminis.app.data.repository

/** Evidence local to one short question. Never use overlap to supply a missing
 * unit, object, or action from a *different* line. No text here is injected. */
internal class RecallClaim(private val query: String, foldedQuery: String, private val listing: Boolean) {
    companion object {
        private const val N = "[0-9零〇一二两三四五六七八九十百千万亿半]+"
        private val day = Regex("(?:$N[年/-])?$N[月/-]$N[日号]?|$N[日号]|(?:星期|周|礼拜)[一二三四五六日天]")
        private val quantity = Regex("(?:零下|负)?$N(?:[.:点]$N)?(?:个半|个)?(?:工作日|自然日|星期|小时|分钟|毫秒|秒钟|刻钟|厘米|毫米|公里|千克|公斤|毫升|千瓦|摄氏度|万元|毫安时|课时|像素|[年月日号周天晚时点分秒元角块折度米升吨克斤页张人本行件次名份位条个轮盏组台%]|[kmg]b)")
        private val previous = Regex("原先|原来|最初|此前|曾经|旧(?:规|版|合同|标准|价格|政策|方案|通知|电池|型号)|以前|去年|往年|上(?:次|回|学期|季度|季|一?[期届轮])|(?:改版|调整|更新|翻新|变更|搬迁)前|换下来的")
        private val tentative = Regex("拟(?:定为|将|于|调整|改为)|计划(?:把|将|调整|改为)|提议|备选方案|暂定|尚未|未(?:公开|发布|敲定|核准)|有待|仅为建议|征求意见|未生效|试行前")
        private val live = Regex("当前|现行|现在|目前|现(?:用|售|有|登记|执行|为)|在用|正在|有效|生效|正式|最新|本(?:学期|月|季|轮|期|届|周|次)|今(?:年|晚)|此次|这(?:学期|次|届|回|轮|期)")
        private val default = Regex("默认|出厂|初始|预设")
        private val latest = Regex("最终|最后换|最后改|后来|现在|目前|当前|新配|最新|改成|换成")
        private val deadline = Regex("最后时限|最晚|最迟|截止|截至|截稿|末班|最后一班|停止受理|不得晚于|最后期限|开放到|受理到|可改到")
        private val bound = Regex("(?:最多|至多|上限|不少于|不得少于|至少|不早于|不晚于|不超过|下限|最少)")
        private val named = Regex("(?:的|这款|那款|这台|那台|那件|叫|名为)([\\p{IsHan}]{3,8}?)(?=的|每|一[袋张份斤桶]|用|有|在|能|要|多[少重长高]|几|[,。?])")
        private val weak = setOf("标准", "安排", "最终", "目标", "今年", "最后", "本届", "现在", "唯一", "每个", "每次", "这次", "那个", "这个", "原来", "位置", "地点", "最多", "截止", "最晚", "统一", "规则", "统一", "指定", "送到", "接走", "单个", "一次", "采一", "寄存", "子里", "院子")
        private val product = Regex("[a-z0-9][a-z0-9+._:/-]*(?:\\s+[a-z0-9][a-z0-9+._:/-]*)+")
        private val token = Regex("[a-z0-9][a-z0-9+._:/-]*")
        private val nameNoise = Regex("多少|什么|哪|怎么|提前|时间|颜色|多久|每|一个|几|次|台|套|[是了我吗]")
        private val roles = Regex("由|负责|交给|交由|联系|找|老师|先生|女士|师傅|主管|经办人|负责人|(?:员|人|者|师|长|裁|审|译|签|编|导|理|制|手)(?:名字)?[为是叫:：]|担任|出自|执笔|签发|主笔|撰写|保管|审批|分发|发给|派发|承办|审核|签字|批准|翻译|主编|导演|作者|绘制|作画|组长")
        private val duration = Regex("多长时间|多久|多少(?:小时|分钟|秒)|几(?:天|小时|分钟|个钟头)")
        private val requiresDate = Regex("哪天|几月|几号(?![楼线店门柜机房车])|日期|星期几|周几")
        private val person = Regex("谁|哪位|哪个人")
        private val limit = Regex("(?:最[低高少多大小早晚长短窄宽]|上限|下限|至多|至少)")

        // Relation-specific gates. Only activate on an explicit cue in the query.
        // An answer about a neighbouring attribute must also fail when it is alone.
        private val fields = listOf(
            "默认" to "默认|出厂|预设|初始|缺省|系统设置",
            "字号" to "字号|[初一二三四五六七八九]号|[0-9](?:磅|pt|px)",
            "原档" to "原档|原件|原始档案",
            "各填|分别填" to "填|内芯|内馅",
            "克重" to "克重|克每平方|g/m|克/平方",
            "分辨率" to "分辨率|[0-9]{3,5}\\s*[x×*]\\s*[0-9]{3,5}|[248]k\\b|[0-9]{3,4}p\\b",
            "像素" to "像素|px", "采样率" to "采样率|[千兆]?赫|[km]?hz",
            "(?:电池|电源).{0,5}容量" to "毫安时|安时|瓦时|mah|wh|ah|容量.{0,5}$N",
            "净重|净含量" to "净重|净含量|净质量", "裤长|衣长|袖长|裙长" to "长|长度",
            "色号" to "色号|色码|颜色编号", "色温" to "色温|开尔文|[0-9]k",
            "船籍|注册地" to "船籍|注册|登记地", "导演" to "导演|执导|导筒",
            "谁画|谁.{0,4}绘制" to "插画|绘制|绘画|手绘|绘图|画师|作画|画家|画笔|画了|绘者", "终审" to "终审|最终审核|最后审核",
            "投稿|截稿" to "投稿|交稿|递交|截稿|收稿", "提交|递交" to "提交|递交|送交|上交|交到|报送|交件",
            "开幕|开场场地" to "开幕|首场|揭幕", "开映|首映" to "放映|开映|首映|开播|首场|开场",
            "开业|开门|开馆" to "开业|开门|开馆|营业|开放", "主裁" to "主裁|裁判长",
            "借(?:一次|书|走|阅|回家).{0,8}(?:多久|多少天|几天)" to "(?<![续预])借(?:书|阅|出|走|回家|期)|外借|可借",
            "登船|上船" to "登船|上船|上客|登艇|登上|载客", "续租|续约" to "续租|续约|延租",
            "(?:多久|何时|几天).{0,5}上门" to "上门|到场|到家|入户|抵达",
            "退房" to "退房|离店|搬出", "退租" to "退租|搬出", "退[款费].{0,10}到账" to "到账|退回|返还|入账",
            "到哪.{0,2}还|还到哪|归还" to "还到|交还|归还|还给|返还|收回|回收",
            "采一回|采一次|采样间隔" to "采样|采集|采一次|采一回|取样",
            "集合|碰头" to "集合|碰头|集结|会合|汇合", "巡检" to "巡检|巡查|例检",
            "请.{0,5}假" to "请假|假期|休假", "起送" to "起送|起配|才送|才配送",
            "最窄" to "最窄|最小宽度|宽度下限", "最宽" to "最宽|最大宽度|宽度上限",
            "井深|有多深|深度是多少" to "深|井底|水底|底部", "控温|目标温度" to "控温|恒温|设定|目标|保持|维持",
            "糖.{0,5}(?:多少|几)克" to "糖", "汤底" to "汤底|汤头|底汤|高汤",
            "主食" to "主食|主餐", "存档" to "存档|归档|档案|原件", "登记" to "登记|注册|挂号|报到|签到",
            "入会" to "入会|办会籍", "参观" to "参观|参访|入馆|观展", "工本费" to "工本费|制卡费|制证费",
            "交完货|交货" to "交货|交付|送达|送货|交出|交完货", "起步" to "起步|起价|首段|起送",
            "及格" to "及格|合格|通过", "比价" to "比价|询价|比较价格", "头采" to "采摘|开采|头采|首采|采收",
            "屏幕|换屏" to "换屏|屏幕|显示屏|液晶屏", "纪要" to "纪要|会议记录",
            "什么.{0,3}熬" to "[用以加]|熬制成|原料|配料", "剪完|剪辑后" to "成片|剪成|剪完|剪辑后|剪辑版|剪好",
            "多少课时|几课时" to "$N(?:个)?课时", "多少克|几克" to "$N(?:千|公|毫)?克|[0-9]g",
            "(?:多少|几)(?:毫升|升)" to "$N(?:毫)?升|[0-9]\\s*m?l",
            "(?:多少钱|几块钱|几元|价钱|价格|售价|怎么收[费?]|[^免]费多少)" to "元|角|块|免费|免收|人民币|[￥¥$]|[0-9]折",
        ).map { Regex(it.first) to Regex(it.second) }
        // Members of a dimension are alternatives, not substrings to vote on.
        private val axes = listOf(
            "实体|电子", "去程|回程", "纸质|电子版", "浅层|深层", "会员|访客", "本季|上季", "白天|夜间",
            "工作日|休息日|周末|节假日", "月租|日租|年租", "第一次|第二次|最后一次",
            "标准|加厚|轻薄", "单面|双面", "短篇|长篇", "春天|冬天|夏天|秋天", "春季|暑期|寒假", "初级|进阶|入门|高级", "外寄|自提", "广播剧|舞台剧|电视剧|电影版", "单袋|整箱", "付费|免费", "出发|返程",
            "单人|双人|三人|四人", "小班|大班|中班", "短款|长款", "内层|外层", "内圈|外圈", "牙科|眼科|外科|内科", "普通舱|贵宾舱|商务舱", "白天|夜里|夜间", "前轮|后轮", "常规|紧急",
            "主墙|侧墙", "开幕|闭幕|收官", "东线|西线|北线|南线", "春季|夏季|秋季|冬季",
            "初诊|复诊", "线上|线下", "桌面版|移动版|网页版", "个人|家庭|团体", "普通|加急|紧急|特快",
            "东区|西区|南区|北区|中区", "单程|往返", "上限|下限", "晨跑|夜跑", "签到|签退",
            "最高|最低", "正式|试用", "成片|预告", "本地预览|网络预览", "本周|上周|下周", "入场|散场", "有线|无线",
        ).map { it.split('|') }
        private val secondary = Regex("押金|保证金|人工费|手工费|材料费|手续费|违约金|登记费|运费|配送费|安装费|保养费|维修费|工本费|加价|加收|另收|服务费|订金|定金|补贴|配件|遥控器|缩略图|预览图|备用机|试听|预告|赠品|附加费")
        private val replacement = Regex("(?:换|更换|换掉|修理|维修|安装|更换了)(?:一[个只对双套片条块次])?([\\p{IsHan}]{2,4}?)(?=要|得|需要|多少钱|收多少|怎么收|花多少|的费用)")
        private val orchard = Regex("摘([\\p{IsHan}])(?=[,。?])")
        private val productTail = Regex("[\\p{IsHan}]{1,6}(?:帽|服|袋|艇|球|线|仪|机|灯|裤|纸|布|版|鞋|靴|笔|卡|用品|设备|手册|配件)(?=要|收|需|最|多少钱|多[少重]|[?,的])")
        private val stems = Regex("([\\p{IsHan}])子")
        private val sideWord = Regex("(?:[上下前后左右里外东西南北大小新老短长薄厚轻重][班款门线型区楼口井靴袖])")
        private val pricing = Regex("多少[钱元]|几元|价格|收费|一天多少钱|怎么收")
        private val filler = Regex("日期|时间|定在|安排|本次|本轮|此次|当前|目前|唯一|担任|正式|规定|现行|有多|现在|是几|哪天|什么时候|有没有|多少|多久|怎么|要不要|能不能|[的哪几是能要有为那这了吗]")
        private val han = Regex("\\p{IsHan}+")
        private val unit = Regex("(?:多少|几)(?:个)?(分钟|小时|毫秒|秒|天|日|元|角|克|米|人|张|份|次|年|课时|像素|页|件|条|本|台|袋|盒|箱|瓶|套|轮|盏|辆|名|位|码|瓦|块|片|支|只|枚|根|趟|行|章|间|班|盆|桶|颗|节|组|斤)")
    }

    data class Row(val terms: Set<String>, val scopes: Set<String>, val values: Set<String>,
                   val current: Boolean, val typed: Boolean, val bounded: Boolean,
                   val stems: Set<Char>, val heads: Set<String>)

    private val activeFields = fields.filter { it.first.containsMatchIn(query) }
    private val expected = activeFields.map { it.second }
    val wantsPast = previous.containsMatchIn(query)
    private val wantsLatest = latest.containsMatchIn(query) && !default.containsMatchIn(query)
    private val wantsDay = requiresDate.containsMatchIn(query)
    private val wantsPerson = person.containsMatchIn(query)
    private val wantsTime = duration.containsMatchIn(query)
    private val wantsDeadline = deadline.containsMatchIn(query) && (wantsDay || "几点" in query || "何时" in query || "什么时候" in query)
    private val typed = wantsDay || wantsTime || wantsPerson || wantsDeadline || expected.isNotEmpty() ||
        limit.containsMatchIn(query) || unit.containsMatchIn(query) || "几点" in query || "哪里" in query || "哪儿" in query
    private val isPrice = pricing.containsMatchIn(query)
    private val compounds = product.findAll(query).map { token.findAll(it.value).map { t -> t.value }.toList() }.toList()
    private val names = named.findAll(query).map { it.groupValues[1] }.filterNot { nameNoise.containsMatchIn(it) }.toList()
    // Literal two-character alternatives may be paraphrases; do not treat
    // regex fragments as aliases.
    private val aliases = expected.flatMap { pattern ->
        pattern.pattern.split('|').filter { it.length == 2 && han.matches(it) }
    }.toSet()
    private val chosen = axes.mapNotNull { group -> group.singleOrNull { it in foldedQuery }?.let { it to group.minus(it) } }
    private val component = replacement.find(query)?.groupValues?.get(1)?.takeUnless { it in listOf("一次", "一下") }
    private val crop = orchard.find(query)?.groupValues?.get(1)
    private val heads = productTail.findAll(query).map { it.value.takeLast(2) }.toSet()
    private val variants = sideWord.findAll(query).map { it.value }.toSet()
    private val diminutive = stems.findAll(query).map { it.value.first() }.toSet()
    private val extra = ("另加" in query || "加收" in query) || secondary.containsMatchIn(query) || "押多少" in query || "押几" in query || "工钱" in query
    // Canonical relations count once; grams that merely touch the answer value
    // or link two concepts must not penalize a different word order.
    private val topic = han.findAll((if (wantsDeadline) query.replace(deadline, " ") else query)
        .replace(filler, " ")).flatMap { it.value.windowed(2).asSequence() }.toSet()

    private val impliedTerms = activeFields.flatMap { (rule, _) ->
        // Only the actual attribute, not an arbitrary wildcard between cues,
        // is implied by an alternate expression of the answer unit.
        if (rule.pattern.all { it in '\u3400'..'\u9fff' }) rule.pattern.windowed(2) else emptyList()
    }.toSet()

    fun implied(pair: String): Boolean = pair in impliedTerms
    fun impliedChar(c: Char): Boolean = impliedTerms.any { c in it }

    private fun nearVariant(text: String): Boolean {
        for (word in names) {
            if (word in text) continue
            val suffix = word.drop(1)
            val offset = text.indexOf(suffix)
            if (offset > 0 && text[offset - 1] !in "的款那个这台件" && word.first() !in text &&
                (word.length >= 4 || offset >= 3)) return true
        }
        return false
    }

    /** A superseded source must not disqualify a current source through
     * the request-local witness set either. Section withdrawal runs earlier. */
    fun active(text: String): Boolean {
        if (tentative.containsMatchIn(text)) return false
        val past = previous.containsMatchIn(text)
        if (past != wantsPast && (!wantsPast || live.containsMatchIn(text))) return false
        return !wantsLatest || !default.containsMatchIn(text) || live.containsMatchIn(text)
    }

    fun read(text: String, folded: String, paired: Boolean): Row? {
        if (wantsPerson && !roles.containsMatchIn(text) && "指定" !in text && "排班" !in text && (quantity.containsMatchIn(text) || day.containsMatchIn(text))) return null
        if ("开始" in query && "入场" !in query && "入场" in text && "开始" !in text) return null
        if ("包装纸" in text && "包装" !in query && "纸" in query) return null
        if ("课间" in text && "课间" !in query || "替补" in text && "替补" !in query) return null
        if ("最早" in query && ("不晚于" in text || "结束" in text) && "最早" !in text) return null
        if ("最多" in query && "满" in text && "开班" in text && !bound.containsMatchIn(text)) return null
        if (wantsDeadline && !deadline.containsMatchIn(text) && "前交" !in text && "前提交" !in text && "前完成" !in text) return null
        if (expected.any { !it.containsMatchIn(text) }) return null
        if (component != null && !listing && component !in text && component.takeLast(2) !in text &&
            !(component == "屏幕" && "换屏" in text)) return null
        if (crop != null && "园" in text && crop !in text) return null
        if (!listing && variants.any { v -> v !in text && sideWord.findAll(text).any { it.value.last() == v.last() } }) return null
        if ("隔多久" in query && "持续" in text && "间隔" !in text && "每隔" !in text) return null
        if (wantsTime && "冷藏" !in query && "冷藏" in text && "浸泡" !in text) return null
        if ("多大" in query && "纸" in query && "纸" !in text && "开" !in text) return null
        if (!paired && !listing && compounds.isNotEmpty()) {
            val words = token.findAll(text).toList()
            if (compounds.any { code -> words.windowed(code.size).none { found ->
                found.map { it.value.trimEnd('.') } == code && found.zipWithNext().all { (a,b) ->
                    text.substring(a.range.last+1,b.range.first).isBlank()
                }
            } }) return null
        }
        if (!listing && nearVariant(text)) return null
        if (!paired && !listing && chosen.any { (want, others) -> want !in folded && others.any { it in folded } }) return null
        if ("决赛" in query && "半决赛" !in query && "半决赛" in text && "决赛" !in text.replace("半决赛", "")) return null
        if ("最低" in query && "上限" in folded && "下限" !in folded || "最高" in query && "下限" in folded && "上限" !in folded) return null
        if ("平均" in query && "平均" !in text && "均值" !in text) return null
        if (wantsTime && "提前" !in query && "提前" in text && "申请" in text && "申请" !in query) return null
        if (!extra && (isPrice || typed) && secondary.containsMatchIn(text) &&
            ("遥控器" in text || "缩略图" in text || "预告" in text || isPrice && !text.contains("不含"))) return null
        val terms = topic.filterTo(mutableSetOf()) { it in text || it in folded }
        val scopes = axes.flatMap { group -> group.filter { it !in query && it in folded } }.toSet()
        val values = (if (wantsDay) day else quantity).findAll(text).map { it.value.replace('号','日') }.toSet()
        return Row(terms, scopes, values, live.containsMatchIn(text), typed, bound.containsMatchIn(text),
            diminutive.filterTo(mutableSetOf()) { it in text }, heads.filterTo(mutableSetOf()) { it in text })
    }

    /** Compare each source directly with a leader. Neither an intervening row
     * nor the number of copies can bridge a gap between unrelated claims. */
    fun related(a: Row, b: Row): Boolean {
        if (!b.heads.containsAll(a.heads)) return false
        if (a.current && !b.current && b.scopes.isEmpty() && !wantsDeadline) return false
        if (a.bounded != b.bounded && !limit.containsMatchIn(query)) return false
        val common = a.terms.intersect(b.terms)
        if (common.size < 2 || common.size * 5 < maxOf(a.terms.size,b.terms.size) * 3) return false
        val lost = a.terms - b.terms
        val covered = common.flatMapTo(mutableSetOf()) { it.toList() }
        if (lost.any { term ->
                term.none { it in covered } && term !in weak && term !in aliases &&
                    !(term.last() == '子' && term.first() in b.stems)
            }) return false
        if (a.current && b.current && (common.size >= 3 || common == a.terms)) return true
        if (common == a.terms && common == b.terms && common.size >= 4 && a.scopes != b.scopes &&
            a.values.isNotEmpty() && b.values.isNotEmpty() && a.scopes.isNotEmpty() && b.scopes.isNotEmpty()) return true
        if (!a.typed || !b.typed) return false
        if (a.scopes != b.scopes && a.scopes.isNotEmpty() && b.scopes.isNotEmpty()) return true
        if (expected.isNotEmpty() && common.size >= 4 && lost.size <= 1 && a.values.isEmpty() && b.values.isEmpty()) return true
        return (common == a.terms && common == b.terms && common.size >= 3 ||
            (expected.isNotEmpty() || wantsTime) && common.size >= 3 && common.size + 1 >= a.terms.size) &&
            (a.values.isNotEmpty() && b.values.isNotEmpty() || wantsPerson || wantsDeadline)
    }

    fun relation(a: Row, b: Row): Relation? {
        if (a.scopes != b.scopes) {
            if (axes.any { axis -> axis.any { it in a.scopes } && axis.any { it in b.scopes } &&
                    axis.filter { it in a.scopes } != axis.filter { it in b.scopes } }) return Relation.SCOPE
            return null
        }
        if (a.values.size != 1 || b.values.size != 1 || a.values == b.values) return null
        return if (related(a,b) && (wantsDeadline || a.current && b.current)) Relation.CONFLICT else null
    }

    enum class Relation { SCOPE, CONFLICT }
}
