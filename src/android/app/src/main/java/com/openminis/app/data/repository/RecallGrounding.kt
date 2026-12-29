package com.openminis.app.data.repository

/**
 * Query-local check for short questions. The name of a project can account for
 * most of the lexical score and still leave the entire requested object or
 * action unsupported. Treat contiguous gaps *inside* a content span differently
 * from gaps across a particle, and from missing words that specify answer shape.
 * No token dictionary from the log, no popularity / recency prior.
 */
internal class RecallGrounding(query: String, private val listing: Boolean) {
    companion object {
        private val han = Regex("\\p{IsHan}+")
        private val boundary = Regex(
            "对照下|对照一下|麻烦|请问|告诉我|查一下|听说|究竟|到底|来着|这回|本次|本届|本期|本轮|本月|本周|这学期|本学期|每周|上次|今年|去年|今晚|原先|现在|当前|现行|目前|" +
                "[这那一][台张把件款个本部种段间条份家块支只趟碗艘轮批对套根袋杯]|多长时间|多少个?|多久|多[高长宽远大厚重粗深]|什么|怎么|哪[里儿个种位款天边面扇家块套次间]?|几[点分时号天个名位条月本份袋箱人]?|谁|何时|" +
                "里面|钱打到|凑齐|走哪|什么时候|时候|长度|高度|宽度|深度|厚度|需要|必须|应该|可以|能不能|可不可以|有没有|能否|如何|是否|最多|至少|至多|最少|最早|最迟|最晚|上限|下限|最终|最后|统一|唯一|安排|负责|要求|执行|指定|担任|默认|最新|提前|以后|的话|使用|期间|参加|" +
                "[想给能够去是的了得把也都和又与到要让从里来上做当用为吗说有该我在那这着个时啥按每就还叫定看]"
        )
        private val weak = setOf(
            "时间", "日期", "时候", "地方", "位置", "地点", "方式", "顺序", "大小", "形状", "颜色",
            "名字", "名称", "规则", "规格", "规定", "标准", "确认", "正式", "通常", "一般", "一共",
            "方便", "一下", "怎么", "第几", "结束", "开始", "之前", "活动", "人员", "老师", "师傅",
            "学员", "岗位", "型号", "自动", "日常", "固定", "进行", "左右", "小时", "工作", "分钟",
            "星期", "几天", "打开", "多少", "负责", "设备", "价格", "费用", "格式", "材质", "材料",
            "内容", "现场", "出发", "开放", "单次", "有效", "间隔", "截止", "一回", "一次", "办理",
            "提前", "另外", "距离", "数量", "完成", "装下", "申请", "通知", "普通", "任务", "编号",
            "代号", "第一", "公斤", "厘米", "毫米", "一晚", "确定", "报名", "允许", "后续", "控制",
            "提供", "调到", "普通话", "每次", "默认", "数据", "比例", "换成", "各自", "采样率", "最迟",
            "长度", "高度", "宽度", "深度", "厚度", "成片", "短片", "文件", "保留", "续航", "先押",
            "放手", "先交", "借书", "放到", "打包", "设成", "预留", "场地", "程序", "机构", "出门", "人数", "代码", "原因", "提交", "就行"
        )
        // A classifier or a connective at a join is not a missing object.
        private const val GLUE = "口前后中到出入需能着才交送人下完跟过天回门买租最外内次班们子日说她他它晚再多第起些得拿将去又话住件点该市并可报给带按少卖算问啦啊呢呀做向现定这那每处把想一看从只用开个就有取办供新还单请找为由号封条张让应要和的更换加都头几准时样在里来上两根当确"
        private val variant = Regex("(?:[东南西北中上下前后左右内外正反主副新旧大小长短单双薄厚高低冷热早晚男女黑白横竖甲乙丙丁][区街城坡岸楼门馆站室层侧口线段路库厅场校座翼部面页图版卷册款组队班车船院房道袋端箱柜包牌栏轮桥灯池表镜]|[中英法德日俄韩西意葡阿泰越][语文]版)")
        private val ingredient = Regex("(?:加|用|放)多少([粉糖盐水油])")
        private val modifiers = Regex("[前后上下左右主副内外新旧大小薄厚长短]([\\p{IsHan}]{2})(?=是什么|的材质|多少钱|多长)")
        private val asksForItem = Regex("(?:什么|哪种|哪个|哪款|哪家)([\\p{IsHan}]{2,4})(?=[啊呢呀吗?,。]|$)")
        private val quoted = Regex("[「“‘]([^」”’]{2,24})[」”’]")
        private val serial = Regex("[a-z]+[0-9]|[0-9][a-z]+")
        // Explicit classifier + short name: preserve its local qualifier,
        // not just a shared product suffix (e.g. 青鸟调音器 vs 飞鸟调音器).
        private val labelled = Regex("[那这][台只款件本块条支辆个座把套张种份]([\\p{IsHan}]{3,7}?)(?=的|是|[?,。]|要|能|多[少长重]|换|上次|现在|每|用)")
        private val metric = Regex("(?:多[少长高宽重大粗厚深]|多久|几[个名位点天时张本份人条次页月号]|何时|日期|时长|数量|上限|下限|时间|温度|容量|单价|价格|比例|率|额度|频次|尺寸)")
        private val unit = Regex("[0-9零〇一二两三四五六七八九十百千万半](?:个半|个)?(?:小时|分钟|秒|天|日|周|月|年|时|点|:|名|人|次|份|位|卷|张|页|条|件|盒|组|度|元|块|折|克|米|千克|公斤|毫米|厘米|公里|千赫|毫升|席|号|%|°|[kmg]?hz|[kmgt]?b)")
        private val attachment = Regex("(?:的)?(?:彩排|预演|练习赛|预赛|预告片|花絮|宣传照|草图|示意图|复印件|扫描件|副本|缩略图|包装盒|检测报告|维修记录|说明书|登记表|申请表|收据|发票|回执|清单|保修卡)")
        private val location = Regex("哪[里儿边处块]|地点|位置|何处|在哪|放哪|存哪|设在|寄哪|送哪")
        private val roleNoun = Regex("(?:谁|哪位)(?:来|在|负责|担任|做|管|是|给|把){0,3}([\\p{IsHan}]{2,8}?)(?:的|呢|来着|啊)?[?,。!]*$")
        private val equivalent = listOf(
            "转写|转录" to "转写|转录|听写|整理成文字|听录",
            "封面" to "封面|封一|封皮",
            "封底" to "封底|封四|底封",
            "合并前" to "合并前|合并之前|合入前|合入之前",
            "合并后" to "合并后|合并之后|合入后|合入之后",
            "生产环境|正式环境" to "生产环境|正式环境|线上环境|生产端|正式服|prod(?:uction)?\\b",
            "测试环境" to "测试环境|测试服|测试端|test\\b",
            "预发环境|预发布环境" to "预发环境|预发布环境|预发服|staging\\b",
            "谁拍(?!板)|谁.{0,4}摄影|摄影师" to "拍摄|摄影|摄于|摄制|拍的|拍了|摄像|掌镜|拍下|出自",
            "谁.{0,4}签[字发]|签[字发].{0,4}谁" to "签字|签发|签名|签署|签批",
            "谁.{0,5}设计|设计师|设计人" to "设计|主创|操刀|设计者|出自",
            "谁.{0,5}撰写|谁写|作者是谁" to "撰写|执笔|编写|写作|写的|作者|起草|创作|出自",
            "谁.{0,5}审批|审批人" to "审批|批准|签批|核准|审定",
            "归谁保管|交给谁保管|谁.{0,4}保管" to "保管|看管|托管|寄存|负责管理",
            "寄给谁|收件人|谁签收" to "收件|接收|签收|收取|寄给|寄至|寄到|收货|代收|收[。.]?$",
            "捐给|捐赠|捐到" to "捐[赠到往给出向]|受捐|善款去向",
            "存哪|存放|放在哪|放哪儿" to "存[在放于入档到]|保存|放[置在入回到于]|保管|寄存|收藏|收纳|位于|仓[库存]|库房|路径|目录|文件夹|柜|架|盘",
            "朝哪|朝向|哪个方向" to "朝|面向|方向|向[东西南北]|[东西南北][侧边向]",
            "停止接|停止办|停止受理|停止收|停止入" to "截止|停止|结束|最[迟晚]|关[门闭]|截[止单稿]|不再|收[工摊]|到.{1,8}[点时分]",
            "重新印|重印|补印" to "重印|补印|再印|重新印|重新打",
            "刻字|刻名" to "刻[字印名制]|雕刻|镌刻|刻上|刻在",
            "多粗|粗细" to "粗|直径|线径|口径|周长",
            "退.{0,5}钱|钱.{0,4}退" to "退款|退回|返还|打回|退还|到账|原路退",
            "(?:从|在)哪.{0,2}上(?:车|船|啊|呀|[?])" to "上客|上[车船]|发车|出发|登[车船]|始发|起点|接客|候车|搭乘|乘车",
            "租场" to "租场|场地|场租|场馆",
            "(?<!副)原件" to "原件|原本|原稿|正本",
            "领舞" to "领舞|主舞",
            "票(?:能|可以)?用多久" to "票", "券(?:能|可以)?用多久" to "券",
            "上课|开课" to "开课|课程|上课|授课|课[时表]|教室|开班|每节|教学|班",
            "窗户" to "窗户|窗[子框]|门窗|窗[朝向]",
            "停一期|暂停一次" to "停|暂缓|取消|跳过",
            "哪个口进|哪扇门进|哪边进" to "进[去场门入]|入[场口内馆园]|通道|进出",
            "关门时间|几点关门" to "关门|闭[门馆店园]|打烊|停止营业|营业到|关场",
            "租金" to "租用|租金|月租|季租|年租|房租|租价|租费",
            "暂停|停卡" to "停|冻结|休会",
            "轮椅|无障碍" to "轮椅|无障碍|残障|行动不便",
            "翻页" to "翻页|翻一页|换页|下一页",
        ).map { Regex(it.first) to Regex(it.second) }
    }

    private val ingredientName = ingredient.find(query)?.groupValues?.get(1)
    private val partName = modifiers.find(query)?.groupValues?.get(1)
    private val literals = quoted.findAll(query).map { it.groupValues[1] }.toList()
    private val constraints = variant.findAll(query).map { it.value }.toSet()
    private val predicates = equivalent.filter { it.first.containsMatchIn(query) }.map { it.second }
    private val role = roleNoun.find(query)?.groupValues?.get(1)
    // Preserve the local object even when its characters happen to be glue
    // elsewhere (e.g. 报 in 报给). A person acting on another document is no proof.
    private val actedObject = query.takeIf { "由谁" in it }?.substringBefore("由谁")
        ?.trimEnd()?.substringAfterLast('的')?.takeLast(2)
    private val coded = serial.containsMatchIn(query)
    private val named = labelled.findAll(query).map { it.groupValues[1] }.filterNot {
        it in weak || it.first() in "叫是能要该得用需" || it.startsWith("名为")
    }.toList()
    private val counted = metric.containsMatchIn(query)
    private val specificFocus = predicates.isNotEmpty() && counted
    private val specific = asksForItem.find(query)?.groupValues?.get(1)
    private val locate = location.containsMatchIn(query)
    private val spans = han.findAll(query.replace(boundary, " ")).map { it.value }
        .filter { it.length >= 2 && it != specific && it !in weak }.toList()
    private val required = spans.flatMap { it.windowed(2) }.filter { pair ->
        pair !in weak && pair.none { it in GLUE }
    }.toSet()
    private val requestedAttachments = attachment.findAll(query).map { it.value.removePrefix("的") }.toSet()

    /** A qualifier on a document *about* the object is not a location for the object. */
    private fun subordinate(fact: String): Boolean {
        if (!locate) return false
        return attachment.findAll(fact).any { match ->
            val label = match.value.removePrefix("的")
            label !in requestedAttachments && match.range.first > 0 &&
                (match.value.startsWith('的') || fact.substring(0, match.range.first).takeLast(2) in required)
        }
    }

    data class Support(val measured: Boolean, val complete: Boolean,
                       val letters: Set<Char> = emptySet(), val focus: Boolean = false)

    // A single mismatching character is decisive for a complete short
    // object phrase when another on-topic row attests the whole object.
    fun contradicted(missing: List<String>, support: Support): Boolean = spans.any { part ->
        part.length in 2..8 && part.windowed(2).any { pair ->
            pair in missing && pair in required && pair.any { it !in support.letters && it !in "数率度表期次间采设版类式票" }
        }
    }

    fun inspect(fact: String): Support? {
        if (listing) return Support(false, false)
        if (actedObject != null && actedObject.length == 2 && actedObject !in fact) return null
        for (name in named) {
            if (name in fact) continue
            val suffix = name.drop(1)
            if (name.first() !in fact && suffix in fact || name.length >= 4 &&
                name.dropLast(2).none { it in fact } && name.takeLast(2) in fact) return null
        }
        if (ingredientName != null && ingredientName !in fact) return null
        if (partName != null && partName !in fact && partName.first() in fact && partName.last() !in fact) return null
        if (literals.isNotEmpty()) {
            val names = quoted.findAll(fact).map { it.groupValues[1] }.toSet()
            if (literals.any { it !in fact || names.any { name -> name != it && it in name } && it !in names }) return null
        }
        if (predicates.any { !it.containsMatchIn(fact) } || subordinate(fact)) return null
        for (word in constraints) {
            if (word in fact) continue
            if (word.length == 3 && word.take(2) !in fact) return null
            if (word.length == 2 && variant.findAll(fact).any { it.value.drop(1) == word.drop(1) }) return null
        }
        // A role phrase cannot be supported by its generic verb alone. Word
        // order may change (e.g. 设计… / …设计), so check local content, not order.
        if (role != null && role.length >= 4 && role.take(2) !in fact &&
            role.take(2) in required && role.takeLast(2) in fact) return null
        val matched = required.count { it in fact }
        val missing = required.filter { pair -> pair.none { it in fact } }
        if (!coded && (missing.any { it in spans && it != role } ||
                missing.size >= 2 && matched == 0 && spans.size >= 2)) return null
        val letters = required.flatMapTo(mutableSetOf()) { pair -> pair.filter { it in fact }.toList() }
        val complete = matched >= 2 && required.all { pair -> pair.all { it in letters } }
        val measured = counted && unit.containsMatchIn(fact)
        return Support(measured, complete, letters, measured && specificFocus)
    }
}
