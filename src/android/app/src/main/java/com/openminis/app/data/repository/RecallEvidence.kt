package com.openminis.app.data.repository

/**
 * Small, request-local evidence frame for a Chinese question. Matching text is never
 * displayed or persisted. The same proof is required before optional vector scoring.
 * The candidate pool can reveal a missing constraint, but never supply its value.
 */
internal class RecallEvidence(private val raw: String) {
    companion object {
        // A line is not a relation. Whitespace within an ASCII model stays intact.
        private val assertionBreak = Regex("(?<=[;；。！？!?，,、（）()“”「」])\\s*|(?<=\\p{IsHan})\\s+(?=\\p{IsHan}{2})|(?<=\\p{IsHan})[:：/／]|(?<=[0-9日])[:：](?=\\p{IsHan})|\\s+[/／]\\s+|但是|但|而(?!是)|以及|并且|同时")
        private fun normalized(text: String) = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
        private val quantityColon = Regex("(?:厚度|长度|宽度|高度|深度|重量|容量|功率|电压|电流|生效日期|生效时间|开始执行日期|有效至|到期日期|有效期(?:起始|开始|截止|截至|至|到)(?:日期)?)\\s*$")
        private val quantityStart = Regex("^\\s*[0-9零〇一二两三四五六七八九十百千万半]")
        private val independentSlash = Regex("^[^/：:，,；;。！？!?]{2,64}(?:为|是|由|采用|使用|需|售价).+")
        private val negated = Regex("不是|并非|并不是")
        private val quotedName = Regex("[（(“「][^（）()“”「」]{1,24}[）)”」]")
        private val batteryHead = Regex("^[^，,；;。]{2,48}(?:电池|电源)采用[^，,；;。]{1,16}[，,]$")
        private val capacityTail = Regex("^容量(?:为|是)[0-9零〇一二两三四五六七八九十百千万半]+(?:毫安时|安时|瓦时|mah|wh|ah)[。.!]?$", RegexOption.IGNORE_CASE)
        fun assertions(line: String): List<String> {
            // Short quoted names and parenthesized codes remain atomic. Quoted
            // propositions still split: a label about a battery is not its value.
            // Mask only split boundaries at equal UTF-16 offsets. Evidence is
            // always sliced from the source, never decoded from user markers.
            val masked = line.toCharArray()
            for (name in quotedName.findAll(line)) {
                if (!hasClaim(name.value.drop(1).dropLast(1))) {
                    for (index in name.range) masked[index] = 'x'
                }
            }
            val parts = mutableListOf<String>()
            var start = 0
            for (boundary in assertionBreak.findAll(String(masked))) {
                val delimiter = normalized(boundary.value).trim()
                // Keep unit tails attached. Only a complete right-hand assertion
                // can use the legacy slash delimiter; source offsets stay untouched.
                if (delimiter == "/" && !independentSlash.matches(normalized(line.substring(boundary.range.last + 1)).trim())) continue
                // A typed field:value is local syntax, never an inherited prefix.
                if (delimiter == ":" && quantityColon.containsMatchIn(normalized(line.substring(start, boundary.range.first))) &&
                    quantityStart.containsMatchIn(normalized(line.substring(boundary.range.last + 1)))) continue
                line.substring(start, boundary.range.first).trim().takeIf(String::isNotEmpty)?.let(parts::add)
                start = boundary.range.last + 1
            }
            line.substring(start).trim().takeIf(String::isNotEmpty)?.let(parts::add)
            val result = mutableListOf<String>()
            for (part in parts) {
                // Explicit correction retains its own local subject, never a neighbour's.
                // Attribute-only continuation of one explicitly named battery:
                // no new object, action or identifier may occur before the value.
                val batteryContinuation = result.lastOrNull()?.let { previous ->
                    batteryHead.matches(previous) && capacityTail.matches(part)
                } == true
                if (result.isNotEmpty() && (part.startsWith("而是") && "不是" in result.last() || batteryContinuation))
                    result[result.lastIndex] += part
                else result.add(part)
            }
            return result
        }
        // Closed presentation tags only. No free-form suffix, quoted payload,
        // subject, unit or value is accepted, and tags create no evidence bits.
        private val displayTag = Regex("(?:最新|附注 [0-9]{1,3})[。.!]?")
        fun presentationTag(text: String): Boolean = displayTag.matches(text)

        // Narrow heuristic for quoted-name boundary protection only. A false
        // result is never permission to display or prove an unknown clause.
        private fun hasClaim(text: String): Boolean = text.length > 16 ||
            Regex("为|是|由|采用|使用|容量|分辨率|租金|票价|价格|期限|标签|[0-9零一二三四五六七八九十百千万]+(?:元|天|时|分|秒|安|瓦)|允许|禁止|不得").containsMatchIn(text)

        private const val NUM = "[0-9零〇一二两三四五六七八九十百千万亿半]+"
        private val han = Regex("\\p{IsHan}+")
        private val superseded = Regex("已(?:作废|失效|废止|撤销|撤回|废弃|取消执行)|不再(?:适用|执行|有效)|已被替代|尚未(?:公布|决定|明确|确认|确定)|待(?:定|确认|公布)|未定|另行通知|仅供讨论|草案|暂未确定|尚无定论")
        // Record-level status cannot vanish when assertions are split for display.
        private val rejectedStatus = Regex("拟(?:定为|将|于|调整|改为)|计划(?:把|将|调整|改为)|提议|备选方案|暂定|尚未|未(?:公开|发布|敲定|核准|记录|确认|确定)|有待|仅为建议|征求意见|未生效|试行前|不确定|可能不准确|无效|并非正式记录|不是最终值|不是实测值")
        private val past = Regex("原先|原来|旧版|此前|之前的|曾经|上个|去年|上一[期届轮]|上期")
        private val historic = Regex("旧版|旧规|原规定|已停用|往年|上一[届期]|上期|去年")
        private val authority = Regex("现行|生效|当[前下]|本[次轮届期]|现用|正式|在用|执行中|正在[执使用]|有效[的规文版]|最新版")
        private val serial = Regex("[a-z0-9][a-z0-9_.+:/-]*")
        private val enumeration = Regex("对照|分别|各自|各(?!种|类|地|位)|比较|对比|列[出举]|分开|又是|又用|都[报说]")
        private val route = Regex("从([\\p{IsHan}]{2,6}?)(?:开往|前往|发往|到|至|去)([\\p{IsHan}]{2,6}?)(?=的|是|[?,。]|$)")
        private val measured = Regex("(?:几|多少)(?:个)?(工作日|毫升|千克|公斤|厘米|毫米|公里|千米|小时|分钟|毫秒|秒钟|兆字节|千瓦|千赫|摄氏度|[折页份轮间盆位趟台层片行张桶岁斤升兆瓦票盏支辆颗套袋盒箱米节根张枚章字批])")
        private val value = Regex("百分之$NUM|(?:零下|负)?$NUM(?:[.:点]$NUM)?(?:个半|个)?(?:工作日|自然日|小时|分钟|毫秒|秒钟|厘米|毫米|公里|千克|公斤|毫升|万元|[年月日号周天晚时分秒元块折度米升吨克斤页张人本行件次名份位条个轮盏组台%])|免费|不限量|允许|禁止|不得|严禁|可以")
        private val permission = Regex("能不能|可不可以|允不允许|让不让|可以.{1,18}吗|能.{1,18}吗|是否允许|有没有|[加带含收]没[加带含收]")
        private val scope = Regex("(?:[东西南北上下前后左右内外大小早晚午夜日白冷热甲乙丙丁春夏秋冬][区门线院侧楼站场班厅组向版季款端口层馆段室]|[一二三四五六七八九十0-9]+号[楼线门口馆]|工作日|周末|节假日|休息日|平日|成人|儿童|个人|家庭|团体|线上|线下|室内|室外|国内|国外|省内|省外|普通|加急|标准|高级|初级|上午|下午|晚上|白天|夜间|周[一二三四五六日])")
        private val prefix = Regex("^(?:请问|帮我|查下|查一下|麻烦|看看|关于|想问|我想|我们|[这本]学期|[这本]周[一二三四五六日]|我那[张把台]|我那|用的|做|要住|要坐|我带|那台|那个|这台|手头|这张|我要|我在|我去|我想去|想去|现在|怎么|按现在的安排|这[期届次]|本[期届次]|[请问想我在去给把用到从, ])+")
        private val filler = Regex("一[块张件条个台只份盒]|那[台个张条种]|定在(?=哪|什)|本轮|告诉我|请问|麻烦|帮忙|查一下|看看|分别|各自|各有|分开|对比|列出|比较|到底|究竟|来着|这次|当前|现在|目前|什么|哪个|哪种|哪里|哪儿|多长时间|多久|几[点天号个时]|多少|可以|需要|应该|如何|怎么|是否|能不能|一个|[吗呢呀啊的是了我能得该和与跟就给去]")

        // Concept aliases operate once, on both sides. Do not turn an answer value
        // into a request for a specific value, or apply aliases to identifiers.
        private val families = listOf(
            "转写|转成文字|转为文字|转录|转写成文字", "看台|看台票", "沿湖|湖岸", "清点|统计", "编号|代号", "夜间|晚上|夜里|晚市", "上午|早上|早市", "日出|太阳升起", "日落|太阳落下",
            "纸质|纸本", "送到家|宅配", "寄到|寄往|发往",
            "续租|续约", "院子里|院内", "改品种|品种调整", "集合|碰头|汇合", "登船|上船", "上山|登山", "公用|集体", "烧成|烧好", "按月|月租",
            "冬季|冬天|越冬", "夏季|夏天", "春季|春天", "秋季|秋天", "净重|净含量", "内衬|里子|衬里|里料",
            "自动翻页|自动翻一页", "胶卷|胶片", "主裁|主裁判", "保管人|保管员", "规定|明确规定", "最后|最终",
            "每集|一集", "看牙|牙科", "喷雾|喷一次雾", "每隔|隔了", "单袋|每袋", "上门|到场", "寄到外地|外寄", "时限|用时", "稿件|稿子", "终审|最终审核", "地点|位置", "管控|控制",
            "上限|最多|至多|最高限额|不得超过|不能超过|不超过", "下限|最少|至少|不得少于|不少于",
            "最晚|截止|最迟|截至", "首班|头班|第一班", "末班|最后一班", "首次|头一次|第一次",
            "入场|进场", "离场|出场", "出发|起跑|发车|发船|开航", "到达|到站|抵达",
            "领取|领到|拿到", "预订|预约", "提交|递交|送交", "保留|留存", "寄存|保管",
            "外借|借阅|借回家|借走|借出", "自重|空重|空车|空篮|空载", "毛重|含包装",
            "保证金|押金", "人工费|手工费|工钱|工时费|劳务费", "费用|收费|收取",
            "单次|每次|一次", "单笔|每笔|一笔", "本届|这届", "本次|这次", "本期|这期", "本周|这周", "本轮|这轮", "本月|这个月",
            "住宿|住酒店", "工作日|平日", "周末|双休日", "周日|星期天|星期日|周天",
            "孩子|小孩|儿童", "保养|维护", "校准|校验|标定", "替换|更换", "发送|发出|分发",
            "间隔|每隔|相隔", "长度|多长", "宽度|多宽", "高度|多高", "续航|供电|能撑",
            "暂停|停用|停卡", "夜课|夜班", "日课|日班", "退票|能退|可退", "单买|单独购买|单独买", "每晚|一晚|每夜|过夜", "租用|出租|租赁",
        )
        private val aliases = families.flatMap { group -> group.split('|').map { it to group.substringBefore('|') } }.toMap()
        private val alternate = Regex(aliases.keys.sortedByDescending { it.length }.joinToString("|"))
        private fun fold(s: String) = s.replace(alternate) { aliases.getValue(it.value) }

        // Directional gates: when the question actually asks for this relation,
        // the subject alone (or a perfectly similar vector) is insufficient.
        private val bindings = listOf(
            "押金|保证金|押多少" to "保证金|押[款钱]|需押|交押",
            "单买|单独[买购]" to "单买|单价|单卖|零售|单独[售卖]",
            "谁.{0,8}(?:发出|发送|分发)|发给谁" to "发送|发给|派发|转发",
            "定稿|拍板" to "定稿|审定|敲定|决定|批准", "给谁审批|谁.{0,6}审批" to "审批|批准|签批",
            "退票|票.{0,14}能退" to "退票|可退|不退|退款|退还", "(?:能不能|是否|可以|提供).{0,4}上门" to "上门|到家|入户",
            "给.{1,6}充电|充电的地方" to "充电|补电", "租.{1,10}码" to "租|租用",
            "多久.{0,8}一次|隔多久|采样间隔" to "每|间隔|周期|频率|单次|定期|首次|等待|间距",
            "(?:电池|断电|最亮).{0,14}(?:撑|续航|用多久)" to "续航|维持|可用|工作|运行|照明|支撑|可亮|持续供",
            "多宽|宽度" to "宽|幅面|留白|白边", "孩子多高|身高" to "身高|个子|身长",
            "单程" to "单程|单向", "返程" to "返程|回程|返回", "进[入到]?展区" to "进入|进展区|推入|入内|带入",
            "从哪.{0,4}出发|几点.{0,4}出发|何时.{0,4}出发" to "出发|发车|发船|起跑|起点|始发",
            "哪次|哪一[次份]" to "首次|首份|第一次|最后|最早|最晚|最新|最近|第[一二三四五]|排序",
            "几[点时].{0,6}封路" to "封路|封闭|封禁|管制", "出土" to "出土于|出土地|发掘于|发现于|出土自|在.{1,10}出土",
            "多少[兆]|几兆" to "兆|mb|gb|kb|字节", "比例|百分之几" to "%|百分之|[成比]|比例|分之",
            "(?:最多|至多|上限)" to "上限|最多|至多|限|不[得能超]|可|每|总|满|高达|允许|最高|控制在",
            "(?:隔多久|多久).{0,4}换" to "更换|替换|换新|换[一滤]|换掉",
            "(?:扔|投放).{1,9}垃圾" to "投放|丢|扔|倒入|放到|放在|回收点|垃圾桶",
            "(?:领|拿).{0,6}证书" to "证书|证明", "多大码|多少码" to "码|尺寸|号",
            "[首末]班.{0,6}几点" to "出发|开[船出车]|[班车船].{0,4}(?:在|于)?.{1,6}点(?:整|半)?[。]?$|[班车船].{0,4}时间",
            "(?:上门|到家)接" to "接[送人宠猫狗]|上门接|接回|接走",
            "(?:提前|能).{0,8}(?:预订|订[?呢啊])" to "(?<!取消)预订|可订|预定|预约|订房|订座",
            "借几本|能借多少|能借几|外借" to "外借(?!证|卡)|(?<![续预])借[一二三四五六七八九十0-9]|借书(?!证|卡)|借入|借走",
            "签到|签[到入]处" to "签到|报到|登记|签入", "租.{1,10}码" to "码|号|尺寸",
            "多远" to "最远|距离|最大|量程|公里|千米|米", "测多远" to "最大|最远|上限|量程",
            "配送费" to "配送|运费|送货",
            "最大|最小" to "最[大小长短远近]|限|不[得超过少]|起[售租]|至多|至少|范围|规格",
        ).map { Regex(it.first) to Regex(it.second) }
        private val opposites = listOf(
            "首次|再次|最后一次", "夜课|日课", "上门|店内|到店", "最大|最小", "租用|出售", "前往|返程", "国内|国外",
            "毛重|自重|净重", "夜场|午场|早场", "白班|夜班", "长款|短款", "室内|室外", "线上|线下",
            "工作日|休息日|周末|节假日", "个人|家庭|团体", "本期|上期|下期", "上限|下限", "导入|导出", "最早|最晚", "最远|最近", "开始|结束",
            "订金|保证金|租金", "山景|湖景|海景|园景|街景", "初级|进阶", "普通|加急|紧急", "去程|返程", "单人|双人", "先交|后交",
        ).map { it.split('|') }
        private val form = Regex("(?<![a-z0-9一二三四五六七八九十百零两])(?:[一二三四五六七八九十百零两0-9]+)(?:型|代|号楼|号机|号车|号门|号厅|号仓|号柜|号馆|号线|号房|号店|号口)")
        private val unitCost = Regex("(?:多少钱|几块|售价|单价|费用|怎么收|票价|价格|几元|多少元).{0,3}一([个张件台本份斤杯盒瓶袋包])")
        // These generic terms may increase rank but are not reliable identity constraints.
        private val soft = setOf(
            "寄到", "规则", "统一", "指定", "送到", "时认", "合时", "接走", "基本", "短片", "保留", "绕回", "体验", "参加", "定在", "比例", "例定", "录音", "每周", "当周",
            "那种", "上门", "暂停", "每晚", "正式", "最多", "最大", "最小", "下限", "上限",
            "最早", "当前", "单次", "开放", "允许", "使用", "每次", "默认", "每人", "现场", "开始",
            "时间", "日期", "现在", "自带", "要求", "本周", "今年", "本月", "规定", "有效", "单个",
            "名字", "名称", "多少", "方式", "最后", "这次", "提前", "本次", "位置", "期限", "上次",
            "开课", "负责", "时候", "学员", "本届", "上课", "安排", "担任", "唯一", "院子", "子里", "目标", "井深", "最终", "以往", "最长", "费用", "收费", "最短", "次数",
            "长度", "那台", "那张", "那条", "这轮", "格式", "多久", "顺序", "那款", "文件", "间隔",
        )
        private val ignored = setOf("时候", "一下", "今天", "每次", "一个", "那种", "单次", "现在", "当天", "这周", "时间", "颜色", "形状", "大小", "方式", "要求", "最后", "上限", "下限", "最晚", "本次", "本期", "需要", "人员")
        private val detail = Regex("(?:[前后]的?|给|管|谁|哪[个种里儿]?|什么|交给谁|用哪[种个]|能不能|是否|有没有|能否|加没加)([\\p{IsHan}]{2,5}?)(?=[吗呢呀啊?,。]|$)")
        private val dependent = Regex("课后|课间|休息|附加|另收|另加|加收|取消|补贴|加购|取件码|清理|清洁|邮费|配件|押金|保证金|手续费|补寄|补办|材料费|人工费|遥控|维修|赠送|保修|失效|退回|糖浆|运费|提前结束|下载链接")
        private val action = Regex("上门|送货|借阅|续借|签到|登记|出发|入场|退票|换票|改签|抽检|清洗|审核|审批|重印|延长|延期|删除|备份|恢复|回收|报销|自提|换货|退款|换新|返还|寄存|交货|领取|发放|封路|上车|下车|归还|维修|安装|更换|签发|充电|校准|下载|上传|重试|转账|缴费|激活|注销|命名|订购|退订|发货|收货|退货|租用|收取|寄件|取件|预约|保存|交付|取货|投放|取款|清理|提交|保留|续费|抽取|提交|交接")
        private val end = Regex("([\\p{IsHan}]{2,4})(?:吗|呢|呀|啊)?[?。!]*$")
        private val oneSide = Regex("(?:几|多少)(?:片|轮|行|本|件|位|名|人|张|个|条|台|页|份|只)")
        private val loose = Regex("哪[种个]?(?:颜色|形状|大小|位置|地方|方式|地点|时间|方向)|什么(?:颜色|形状|大小|位置|地方|方式|地点|时间|方向)")
    }

    val listing = enumeration.containsMatchIn(raw)
    private val relation = RecallRelation.forQuery(raw)
    private val price = RecallPrice.forQuery(raw)
    val exactQuantity: Boolean get() = relation != null || price != null
    private val text = fold(raw)
    private val claim = RecallClaim(raw, text, listing)
    private val grounding = RecallGrounding(text, listing)
    private val subject = prefix.replace(text, "").takeWhile { it in '\u3400'..'\u9fff' }.take(4)
    private val terms = han.findAll(text.replace(filler, " ")).map { it.value }.filter { it.length >= 2 }.toList()
    private val secondary = terms.filter { word -> word.length == 2 && word.endsWith('子') &&
        terms.any { it != word && word.first() == it.first() } }.toSet()
    private val pairs = terms.flatMap { it.windowed(2) }.toSet() - ignored - secondary
    // A query may name two independent items. For a single subject, remember literal
    // constraints attested on topic even in candidates with the wrong answer type:
    // “red X capacity” must not use the capacity of “blue X” and the price of “red X”.
    // Only a bit per query gram survives; a discarded text can never be injected.
    private val witnessed = mutableSetOf<String>()
    private val codes = serial.findAll(raw).map { it.value }.toSet()
    private val targets = bindings.filter { it.first.containsMatchIn(raw) }.map { it.second }
    private val contrast = opposites.mapNotNull { group -> group.singleOrNull { it in text }?.let { it to group.minus(it) } }
    private val version = form.findAll(raw).map { it.value }.toSet()
    private val trip = route.find(raw)?.groupValues?.takeUnless { it[2].startsWith("哪") || it[1].startsWith("哪") }
    private val units = measured.findAll(raw).map { it.groupValues[1] }.toSet().map { unit ->
        val tag = when (unit) {
            "毫升" -> "毫升|ml|升|l"; "千克", "公斤", "斤" -> "公斤|千克|斤|克|kg"
            "厘米", "毫米", "米", "公里", "千米" -> "[千厘毫公]?米|公里|[kcm]?m"
            "分钟", "小时", "秒钟", "毫秒" -> "[毫]?秒|分|小时|天|刻钟|时|钟头|ms|s"
            "位" -> "位|人|名"; "兆", "兆字节" -> "兆|[mgk]b|字节"; "工作日" -> "工作日|日|天"
            else -> unit
        }
        Regex("(?:$NUM|\\d|几|多)\\s*(?:个|余|多)?(?:$tag)|不限|无限")
    }
    private val pricePer = unitCost.find(raw)?.groupValues?.get(1)
    private val scopes = scope.findAll(raw).map { it.value }.toSet()
    private val contextual = !past.containsMatchIn(raw) && !claim.wantsPast
    private val predicate = action.findAll(text).map { it.value }.toSet()
    private val polar = !listing && permission.containsMatchIn(raw)
    private val endFocus = if (!polar || loose.containsMatchIn(raw)) null else end.find(raw)?.groupValues?.get(1)?.trimEnd('吗', '呢', '呀', '啊')?.takeLast(2)
    private val fragment = detail.findAll(raw).lastOrNull()?.groupValues?.get(1)?.takeUnless { it in ignored }
    private val precise = targets.isNotEmpty() || units.isNotEmpty() || raw.contains("多少钱") || oneSide.containsMatchIn(raw)

    data class Proof(val covered: Set<String>, val strength: Int, val official: Boolean, val qualified: Boolean,
                     val row: RecallClaim.Row, val support: RecallGrounding.Support,
                     val relation: RecallRelation.Witness? = null)

    // Status-only clauses can refer to a predecessor rather than this record. Neither
    // an amount nor an adjacent, explicitly retired fact may be hidden as metadata.
    private val previousStatus = Regex("(?:旧版|旧规|原规定|前版|旧版本)(?:已(?:经)?(?:撤回|作废|失效|撤销|废止|停用))")
    private val currentStatus = Regex("(?:本条记录|本条|本记录|当前版本|新版)(?:仍然|仍|继续)?有效")
    private val separators = Regex("[，,；;。]")
    private fun statusOnly(line: String): Boolean {
        if (line.length > 96) return false
        val fields = line.trim().trimEnd('。', '.').split(separators).map(String::trim)
        return fields.size == 2 && fields.any(previousStatus::matches) && fields.any(currentStatus::matches)
    }
    // A literal subject may itself contain 草案/无效/暂定. Mask ONLY the
    // complete parsed subject, never an arbitrary matching status substring.
    private fun statusText(source: String): String {
        val literal = relation?.subject ?: price?.subject ?: return source
        return source.replace(literal, "x".repeat(literal.length))
    }
    fun usable(original: String): Boolean {
        // Keep hard lifecycle/date gates on the original section in the caller.
        // Only closed, unrelated non-answer fields may avoid the legacy broad
        // substring veto. This view is never inspected as evidence or displayed.
        val eligibility = if (exactQuantity) RecallSourceNotes.eligibility(original, raw) else original
        val section = statusText(eligibility)
        if (section.lineSequence().any { !statusOnly(it) && rejectedStatus.containsMatchIn(normalized(it)) }) return false
        if (!superseded.containsMatchIn(section) && (!contextual || !historic.containsMatchIn(section))) return true
        var distinguishesVersions = false
        var pastMention = false
        for (line in section.lineSequence()) {
            if (statusOnly(line)) { distinguishesVersions = true; continue }
            if (superseded.containsMatchIn(line)) return false
            if (contextual && historic.containsMatchIn(line)) {
                if (value.containsMatchIn(line)) return false
                pastMention = true
            }
        }
        return !pastMention || distinguishesVersions
    }

    /** Require an independent attribute, not just the shared organization name. */
    fun consistent(proof: Proof): Boolean {
        if (listing || witnessed.size < 2) return true
        val missing = (witnessed - proof.covered).filterNot { claim.implied(it) || it in soft }
        val matched = proof.covered.flatMapTo(mutableSetOf()) { it.toList() }
        // A one-character gap is often a classifier, suffix or paraphrase. Two
        // uncovered letters inside an attested word are a much stronger constraint.
        if (grounding.contradicted(missing, proof.support)) return false
        if (missing.any { it in terms && it !in subject && it.length == 2 && it.last() !in "子里时前后上下来" }) return false
        return missing.none { pair -> pair.none { it in matched } &&
            !(pair.last() == '子' && pair.first() in proof.row.stems) &&
            !pair.any { it in "这那几哪要里次每第上用个单双本起每能将今日可得做在由向" } }
    }

    /** Run the same mandatory literal match before expensive status and alias work.
     * A failed match cannot reach the witness set. Generic and non-strict price
     * questions retain their fallback; span vetoes precede every mutation. */
    fun inspect(body: String, paired: Boolean, lexical: Boolean, checkSpan: Boolean = false): Proof? {
        if (relation == null && price == null && !lexical && (body.length > 180 || pairs.size < 2 || pairs.none { it in body })) return null
        // A terminator is source syntax, not a different quantity. Trim only
        // this matching copy; emitted evidence remains the untouched source span.
        val assertion = body.trim().trimEnd(';', '；').trimEnd()
        val exactPrice = price?.inspect(assertion)
        if (exactPrice == null && price?.strict == true) return null
        val explicit = relation?.inspect(assertion) ?: exactPrice
        if (relation != null && explicit == null) return null
        if (checkSpan && !usable(body)) return null
        if (negated.containsMatchIn(body) && !body.contains("而是")) return null
        if (!claim.active(statusText(body))) return null
        if (exactPrice == null && price?.contradicts(assertion) == true) return null
        val fact = fold(body)
        if (explicit != null) {
            val row = claim.read(body, fact, paired) ?: return null
            val covered = pairs.filterTo(mutableSetOf()) { it in fact }
            witnessed.addAll(covered)
            val support = RecallGrounding.Support(true, true, explicit.letters, true)
            return Proof(covered, 80, authority.containsMatchIn(body), true, row, support, explicit)
        }
        val hits = pairs.filterTo(mutableSetOf()) { it in fact }
        // A classifier is not a delivery verb. Permit 领票 → 领取…票 but
        // never supply the noun from an adjacent entry.
        for (pair in pairs) {
            if (pair[0] !in "领取交借发收") continue
            val start = fact.indexOf(pair[0])
            if (start >= 0 && fact.indexOf(pair[1], start + 1) in start + 1..start + 8) hits.add(pair)
        }
        val cover = hits.flatMapTo(mutableSetOf()) { it.toList() }.size
        val id = codes.isNotEmpty() && serial.findAll(fact).any { it.value.trimEnd('.') in codes }
        if (!lexical && (cover < (if (id) 3 else 4) || hits.size < 2 || hits.size * 5 < pairs.size)) return null
        val first = subject.take(2)
        if (!lexical && !id && first.length == 2 && first !in fact && cover < 6) return null
        if (!listing && (cover >= 4 || id) && (first.length == 2 && first in fact || id || cover >= 6 && subject.length < 2))
            witnessed.addAll(hits)
        val row = claim.read(body, fact, paired) ?: return null
        val support = grounding.inspect(fact) ?: return null
        if (targets.any { !it.containsMatchIn(fact) } || units.any { !it.containsMatchIn(fact) }) return null
        if (pricePer != null && "每$pricePer" !in fact && "一$pricePer" !in fact && "单$pricePer" !in fact &&
            ("整" in fact || "套装" in fact || "批发" in fact || "打包" in fact)) return null
        if (version.isNotEmpty()) {
            val found = form.findAll(body).map { it.value }.toSet()
            if (if (listing && version.size > 1) version.none { it in found } else !found.containsAll(version)) return null
        }
        if (subject.length >= 3 && first !in fact && !lexical && cover < 7 && !id) return null
        // Do not rescue a near name on the strength of the category alone.
        if (!lexical && !paired && hits.all { it in subject } && !id && !support.focus &&
            (subject.length >= 4 || cover <= 4)) return null
        if (trip != null && (trip[1] !in body || body.indexOf(trip[2]) < body.indexOf(trip[1]))) return null
        if (contrast.any { (expected, others) -> expected !in fact && others.any { it in fact } }) return null
        if (cover < 4 && !paired && !id && pairs.size >= 3) return null
        val acted = predicate.count { it in fact }
        val adjunct = fragment != null && fragment in fact
        if (polar && endFocus != null && endFocus.length == 2 && endFocus !in fact && acted == 0 &&
            !("允许" in fact || "禁止" in fact || "不得" in fact || "可以" in fact)) return null
        if (cover < 6 && !lexical && id && hits.all { it in subject }) return null
        val qualified = precise || support.focus || acted > 0 || adjunct || row.typed && row.terms.size >= 4
        val supported = cover >= 6 && hits.size >= 3 && (qualified || hits.any { it !in subject })
        if (!lexical && !paired && !supported && !(qualified && cover >= 4 || id && cover >= 3)) return null
        // A matched topic followed by a different sub-item, a different action, or a
        // number with the wrong role should lose to a direct statement of the property.
        val boundary = if (paired || precise || "多久" in raw || "时间" in raw) {
            val bridge = value.findAll(fact).lastOrNull()?.range?.first ?: fact.length
            val last = hits.maxOfOrNull { fact.lastIndexOf(it, bridge) } ?: -1
            if (last >= 0 && last < bridge) fact.substring((last + 2).coerceAtMost(bridge), bridge) else ""
        } else ""
        val sideIssue = if ((boundary.isNotEmpty() && dependent.containsMatchIn(boundary) &&
            !dependent.containsMatchIn(text)) || ("课间" in fact && "课间" !in raw)) 16 else 0
        val strength = 4 * cover + hits.size + 8 * acted + (if (adjunct) 6 else 0) +
            (if (first.length == 2 && first in fact) 5 else 0) - sideIssue +
            (if ("上限" in text && "上限" in fact || "下限" in text && "下限" in fact) 8 else 0) +
            (if ("最早" in text && "最早" in fact || "最晚" in text && "最晚" in fact) 10 else 0)
        return Proof(hits, strength, authority.containsMatchIn(body), qualified, row, support)
    }

    /** In a local cohort, protect under-specified scopes or current conflicting values
     * even if their wording is not identical. Never infer a missing subject by voting. */
    fun additional(left: Proof, right: Proof): Boolean =
        left.row.current && right.row.current &&
            (right.row.values.isNotEmpty() || right.covered.containsAll(left.covered)) &&
            claim.related(left.row, right.row)

    // Equivalent content after dropping syntax and answer-shape terms can
    // survive a different word order. Do not collapse an actual lower/upper
    // bound into a point measurement, nor promote a missing topical noun.
    private fun peer(a: Proof, b: Proof): Boolean {
        if (a.row.bounded != b.row.bounded || b.strength * 5 < a.strength * 3 ||
            !b.row.heads.containsAll(a.row.heads)) return false
        val shared = a.covered.intersect(b.covered)
        val lost = a.covered - b.covered
        val current = a.row.current && b.row.current
        val measured = a.support.measured && b.support.measured
        if (shared.size >= 4) {
            val viaUnit = measured && lost.any(claim::implied)
            if ((current || viaUnit) && lost.all { pair ->
                pair in soft || claim.implied(pair) || viaUnit &&
                    pair.any { it in b.support.letters } && pair.all { it in b.support.letters || claim.impliedChar(it) }
            }) return true
            if (a.row.scopes.isNotEmpty() && b.row.scopes.isNotEmpty() && a.row.scopes != b.row.scopes &&
                lost.all { it in soft || it.all { c -> c in b.support.letters } }) return true
        }
        if (!a.support.complete || !b.support.complete || a.support.letters != b.support.letters) return false
        if (lost.any { it !in soft && it.none { c -> c in b.support.letters } }) return false
        if (shared.size < 3 || shared.size * 2 < maxOf(a.covered.size, b.covered.size)) return false
        return current || measured || a.covered.size >= 4 && lost.all { pair ->
            pair in soft || pair.any { it in "的在从用" } || pair.all { it in b.support.letters }
        }
    }

    fun companion(a: String, b: String, left: Proof, right: Proof): Boolean {
        // Both assertions independently matched the exact same complete query
        // subject and field; different value spelling must not hide a peer.
        if (left.relation != null && right.relation != null) return true
        if (claim.related(left.row, right.row)) return true
        if (peer(left, right)) return true
        if (right.strength < left.strength * .68 || left.covered.count { it in right.covered } < 2 ||
            (left.covered - right.covered).any { it in predicate || it == "最早" || it == "最晚" }) return false
        if (left.official && right.official && right.strength >= left.strength * .88 &&
            (left.covered - right.covered).all { it in soft || it.last() in "定在为是" }) return true
        return when (kind(a, b)) {
            CLASH -> (left.official && right.official && !("默认" !in raw && ("默认" in a) != ("默认" in b))) ||
                skeleton(a) == skeleton(b)
            SCOPE -> right.qualified || right.strength >= left.strength * .82
            else -> false
        }
    }

    private fun skeleton(s: String) = value.replace(fold(s), "#").filter { it.isLetterOrDigit() || it == '#' }
    private fun kind(a: String, b: String): String {
        val left = scope.findAll(a).map { it.value }.toSet() - scopes
        val right = scope.findAll(b).map { it.value }.toSet() - scopes
        if ((left - right).isNotEmpty() && (right - left).isNotEmpty()) return SCOPE
        // An unmatched qualifier is not proof of a same-condition conflict.
        if (left != right) return ""
        val x = value.findAll(a).map { it.value }.toSet()
        val y = value.findAll(b).map { it.value }.toSet()
        if ((x - y).isNotEmpty() && (y - x).isNotEmpty() && (skeleton(a) == skeleton(b) ||
                authority.containsMatchIn(a) && authority.containsMatchIn(b))) return CLASH
        return ""
    }

    val reserve: Int get() = maxOf(SCOPE.toByteArray().size, CLASH.toByteArray().size)

    fun hint(records: List<String>, proofs: List<Proof>): String {
        if (listing || records.size != 2 || proofs.size != 2) return ""
        val a = proofs[0].row
        val b = proofs[1].row
        return when (claim.relation(a, b)) {
            RecallClaim.Relation.SCOPE -> SCOPE
            RecallClaim.Relation.CONFLICT -> CLASH
            null -> if (proofs.all { it.relation != null } && proofs[0].relation?.value != proofs[1].relation?.value) CLASH
                else kind(records[0], records[1])
        }
    }
}

private const val SCOPE = "记录可能对应不同范围；仅在用户没有指定适用范围时，先问清范围。\n"
private const val CLASH = "记录的值可能冲突；核对是否同一条件，仍冲突就问以哪份为准。\n"
