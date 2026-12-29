package com.openminis.app.conversation

import com.openminis.app.data.repository.MemoryRecall
import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject

private data class MetadataCase(
    val type: String,
    val question: String,
    val a: Pair<String, String>,
    val b: Pair<String, String>,
    val otherAttribute: Pair<String, String>,
    val otherTopic: Pair<String, String>
)

private val metadataCases = listOf(
    MetadataCase("scope", "去芦糖园摘果，我该在哪儿领篮子？",
        "芦糖园摘果活动，散客领篮子的地点是" to "鹊尾亭",
        "芦糖园摘果活动，团体游客领篮子的地点是" to "藤茶屋",
        "芦糖园摘果活动统一还篮子的地点是" to "石榴廊",
        "芦糖园采花活动领篮子的地点是" to "竹露台"),
    MetadataCase("explicit", "枝月书屋的绘本借回家能留多久？",
        "枝月书屋的绘本外借期限为" to "十四天",
        "枝月书屋的杂志外借期限为" to "七天",
        "枝月书屋的绘本预约到书后保留" to "三天",
        "枝月阅读车的绘本外借期限为" to "二十一天"),
    MetadataCase("list", "给我列个用料单吧，杏铃茶课的冷泡和热泡每壶各放多少茶叶？",
        "杏铃茶课冷泡每壶的茶叶用量是" to "六克",
        "杏铃茶课热泡每壶的茶叶用量是" to "四克",
        "杏铃茶课冷泡每壶的冰糖用量是" to "八克",
        "杏铃调饮课热泡每壶的茶叶用量是" to "五克"),
    MetadataCase("conflict", "苔灯集周五夜市最晚几点得收完摊？",
        "苔灯集现行摊主须知规定周五夜市的收摊截止时间为" to "21:20",
        "苔灯集现行场地公约规定周五夜市的收摊截止时间为" to "21:50",
        "苔灯集周五夜市停止售卖的时间为" to "20:55",
        "苔灯花市周五夜市的收摊截止时间为" to "22:15"),

    MetadataCase("scope", "我在雀塘棋社下棋，计时钟每方调几分钟？",
        "雀塘棋社快棋局的计时钟每方设为" to "十分钟",
        "雀塘棋社慢棋局的计时钟每方设为" to "四十五分钟",
        "雀塘棋社两局之间的休息时间是" to "八分钟",
        "雀塘棋院快棋局的计时钟每方设为" to "十二分钟"),
    MetadataCase("explicit", "坐绵云小火车走林间线，想下车拍照，哪站能下？",
        "绵云小火车林间线唯一允许下车拍照的站点是" to "鹿苔站",
        "绵云小火车湖畔线唯一允许下车拍照的站点是" to "浮叶站",
        "绵云小火车林间线的始发站是" to "岩燕站",
        "绵云观光巴士林间线唯一允许下车拍照的站点是" to "葵坡站"),
    MetadataCase("list", "栎豆面包房哪天歇业呀？东店和西店每周的店休日都说说。",
        "栎豆面包房东店每周的店休日是" to "星期二",
        "栎豆面包房西店每周的店休日是" to "星期四",
        "栎豆面包房东店每周的新品试吃日是" to "星期六",
        "栎豆甜汤铺西店每周的店休日是" to "星期一"),
    MetadataCase("conflict", "给梨涡合唱社春季专场做节目单，整场第一首到底写哪首？",
        "梨涡合唱社现行演出单指定春季专场的第一首曲目为" to "《瓦檐听雨》",
        "梨涡合唱社现行舞台流程表指定春季专场的第一首曲目为" to "《渡口拾星》",
        "梨涡合唱社春季专场的压轴曲目为" to "《晚风折纸》",
        "梨涡弦乐社春季专场的第一首曲目为" to "《池边来信》"),

    MetadataCase("scope", "去星柚滑冰馆租鞋，我得交多少押金？",
        "星柚滑冰馆会员租鞋每双的押金是" to "60元",
        "星柚滑冰馆非会员租鞋每双的押金是" to "95元",
        "星柚滑冰馆租鞋每双的租金是" to "25元",
        "星柚轮滑馆会员租鞋每双的押金是" to "80元"),
    MetadataCase("explicit", "斑竹扎染课上做方巾，用什么布来着？",
        "斑竹扎染课做方巾指定的布料是" to "棉纱布",
        "斑竹扎染课做桌旗指定的布料是" to "亚麻布",
        "斑竹扎染课做方巾时垫在桌上的布料是" to "防水帆布",
        "斑竹刺绣课做方巾指定的布料是" to "真丝绉布"),
    MetadataCase("list", "弯芽菜园的萝卜和豆角都要种，株距分别留多少？",
        "弯芽菜园的萝卜种植株距定为" to "12厘米",
        "弯芽菜园的豆角种植株距定为" to "28厘米",
        "弯芽菜园的豆角种植行距定为" to "65厘米",
        "弯芽试验田的萝卜种植株距定为" to "16厘米"),
    MetadataCase("conflict", "参加云螺拼画赛成人组决赛，一队到底得凑齐几个人？",
        "云螺拼画赛现行报名章程要求成人组决赛每队上场人数恰好为" to "四人",
        "云螺拼画赛现行裁判手册要求成人组决赛每队上场人数恰好为" to "六人",
        "云螺拼画赛成人组决赛每队的替补名额为" to "两人",
        "云螺拼字赛成人组决赛每队上场人数恰好为" to "三人"),

    MetadataCase("scope", "我做芋灯陶课的杯子，杯把得捏成什么形状？",
        "芋灯陶课早餐杯的杯把规定做成" to "半月形",
        "芋灯陶课咖啡杯的杯把规定做成" to "水滴形",
        "芋灯陶课两款杯子的杯底都做成" to "正圆形",
        "芋灯玻璃课早餐杯的杯把规定做成" to "方环形"),
    MetadataCase("explicit", "槐米影厅周末的早场，开映前多久能进场啊？",
        "槐米影厅周末早场允许观众在开映前入场，提前时长为" to "十八分钟",
        "槐米影厅周末晚场允许观众在开映前入场，提前时长为" to "二十五分钟",
        "槐米影厅周末早场的映后交流时长为" to "十二分钟",
        "槐米露天影院周末早场允许观众在开映前入场，提前时长为" to "三十分钟"),
    MetadataCase("list", "松泡手账课的封面和内页各用哪种纸？两样都帮我记下。",
        "松泡手账课的封面用纸是" to "牛皮纸",
        "松泡手账课的内页用纸是" to "道林纸",
        "松泡手账课的封面装饰贴用纸是" to "镭射纸",
        "松泡画册课的内页用纸是" to "铜版纸"),
    MetadataCase("conflict", "去桐果旧物节换书，手里这张普通券究竟能换几本？",
        "桐果旧物节现行换书细则规定每张普通券的固定换书数量为" to "两本",
        "桐果旧物节现行兑换台告示规定每张普通券的固定换书数量为" to "三本",
        "桐果旧物节领取一张普通券需要捐书" to "五本",
        "桐果读书节每张普通券的固定换书数量为" to "四本")
)

fun main() {
    val metadataRoot = Files.createTempDirectory("final-holdout-").toFile()
    try {
        val date = "2026-05-16"
        val log = File(metadataRoot, "$date.md")
        for ((index, item) in metadataCases.withIndex()) {
            // 摘录时间不表示生效先后；每四题轮换一次事实位置。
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
        check(metadataRoot.deleteRecursively()) { "无法清理合成日志目录：$metadataRoot" }
    }
}
