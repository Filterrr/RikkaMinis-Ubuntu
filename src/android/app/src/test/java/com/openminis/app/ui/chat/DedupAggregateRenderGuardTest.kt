package com.openminis.app.ui.chat

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [T-dedup-pill-hide] 回归守卫（聚合渲染路径）。
 *
 * AGGREGATE_MESSAGE_ITEMS=true 之后，聊天列表实际渲染走的是
 * AssistantMessageView，而不是 buildFlatChatItems。以前 DEDUPLICATED 过滤只在
 * 扁平 builder 里有，聚合路径没过滤 —— 同一个被同回合去重丢掉的 tool_use
 * 照样渲染出第二颗一模一样的 pill，看起来就像"重复的工具调用"。
 *
 * AssistantMessageView 是纯 composable，沙箱 JVM 渲染不了，所以用源码静态断言
 * （跟 AssistantMessageShardRegressionTest 同一套用法）锁住契约：
 *  1. 共享过滤 ToolPillFilter.kt 存在，且 DEDUPLICATED 被排除；
 *  2. 聚合渲染器与扁平 builder 都先过滤可见块，不再直接使用原始 toolBlocks
 *     计算工具组；
 *  3. 底部悬浮工具条与 bottomReserve 判定同样排除 DEDUPLICATED。
 */
class DedupAggregateRenderGuardTest {

    private fun locate(relative: String): File {
        val candidates = listOf(
            File("src/android/app/src/main/java"),
            File("src/main/java"),
        )
        val root: File = candidates.firstOrNull { it.exists() }
            ?: File(System.getProperty("user.dir"))
        val file = File(root, relative)
        if (!file.exists()) fail("cannot locate $relative (tried ${file.absolutePath})")
        return file
    }

    private val chatDir = "com/openminis/app/ui/chat"

    private val filterSource: String by lazy { locate("$chatDir/ToolPillFilter.kt").readText() }
    private val rendererSource: String by lazy { locate("$chatDir/ChatAssistantMessageUI.kt").readText() }
    private val screenSource: String by lazy { locate("$chatDir/ChatScreen.kt").readText() }
    private val flatSource: String by lazy { locate("$chatDir/ChatFlatItems.kt").readText() }

    @Test
    fun `shared filter excludes DEDUPLICATED tool_use blocks`() {
        assertTrue(
            "ToolPillFilter.kt must define isDedupBookkeepingBlock filtering DEDUPLICATED tool_use",
            filterSource.contains("internal fun isDedupBookkeepingBlock") &&
                filterSource.contains("ToolBlockStatus.DEDUPLICATED"),
        )
        assertTrue(
            "visibleMessageBlocks must drop dedup bookkeeping blocks",
            filterSource.contains("internal fun visibleMessageBlocks") &&
                filterSource.contains("filterNot { isDedupBookkeepingBlock(it) }"),
        )
        assertTrue(
            "visibleToolPillBlocks must keep only non-dedup tool_use blocks",
            filterSource.contains("internal fun visibleToolPillBlocks") &&
                filterSource.contains("it.kind == \"tool_use\" && !isDedupBookkeepingBlock(it)"),
        )
    }

    @Test
    fun `aggregate renderer filters deduplicated tool blocks`() {
        // 取 AssistantMessageView 函数体那一段做断言，避免命中其他 composable。
        val start = rendererSource.indexOf("internal fun AssistantMessageView(")
        assertTrue("AssistantMessageView not found", start >= 0)
        val body = rendererSource.substring(start)
        assertTrue(
            "aggregate renderer must build visibleBlocks via visibleMessageBlocks",
            body.contains("val visibleBlocks = visibleMessageBlocks(message.toolBlocks)"),
        )
        assertTrue(
            "aggregate renderer must build its pill list via visibleToolPillBlocks",
            body.contains("visibleToolPillBlocks(visibleBlocks)"),
        )
        assertTrue(
            "aggregate renderer must iterate visibleBlocks, not message.toolBlocks",
            body.contains("visibleBlocks.forEachIndexed { index, block ->") &&
                !body.contains("message.toolBlocks.forEachIndexed"),
        )
        assertTrue(
            "aggregate renderer must not build an unfiltered tool_use pill list",
            !body.contains("message.toolBlocks.filter { it.kind == \"tool_use\" }"),
        )
    }

    @Test
    fun `flat builder reuses the shared pill filter`() {
        assertTrue(
            "buildFlatChatItems must call visibleToolPillBlocks(blocks)",
            flatSource.contains("val toolPillBlocks = visibleToolPillBlocks(blocks)"),
        )
    }

    @Test
    fun `flat builder removes dedup blocks before row calculations`() {
        val start = flatSource.indexOf("internal fun buildFlatChatItems(")
        assertTrue("buildFlatChatItems not found", start >= 0)
        val body = flatSource.substring(start)
        assertTrue(
            "flat builder must derive blocks through visibleMessageBlocks",
            body.contains("val blocks = visibleMessageBlocks(message.toolBlocks)"),
        )
        assertTrue(
            "flat builder must derive the first tool from the filtered blocks",
            body.contains("val firstToolIndex = blocks.indexOfFirst { it.kind == \"tool_use\" }"),
        )
    }

    @Test
    fun `floating tool bar excludes deduplicated blocks`() {
        val barFilterCount = Regex(
            """!isDedupBookkeepingBlock\((?:tb|it)\)""",
        ).findAll(screenSource).count()
        assertTrue(
            "floating bar + hasFloatingTools must both exclude DEDUPLICATED blocks (found $barFilterCount)",
            barFilterCount >= 2,
        )
    }
}
