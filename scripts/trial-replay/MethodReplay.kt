package com.openminis.app.conversation

import com.openminis.app.data.repository.MemoryRepository
import java.io.File
import java.nio.file.Files

/** Offline scorer-to-fragment check. No user, model, setting or approval data. */
fun main() {
    val root = Files.createTempDirectory("context-replay-").toFile()
    try {
        val cases = linkedMapOf(
            "plain" to "github-ops", "use" to "use github-ops", "zh" to "采用 github-ops",
            "width" to "ＧＩＴＨＵＢ－ＯＰＳ", "success" to "github-ops 验证成功",
            "ban" to "禁止使用 github-ops", "revise" to "不再使用 github-ops",
            "failed" to "github-ops 已失败", "revert" to "github-ops 已撤回",
            "pending" to "github-ops 尚未验证", "ask" to "能否用 github-ops？",
            "quote" to "原话是「使用 github-ops」", "if" to "如果使用 github-ops",
            "en" to "do not use github-ops", "avoid" to "avoid github-ops",
            "broken" to "github-ops failed", "negative" to "github-ops is not recommended",
            "version" to "github-ops-v2", "sibling" to "github-ops.extra", "prefix" to "alt-github-ops",
            "other" to "android-dev", "multi" to "github-ops\n已弃用", "switch" to "从 github-ops 改为其他方案",
            "fence" to "`github-ops`"
        )
        println("task,case,weight,expected,score,base_hit,trial_hit,base_first,trial_first,shadow_same,reset_same,anchor_retained")
        for (task in listOf("构建", "release")) for ((name, phrase) in cases) for (weight in listOf(3,-3)) {
            val dir = File(root,"scope").apply { mkdirs() }
            val index = if (weight > 0) 1 else 2
            val log = (1..13).joinToString("") { i ->
                val label = if (i == index) phrase else "neutral"
                "<!-- 2026-01-01 ${i.toString().padStart(2,'0')}:00:00 -->\n$task $label ITEM${100+i}\n"
            }
            File(dir,"2026-01-01.md").writeText(log)
            val scores = mapOf("github-ops" to weight)
            val repo = MemoryRepository(root).inProject(dir)
            fun recall(apply: Boolean, active: Boolean) = checkNotNull(repo.loadTaskDailyMemoryFragment(task,
                tieScore = if (active) ({ body -> ProjectRanking.memoryScore(body,scores) }) else null,
                applyFeedback = apply, onComparison = {}))
            val base = recall(false,false)
            val trial = recall(true,true)
            val target = "ITEM${100+index}"
            val expected = if (name in setOf("plain","use","zh","width","success")) weight else 0
            val score = ProjectRanking.memoryScore("$task $phrase ITEM${100+index}", scores)
            fun first(s: String) = Regex("ITEM[0-9]+").find(s)!!.value
            println(listOf(task,name,weight,expected,score,target in base,target in trial,first(base),first(trial),
                base == recall(false,true),base == recall(true,false),"ITEM113" in trial).joinToString(","))
        }
    } finally { root.deleteRecursively() }
}
