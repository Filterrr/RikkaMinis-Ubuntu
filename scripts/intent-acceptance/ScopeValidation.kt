package com.openminis.app.conversation

import com.openminis.app.data.repository.MemoryRecall
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject

// 每条事实的第二项是可逐字匹配的答案。仅 explicit 只要求 a，其余要求 a 和 b。
private data class ScopeCase(
    val type: String,
    val question: String,
    val a: Pair<String, String>,
    val b: Pair<String, String>,
    val otherAttribute: Pair<String, String>,
    val otherTopic: Pair<String, String>
)

private val scopeCases = listOf(
    ScopeCase("scope", "我去雾栗湾坐观景船，导航终点该设在哪个登船码头？",
        "雾栗湾观景船的环岛线从这里登船：" to "白帆码头",
        "雾栗湾观景船的穿桥线从这里登船：" to "苇花码头",
        "雾栗湾观景船两条线的下船地点都是" to "杉影码头",
        "雾栗湾采莲船的登船地点是" to "青瓷码头"),
    ScopeCase("explicit", "我报的是松果印坊的周日班，领围裙要去几号柜？",
        "松果印坊周日班在这里领围裙：" to "橙七柜",
        "松果印坊周六班在这里领围裙：" to "蓝三柜",
        "松果印坊周日班的围裙归还处是" to "灰九柜",
        "松果陶坊周日班领围裙请到" to "绿五柜"),
    ScopeCase("list", "石榴星剧场的两场木偶戏各几点开演？午场和晚场都列出来。",
        "石榴星剧场木偶戏午场开演时间为" to "13:25",
        "石榴星剧场木偶戏晚场开演时间为" to "19:40",
        "石榴星剧场木偶戏晚场开始检票的时间为" to "19:15",
        "石榴星剧场皮影戏午场开演时间为" to "14:35"),
    ScopeCase("conflict", "给云豆花展主展台做一块底板，宽度到底该裁成多少？",
        "云豆花展现行搭建单注明主展台唯一底板的宽度为" to "86厘米",
        "云豆花展现行尺寸图标注主展台同一块底板宽度为" to "92厘米",
        "云豆花展主展台底板的长度为" to "145厘米",
        "云豆花展副展台底板的宽度为" to "74厘米"),

    ScopeCase("scope", "风铃谷徒步节的报名表上，路线全长那一栏我该填多少公里？",
        "风铃谷徒步节的溪边路线全长" to "3.6公里",
        "风铃谷徒步节的山脊路线全长" to "8.2公里",
        "风铃谷徒步节从车站到起点的接驳路程为" to "2.4公里",
        "风铃谷骑行节的环湖路线全长" to "16.5公里"),
    ScopeCase("explicit", "月芽集的摊位费怎么算？我只租一天室内摊，要付多少摊位费？",
        "月芽集室内摊每天的摊位费为" to "68元",
        "月芽集室外摊每天的摊位费为" to "45元",
        "月芽集室内摊每天另可租灯，灯具租金为" to "12元",
        "月芽书市室内摊每天的摊位费为" to "57元"),
    ScopeCase("list", "能把绒雪工坊初阶课和进阶课用的毛线颜色分别写出来吗？两种我都要备。",
        "绒雪工坊初阶课用的毛线颜色是" to "麦穗黄",
        "绒雪工坊进阶课用的毛线颜色是" to "湖水蓝",
        "绒雪工坊初阶课的衬布颜色是" to "雾松绿",
        "绒雪织社进阶课用的毛线颜色是" to "陶土红"),
    ScopeCase("conflict", "我得给星梨纸艺赛决赛设一个倒计时，比赛时长定多少分钟才对？",
        "星梨纸艺赛现行赛程表写明决赛比赛时长为" to "48分钟",
        "星梨纸艺赛仍有效的竞赛规程写明决赛比赛时长为" to "55分钟",
        "星梨纸艺赛决赛前的布置时长是" to "15分钟",
        "星梨拼图赛决赛比赛时长为" to "42分钟"),

    ScopeCase("scope", "去泡桐岛参加拾贝营，我该戴哪种颜色的队帽？只想带一顶。",
        "泡桐岛拾贝营按小队分队帽，潮汐队戴" to "珊瑚橙",
        "泡桐岛拾贝营的沙丘队队帽颜色为" to "海盐白",
        "泡桐岛拾贝营统一的队旗颜色是" to "葡萄紫",
        "泡桐岛观鸟营的队帽颜色为" to "青竹绿"),
    ScopeCase("explicit", "栖桃园的夜游票我买的是双人版，一张票能换几枚纪念章？",
        "栖桃园双人版夜游票每张可换纪念章" to "四枚",
        "栖桃园单人版夜游票每张可换纪念章" to "两枚",
        "栖桃园双人版夜游票每张附赠游戏币" to "六枚",
        "栖桃园双人版日游票每张可换纪念章" to "三枚"),
    ScopeCase("list", "帮我列全墨鲸画会两个写生点的集合地点，河岸组和老街组各在哪儿碰头？",
        "墨鲸画会河岸组写生集合地点是" to "竹筏亭",
        "墨鲸画会老街组写生集合地点是" to "铜铃楼",
        "墨鲸画会老街组写生结束后在这里解散：" to "纸伞坊",
        "墨鲸摄影会河岸组集合地点是" to "鱼灯桥"),
    ScopeCase("conflict", "给栗羽故事会周六午场印票，票面上唯一的入场口该印哪个？",
        "栗羽故事会周六午场现行票务单指定的唯一入场口为" to "藤萝门",
        "栗羽故事会周六午场仍有效的场地图指定的唯一入场口为" to "银杏门",
        "栗羽故事会周六午场的散场出口为" to "木棉门",
        "栗羽朗诵会周六午场唯一入场口为" to "雪杉门"),

    ScopeCase("scope", "我要给糖云烘焙课带一个圆模，选多大直径的合适？",
        "糖云烘焙课做果塔时要求圆模直径为" to "18厘米",
        "糖云烘焙课做戚风时要求圆模直径为" to "21厘米",
        "糖云烘焙课要求圆模高度统一为" to "7厘米",
        "糖云布丁课要求圆模直径为" to "12厘米"),
    ScopeCase("explicit", "我要寄的是枫笺交换会的明信片，不是信封，投到哪个箱子里？",
        "枫笺交换会的明信片投递箱叫" to "燕尾箱",
        "枫笺交换会的信封投递箱叫" to "鹿角箱",
        "枫笺交换会的明信片领取箱叫" to "兔耳箱",
        "枫笺义卖会的明信片投递箱叫" to "猫爪箱"),
    ScopeCase("list", "蒲星露营日的帐篷最多各住几人？小帐和大帐的上限都告诉我。",
        "蒲星露营日每顶小帐最多可住" to "三人",
        "蒲星露营日每顶大帐最多可住" to "七人",
        "蒲星露营日每顶大帐的搭建小组配备" to "五人",
        "蒲星观星夜每顶大帐最多可住" to "八人"),
    ScopeCase("conflict", "雾桃风筝展的开幕式究竟几点开始？我得在海报上填一个时间。",
        "雾桃风筝展现行活动手册列出的开幕式开始时间为" to "09:35",
        "雾桃风筝展现行主持稿标明开幕式开始时间为" to "10:05",
        "雾桃风筝展开幕式的观众入场时间为" to "09:10",
        "雾桃花灯展开幕式开始时间为" to "10:45")
)

fun main() {
    val root = Files.createTempDirectory("scope-validation-").toFile()
    try {
        val date = "2026-05-16"
        val log = File(root, "$date.md")
        for ((index, item) in scopeCases.withIndex()) {
            // 固定轮换记录位置；时间戳只表示摘录时间，不表示资料的生效顺序。
            val facts = listOf(item.a, item.otherTopic, item.b, item.otherAttribute)
            val shift = index / 4
            log.writeText(buildString {
                for (i in facts.indices) {
                    val (body, value) = facts[(i + shift) % facts.size]
                    append("<!-- $date ${10 + i}:00:00 -->\n$body$value。\n")
                }
            })
            val recall = MemoryRecall.task(listOf(log.name to log), item.question).orEmpty()
            val noise = JSONArray().put(item.otherAttribute.second).put(item.otherTopic.second)
            println(JSONObject().put("pair", index + 1).put("type", item.type)
                .put("user", item.question).put("recall", recall)
                .put("a", item.a.second).put("b", item.b.second).put("noise", noise).toString())
        }
    } finally {
        check(root.deleteRecursively()) { "无法清理合成日志目录：$root" }
    }
}
