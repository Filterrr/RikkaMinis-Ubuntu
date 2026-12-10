package com.openminis.app.ui.chat

import com.openminis.app.ProductionSources
import com.openminis.app.tools.SubagentSourceText
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 只读源码接线契约；不代替 Compose 交互与视觉测试。 */
class DrawerSearchWiringTest {
    private fun drawer() = SubagentSourceText.stripComments(ProductionSources.read("ui/chat/ChatHistoryDrawer.kt"))
    private fun String.compact() = replace(Regex("\\s+"), " ")

    @Test fun `search uses a basic field with a full height touch target`() {
        val source = drawer()
        assertTrue(source.contains("BasicTextField("))
        assertTrue(Regex("heightIn\\s*\\(\\s*min\\s*=\\s*48\\.dp").containsMatchIn(source))
        assertFalse("不以裁切高度伪装紧凑输入框", source.contains(".height(32.dp)"))
    }

    @Test fun `search expansion animation drives the weighted parent`() {
        val source = drawer()
        val animation = Regex("val\\s+(\\w+)\\s+by\\s+animateFloatAsState\\s*\\(").findAll(source)
            .map { it.groupValues[1] }.toList()
        assertTrue("动画值必须用于父容器 weight，而不是只画输入框内部",
            animation.any { name ->
                Regex("\\.weight\\s*\\([^)]*\\b${Regex.escape(name)}\\b[^)]*\\)").containsMatchIn(source)
            })
    }

    @Test fun `back and collapse clear the search query`() {
        val source = drawer().compact()
        val screen = ProductionSources.read("ui/chat/ChatScreen.kt").compact()
        assertTrue("独立宿主仍有返回键兜底", source.contains("BackHandler("))
        assertTrue(source.contains("class DrawerSearchState"))
        val close = source.substringAfter("fun close()", "").substringBefore("}")
        assertTrue("收起清词", Regex("query\\s*=\\s*\"\"").containsMatchIn(close))
        assertTrue("收起关闭展开态", Regex("expanded\\s*=\\s*false").containsMatchIn(close))
        assertFalse("收起不重置筛选", close.contains("DrawerFilter.ALL"))
        assertTrue("父宿主优先关闭搜索", screen.contains("historySearchState.close()"))
        assertTrue("父宿主传递共享搜索状态", Regex("searchState\\s*=\\s*historySearchState").containsMatchIn(screen))
    }

    @Test fun `both themes share one search input implementation`() {
        val source = drawer()
        assertTrue(source.contains("LocalPorcelainStyle.current"))
        assertTrue("两种主题共用操作区", Regex("\\bDrawerSearchActions\\s*\\(").findAll(source).count() == 2)
        assertTrue("两种主题共用内联编辑器", Regex("\\bSearchInlineEditor\\s*\\(").findAll(source).count() == 2)
        assertTrue("默认主题和瓷羽主题不得复制搜索输入实现",
            Regex("\\bBasicTextField\\s*\\(").findAll(source).count() == 1)
        assertFalse("默认主题不再保留另一套 OutlinedTextField 搜索框",
            Regex("\\bOutlinedTextField\\s*\\(").containsMatchIn(source))
    }

    @Test fun `all three filters are unconditional and do not auto reset empty projects`() {
        val source = drawer().compact()
        assertTrue("项目筛选要接纯逻辑", source.contains("DrawerSessionFilter.apply("))
        assertTrue("三个筛选都应渲染", source.contains("DrawerFilter.entries") ||
            source.contains("DrawerFilter.values()") || DrawerFilter.values().all { source.contains("DrawerFilter.${it.name}") })
        assertFalse("搜索时不能隐藏筛选", Regex("if\\s*\\(\\s*!search(?:Active|Expanded)\\s*\\)\\s*\\{?\\s*(?:DrawerFilter|Filter)")
            .containsMatchIn(source))
        assertTrue("筛选区在操作区之后始终调用",
            Regex("DrawerSearchActions\\([^{}]*?\\)\\s*DrawerFilterChips\\(", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(source))
        assertFalse("项目零匹配不能自动切回全部", Regex("if\\s*\\([^)]*(?:isEmpty\\(\\)|==\\s*0)[^)]*\\)\\s*\\{?\\s*\\w*[Ff]ilter\\s*=\\s*DrawerFilter.ALL")
            .containsMatchIn(source))
    }

    @Test fun `result badge and rendered rows use the same filtered collection`() {
        val source = drawer().compact()
        val rendered = Regex("items\\(\\s*(\\w+)\\s*,\\s*key\\s*=").findAll(source)
            .map { it.groupValues[1] }.toSet()
        assertTrue("结果数必须来自实际渲染的筛选结果，而非搜索原始数",
            rendered.any { name ->
                Regex("R\\.plurals\\.drawer_search_result_count\\s*,\\s*$name\\.size\\s*,\\s*$name\\.size")
                    .containsMatchIn(source)
            })
        assertTrue("原有可见性规则必须保留",
            Regex("pinnedAt\\s*!=\\s*null\\s*\\|\\|.*?messageCounts.*?>\\s*0").containsMatchIn(source))
    }

    @Test fun `asynchronous query cancellation is rethrown rather than swallowed`() {
        val source = drawer().compact()
        assertTrue(source.contains("LaunchedEffect("))
        assertTrue(source.contains("searchSessions("))
        assertTrue("搜索取消必须显式透传", Regex("catch\\s*\\(\\s*(\\w+)\\s*:\\s*CancellationException\\s*\\)\\s*\\{\\s*throw\\s+\\1\\s*}")
            .containsMatchIn(source))
        assertFalse("runCatching 默认吞 CancellationException，搜索路径不得使用旧写法",
            Regex("searchResults\\s*=\\s*runCatching").containsMatchIn(source))
    }
}
