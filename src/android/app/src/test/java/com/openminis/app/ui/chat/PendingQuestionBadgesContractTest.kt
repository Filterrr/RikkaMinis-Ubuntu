package com.openminis.app.ui.chat

import com.openminis.app.ProductionSources
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [feat/assistant-question-badges] 三处提示的源码级接线守卫。
 *
 * 这些 UI 都在 ChatScreen / ChatHistoryDrawer 这种巨型文件里，本地 harness
 * 编不了（缺 Compose 依赖树），所以只能钉源码契约：删了哪根线、传错哪个参数，
 * 这里立刻红，而不是等 CI 25 步跑完才看见。
 */
class PendingQuestionBadgesContractTest {
    private val chat by lazy { ProductionSources.read("ui/chat/ChatScreen.kt") }
    private val drawer by lazy { ProductionSources.read("ui/chat/ChatHistoryDrawer.kt") }
    private val viewModel by lazy { ProductionSources.read("ui/chat/ChatViewModel.kt") }
    private val dao by lazy { ProductionSources.read("data/db/PendingQuestionEntity.kt") }
    private val repository by lazy { ProductionSources.read("data/repository/ChatRepository.kt") }
    private val banner by lazy { ProductionSources.read("ui/chat/PendingQuestionBanner.kt") }

    @Test
    fun `global pending flow exists end to end`() {
        // DAO → Repository → ViewModel → 两个界面，任何一环断掉徽标就是死的。
        assertTrue("DAO must expose a global pending flow", dao.contains("fun observeAllPending(): Flow<List<PendingQuestionEntity>>"))
        assertTrue("repository must surface it", repository.contains("fun observePendingQuestions()"))
        assertTrue("view model must expose it", viewModel.contains("val allPendingQuestions: StateFlow<List<PendingQuestionEntity>>"))
        assertTrue("view model must subscribe at init", viewModel.contains("observeAllPendingQuestions()"))
        assertTrue("chat screen must collect it", chat.contains("viewModel.allPendingQuestions.collectAsState()"))
        assertTrue("drawer must collect it", drawer.contains("chatRepository.observePendingQuestions()"))
    }

    @Test
    fun `in-chat button jumps to the next question card`() {
        assertTrue(chat.contains("nextPendingQuestionIndex(pendingQuestionCursor, pendingAssistantQuestions.size)"))
        assertTrue(chat.contains("pendingQuestionItemIndex("))
        assertTrue(chat.contains("tracedScrollToItem(\"PENDING-Q\""))
        // 列表还没量出来时必须退到底部，而不是瞎滚到一个猜出来的下标。
        assertTrue(chat.contains("safeBottomScrollIndex(listState.layoutInfo.totalItemsCount)"))
        assertTrue(chat.contains("R.string.assistant_question_jump_button"))
    }

    @Test
    fun `banner only counts other conversations and opens the drawer`() {
        assertTrue(banner.contains("if (sessionCount <= 0 || questionTotal <= 0) return"))
        assertTrue(banner.contains("R.string.assistant_question_other_chats"))
        assertTrue(chat.contains("otherSessionPendingCount(pendingCountsBySession, sessionId)"))
        assertTrue(chat.contains("otherSessionPendingTotal(pendingCountsBySession, sessionId)"))
        assertTrue(chat.contains("historyDrawerScope.launch { historyDrawerState.open() }"))
    }

    @Test
    fun `session rows and date groups carry the count`() {
        assertTrue(drawer.contains("pendingQuestionCount = pendingCounts[session.id] ?: 0"))
        assertTrue(drawer.contains("groupPendingQuestionCount(group.map { it.id }, pendingCounts)"))
        assertTrue(drawer.contains("if (pendingQuestionCount > 0)"))
        assertTrue(drawer.contains("if (pendingQuestions > 0)"))
    }

    @Test
    fun `badge strings exist in both languages`() {
        val root = ProductionSources.mainRoot()!!.parentFile.parentFile.parentFile.parentFile
        val english = File(root, "res/values/strings.xml").readText()
        val chinese = File(root, "res/values-zh/strings.xml").readText()
        val keys = listOf(
            "assistant_question_jump_button",
            "assistant_question_jump_hint",
            "assistant_question_other_chats",
            "assistant_question_other_chats_action",
            "assistant_question_row_badge",
            "assistant_question_group_badge",
        )
        for (base in listOf(english, chinese)) for (key in keys) {
            assertTrue("missing $key", base.contains("name=\"$key\""))
        }
    }
}
