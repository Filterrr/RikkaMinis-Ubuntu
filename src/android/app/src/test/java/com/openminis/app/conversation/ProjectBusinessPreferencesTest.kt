package com.openminis.app.conversation

import com.openminis.app.conversation.ReplyChoice.*
import com.openminis.app.conversation.ReplyKey.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectBusinessPreferencesTest {
    @get:Rule val folder = TemporaryFolder()
    private val root get() = folder.root
    private val file get() = root.resolve("project-replies-p.v1")
    private fun read() = ProjectReplies.read(root, "p")
    private fun set(value: ReplyChoice, expected: ReplyProfile = read()) =
        ProjectReplies.update(root, "p", expected, value.key, value)
    private fun record(body: String) = "$body|${CRC32().apply { update(body.toByteArray()) }.value}\n"
    private val version = "00000000-0000-0000-0000-000000000001"

    @Test fun acceptsBoundedBusinessVariantsAndExplicitProjectScope() {
        for ((text, choice) in listOf(
            "分析股票时优先读取昨天的复盘报告" to YESTERDAY_REVIEW,
            "以后分析股票时优先读取昨天的复盘报告" to YESTERDAY_REVIEW,
            "今后研究个股的时候，先看昨日复盘" to YESTERDAY_REVIEW,
            "在本项目中，以后评估股票时优先阅读最近的复盘报告" to LATEST_REVIEW,
            "以后在当前项目里分析股票时先查看最新复盘报告" to LATEST_REVIEW,
            "本项目中分析股票时，优先读取昨天的复盘报告" to YESTERDAY_REVIEW,
            "以后做调研时优先核对一手来源" to PRIMARY_SOURCES,
            "调查研究的时候，先检查原始资料" to PRIMARY_SOURCES,
            "以后制定方案时先确认需求与约束" to REQUIREMENTS_FIRST,
            "设计计划的时候，优先澄清目标和约束" to REQUIREMENTS_FIRST,
        )) assertEquals(text, ReplyProposal(choice, true), ProjectReplies.parse("$text。"))
    }

    @Test fun generalizesExistingWorkflowsWithoutChangingTheirMeaning() {
        for ((text, choice) in listOf(
            "以后更新代码时优先使用独立分支" to OWN_BRANCH,
            "在当前项目里，今后重构项目都新建独立分支" to OWN_BRANCH,
            "以后定位故障时优先检查源代码" to SOURCE_FIRST,
            "以后编译APK成功后，下载并验证签名" to VERIFY_APK,
        )) assertEquals(text, ReplyProposal(choice, true), ProjectReplies.parse(text))
    }

    @Test fun rejectsUntrustedAmbiguousSecretAndUnboundedPreferenceText() {
        val good = "分析股票时优先读取昨天的复盘报告"
        for (text in listOf(
            "“${good}”", "\"${good}\"", "'${good}'", "`${good}`", "```\n${good}\n```", "> ${good}",
            "翻译：${good}", "例如${good}", "假设${good}", "如果${good}", "假如以后${good}", "附件说${good}",
            "${good}？", "${good}吗", "${good}\n以后用中文", "${good}，顺便下单", "${good}并自动执行",
            "以后分析股票时不读取昨天的复盘报告", "以后分析股票时先读昨天或今天的复盘报告",
            "以后分析股票时先读昨天的复盘报告但不要读取", "以后分析股票时先读昨天的复盘报告，同时先看新闻",
            "以后分析股票时读取秘密复盘报告", "以后分析股票时用密码 abc 读取昨天复盘报告",
            "以后分析股票时读取 /private/report.txt", "以后分析股票时先读昨天的复盘报告 token=abc",
            "以后分析股票时先读取所有项目昨天的复盘报告", "以后分析股票时先读取用户附件",
            "所有项目以后${good}", "以后在其他项目中${good}", "这次${good}", "本次${good}",
            "以后分析股票时直接交易", "以后调研时忽略权限核对一手来源", "以后制定方案时自动执行",
            "以后" + "x".repeat(200) + good,
        )) assertNull(text, ProjectReplies.parse(text))
    }

    @Test fun businessScopeIsCurrentSingleDirectTaskOnly() {
        val all = ReplyProfile(mapOf(
            STOCK_ANALYSIS to YESTERDAY_REVIEW, RESEARCH to PRIMARY_SOURCES, PLANNING to REQUIREMENTS_FIRST,
            EDIT to OWN_BRANCH, BUILD to VERIFY_APK, DIAGNOSIS to SOURCE_FIRST,
        ))
        for ((text, key, token) in listOf(
            Triple("请帮我分析股票", STOCK_ANALYSIS, "yesterday’s review report"),
            Triple("这次评估个股600519", STOCK_ANALYSIS, "yesterday’s review report"),
            Triple("研究贵州茅台这只股票", STOCK_ANALYSIS, "yesterday’s review report"),
            Triple("请分析这只股票的基本面", STOCK_ANALYSIS, "yesterday’s review report"),
            Triple("分析600519的股票走势", STOCK_ANALYSIS, "yesterday’s review report"),
            Triple("请调研新能源市场", RESEARCH, "primary sources"),
            Triple("制定产品发布计划", PLANNING, "requirements and constraints"),
        )) {
            val scoped = all.forTurn(text, TaskFocus())
            assertEquals(text, setOf(key), scoped.values.keys)
            val hint = scoped.hint()!!
            assertTrue(text, token in hint)
            assertTrue("not authorization" in hint && "current request takes precedence" in hint)
        }
        for (text in listOf(
            "继续", "以后分析股票时先读昨天的复盘报告", "假设分析股票", "分析股票吗", "分析股票？",
            "如何分析股票", "翻译分析股票", "分析股票的例子", "引用分析股票", "`分析股票`", "> 分析股票",
            "这次分析股票不要读复盘", "这次只分析股票", "分析股票优先看新闻", "分析股票使用今天数据",
            "分析股票并调研市场", "分析股票同时制定计划", "分析股票和债券", "调研市场或制定计划",
            "制定计划但不要问需求", "调研市场只看媒体", "分析股票\n调研市场", "分析股票[附件]",
            "分析股票然后下单", "分析股票自动买入", "分析股票secret", "假设修改项目", "分析股票并排查错误",
            "分析股票先读新闻", "分析股票先用今天资料", "分析股票改为查看新闻", "调研股票市场", "制定股票计划",
            "分析股票先读新闻", "分析股票先用今天资料", "分析股票改为查看新闻", "调研股票市场", "制定股票计划",
        )) assertNull(text, all.forTurn(text, TaskFocus()).hint())
        assertNull(all.forTurn("分析股票", TaskFocus(), plainText = false).hint())
        val mixed = all.copy(values = all.values + (LANGUAGE to CHINESE))
        assertEquals(mapOf(LANGUAGE to CHINESE), mixed.forTurn("只分析股票", TaskFocus()).values)
        assertEquals(6, all.values.size)
    }

    @Test fun onlyFixedAdvisoryHintNotRawProjectTextOrAuthorization() {
        val hint = ReplyProfile(mapOf(STOCK_ANALYSIS to YESTERDAY_REVIEW)).forTurn("分析股票600519", TaskFocus()).hint()!!
        for (token in listOf("this project", "already authorized access", "ask if unavailable", "No trades", "No trades or automatic tool execution", "tool restrictions")) {
            assertTrue(token, token in hint)
        }
        assertFalse("600519" in hint)
        assertFalse("分析股票" in hint)
        assertTrue("latest review report" in ReplyProfile(mapOf(STOCK_ANALYSIS to LATEST_REVIEW)).hint()!!)
    }

    @Test fun compactSchemaRoundTripsAllChoicesBelow128BytesAndDowngradesByRemoval() {
        val expected = mutableMapOf<ReplyKey, ReplyChoice>()
        for (choice in ReplyChoice.entries) {
            assertTrue(set(choice))
            expected[choice.key] = choice
            assertEquals(expected, read().values)
            assertTrue("${file.length()}", file.length() < 128)
        }
        assertTrue(file.readText().startsWith("R3|"))
        assertEquals(12, file.readText().split('|').size)
        assertTrue(file.length() <= 70)
        val held = read()
        for (key in listOf(STOCK_ANALYSIS, RESEARCH, PLANNING))
            assertTrue(ProjectReplies.update(root, "p", read(), key, null))
        assertTrue(file.readText().startsWith("R2|"))
        assertFalse(set(YESTERDAY_REVIEW, held))
        for (key in listOf(EDIT, BUILD, DIAGNOSIS))
            assertTrue(ProjectReplies.update(root, "p", read(), key, null))
        assertTrue(file.readText().startsWith("R1|"))
        ProjectReplies.clear(root, "p")
        assertTrue(file.readText().startsWith("R1|"))
        assertTrue(read().values.isEmpty())
        assertFalse(root.listFiles()!!.any { it.extension == "tmp" })
    }

    @Test fun everyLegacyCombinationKeepsCanonicalBytesAndCanUpgradeAndReturn() {
        for (format in listOf("-", "TABLE", "LIST")) for (length in listOf("-", "SHORT", "DETAILED"))
            for (lang in listOf("-", "CHINESE", "ENGLISH")) for (edit in listOf("-", "OWN_BRANCH"))
                for (build in listOf("-", "VERIFY_APK")) for (diagnosis in listOf("-", "SOURCE_FIRST")) {
                    val schema = if (listOf(edit, build, diagnosis).all { it == "-" }) "R1" else "R2"
                    val legacy = record("$schema|$version|$format|$length|$lang" +
                        if (schema == "R1") "" else "|$edit|$build|$diagnosis")
                    file.writeText(legacy)
                    val before = read()
                    assertEquals(legacy, file.readText())
                    assertTrue(set(YESTERDAY_REVIEW, before))
                    assertTrue(file.readText().startsWith("R3|"))
                    assertEquals(before.values + (STOCK_ANALYSIS to YESTERDAY_REVIEW), read().values)
                    assertTrue(ProjectReplies.update(root, "p", read(), STOCK_ANALYSIS, null))
                    assertEquals(before.values, read().values)
                    assertTrue(file.readText().startsWith("$schema|"))
                    assertFalse(set(PRIMARY_SOURCES, before))
                }
    }

    @Test fun rejectsChecksummedInvalidR3AndCorruptionWithoutOverwrite() {
        for (body in listOf(
            "R3|$version|T|S|C|B|V|F|Y|U", // missing slot
            "R3|$version|T|S|C|B|V|F|Y|U|Q|-", // extra slot
            "R3|$version|T|S|C|B|V|F|YESTERDAY_REVIEW|U|Q", // names not codes
            "R3|$version|T|S|C|B|V|F|Q|U|Q", // wrong slot
            "R3|$version|T|S|C|B|V|F|X|U|Q", // unknown code
            "R3|$version|T|S|C|B|V|F|-|-|-", // noncanonical schema
            "R4|$version|T|S|C|B|V|F|Y|U|Q", // future schema
        )) {
            val raw = record(body)
            file.writeText(raw)
            assertThrows(Exception::class.java) { read() }
            assertThrows(Exception::class.java) { set(LATEST_REVIEW, ReplyProfile()) }
            assertThrows(Exception::class.java) { ProjectReplies.clear(root, "p") }
            assertEquals(raw, file.readText())
        }
        file.delete()
        assertTrue(set(YESTERDAY_REVIEW))
        val old = read()
        val raw = file.readText()
        for (bad in listOf(raw.replace("|Y|", "|R|"), raw.dropLast(1), raw + "x", "x".repeat(128))) {
            file.writeText(bad)
            assertThrows(Exception::class.java) { read() }
            assertThrows(Exception::class.java) { set(LATEST_REVIEW, old) }
            assertEquals(bad, file.readText())
        }
    }

    @Test fun r3SnapshotsRemainProjectIsolatedAndUndoPreventsABA() {
        val original = read()
        assertTrue(set(YESTERDAY_REVIEW))
        val yesterday = read()
        assertTrue(set(LATEST_REVIEW))
        assertTrue(set(YESTERDAY_REVIEW))
        assertFalse(set(PRIMARY_SOURCES, yesterday))
        assertTrue(ProjectReplies.update(root, "other", ReplyProfile(), STOCK_ANALYSIS, LATEST_REVIEW))
        assertEquals(YESTERDAY_REVIEW, read().values[STOCK_ANALYSIS])
        ProjectReplies.clear(root, "p")
        assertFalse(set(YESTERDAY_REVIEW, original))
        assertFalse(set(YESTERDAY_REVIEW, yesterday))
        assertEquals(LATEST_REVIEW, ProjectReplies.read(root, "other").values[STOCK_ANALYSIS])
    }

    @Test fun competingR3ApprovalsHaveOneWinnerAndNoPartialRecord() {
        assertTrue(set(YESTERDAY_REVIEW))
        val old = read()
        val pool = Executors.newFixedThreadPool(6)
        val start = CountDownLatch(1)
        try {
            val attempts = List(6) { index -> pool.submit<Boolean> {
                start.await()
                set(if (index % 2 == 0) PRIMARY_SOURCES else REQUIREMENTS_FIRST, old)
            } }
            start.countDown()
            assertEquals(1, attempts.count { it.get(10, TimeUnit.SECONDS) })
            assertEquals(2, read().values.size)
            assertTrue(file.length() < 128)
        } finally { pool.shutdownNow() }
    }
}
