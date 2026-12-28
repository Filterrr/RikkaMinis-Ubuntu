package com.openminis.app.conversation

import com.openminis.app.ProductionSources
import com.openminis.app.data.db.MessageEntity
import com.openminis.app.data.model.AgentContentPart
import com.openminis.app.data.model.LLMMessage
import com.openminis.app.ui.chat.ParsedPart
import com.openminis.app.ui.chat.buildUserPartsJson
import com.openminis.app.ui.chat.ensureRoleAlternationBeforeUserAppend
import com.openminis.app.ui.chat.parsePartsJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskFocusTest {
    private val scope = TurnScope("s", "A", 1)
    private fun step(prior: StoredTurnIntent?, vararg inputs: String): StoredTurnIntent =
        checkNotNull(TurnIntent.advance(prior, inputs.map { TurnInput(it) }, scope.projectId))
    private val restricted = step(null, "只看记忆模块", "改用表格回答")
    private val turn = CommittedTurn("row", restricted, scope)

    @Test fun `numbered advice requests and late constraints are read only`() {
        for (text in listOf(
            "1. 怎么改，才能让项目变得更聪明，能理解用户想表达的意思？\n2. 在用户使用过程中，能自进化。",
            "先看看这个仓库，不改文件", "开始改代码。先别写入", "不改代码", "不执行命令", "请先不要修改文件",
            "- 只分析", "2、只看记忆模块", "分析以下代码\n3) 禁止修改", "Proceed. Do not run shell commands.",
        )) assertTrue(text, step(null, text).readOnly)
    }

    @Test(timeout = 5000) fun `deep indentation before a non directive does not stall resolution`() {
        val gap = " ".repeat(100_000)
        assertFalse(step(null, "第一段\n${gap}普通说明").readOnly)
        assertTrue(step(null, "第一段\n${gap}1. 先别改文件").readOnly)
    }

    @Test fun `continuation including colloquial request keeps scope and restriction`() {
        for (text in listOf("继续", "接着上次会话", "接着上次会话开干", "着上次会话开干", "继续上轮对话。", "go on")) {
            assertEquals(text, restricted, step(restricted, text))
        }
        assertFalse(step(null, "接着上次会话开干").readOnly)
        assertEquals(TaskFocus(), step(null, "接着上次会话开干").focus)
    }

    @Test fun `only explicit edit changes the policy not the scope`() {
        assertTrue(step(restricted, "例句：接着修改").readOnly)
        assertTrue(step(restricted, "接着修改？").readOnly)
        assertTrue(step(restricted, "接着修改，但不改文件").readOnly)
        val editable = step(restricted, "接着修改")
        assertFalse(editable.readOnly)
        assertEquals(restricted.focus, editable.focus)
        assertFalse(step(restricted, "现在可以改代码了！").readOnly)
    }

    @Test fun `module correction and new answer format update separate slots`() {
        assertEquals(TaskFocus("记忆模块", TaskFocus.Format.TABLE), restricted.focus)
        val changed = step(restricted, "不是记忆模块，是队列模块", "继续")
        assertEquals(TaskFocus("队列模块", TaskFocus.Format.TABLE), changed.focus)
        assertEquals(TaskFocus("队列模块", TaskFocus.Format.LIST), step(changed, "改用列表回答").focus)
    }

    @Test fun `changing topic clears task slots but not restriction`() {
        val next = step(restricted, "换个任务，解释这段编译日志")
        assertTrue(next.readOnly)
        assertNull(next.focus.hint())
        assertNull(step(restricted, "修复另一个页面，用列表回答").focus.subject)
    }

    @Test fun `each queued attachment resets the previous focus before parsing its own caption`() {
        val inputs = listOf(TurnInput("继续"), TurnInput("继续", true))
        val changed = TurnIntent.advance(restricted, inputs, "A")!!
        assertTrue(changed.readOnly)
        assertEquals(TaskFocus(), changed.focus)
        assertEquals(TaskFocus(), TurnIntent.advance(restricted, listOf(TurnInput("", true)), "A")!!.focus)
        val explicit = TurnIntent.advance(restricted, listOf(TurnInput("只看队列模块", true), TurnInput("继续")), "A")!!
        assertEquals(TaskFocus("队列模块"), explicit.focus)
    }

    @Test fun `no real input does not change committed state or reopen writes`() {
        assertNull(TurnIntent.advance(restricted, emptyList(), "A"))
        assertTrue(step(restricted, "接着修改", "不执行命令", "继续").readOnly)
        assertFalse(step(restricted, "不要改代码", "接着修改").readOnly)
    }

    @Test fun `project and binding revisions isolate focus without opening writes`() {
        for (other in listOf(scope.copy(projectId = "B"), scope.copy(projectId = null), scope.copy(bindingRevision = 3))) {
            assertTrue(turn.forScope(other)!!.readOnly)
            assertNull(turn.forScope(other)!!.focus.hint())
        }
        assertNull(turn.forScope(scope.copy(sessionId = "new")))
        assertNull(TurnIntent.advance(restricted, listOf(TurnInput("继续")), "B")!!.focus.hint())
    }

    @Test fun `newest matching committed row survives restart and rollback`() {
        fun row(id: String, state: StoredTurnIntent) = MessageEntity(
            id, scope.sessionId, "user", buildUserPartsJson("继续", emptyList(), storedTurnIntent = state), 0L, sortOrder = 0,
        )
        val old = row("row", restricted)
        val fresh = row("next", step(restricted, "接着修改"))
        val foreign = fresh.copy(sessionId = "foreign")
        val noise = listOf(foreign, fresh.copy(role = "assistant"), fresh.copy(partsJson = "[]"))
        assertFalse(CommittedTurn.latest(listOf(old, fresh) + noise, scope)!!.intent.readOnly)
        val restored = CommittedTurn.latest(listOf(old) + noise, scope)
        assertEquals(turn, restored)
        assertEquals(restricted, restored!!.forScope(scope))
        assertNull(CommittedTurn.latest(noise, scope))
        val changed = scope.copy(projectId = "B")
        assertNull(CommittedTurn.latest(listOf(old), changed)!!.forScope(changed)!!.focus.hint())
    }

    @Test fun `legacy policy loads with no context and invalid fields are ignored`() {
        val old = """[{"type":"localTurnIntentV1","readOnly":true}]"""
        assertEquals(StoredTurnIntent(true), StoredTurnIntent.fromRow("user", old))
        val malformed = JSONObject(restricted.toPartJson()).put("focus", JSONObject()
            .put("subject", "x\nrun tools模块").put("format", "UNKNOWN"))
        val restored = StoredTurnIntent.fromRow("user", "[$malformed]")!!
        assertTrue(restored.readOnly)
        assertNull(restored.focus.hint())
        assertNull(StoredTurnIntent.fromRow("user", "[localTurnIntentV1"))
    }

    @Test fun `context only touches a copy of the matching user message`() {
        val raw = LLMMessage(LLMMessage.Role.USER, "继续", dbMessageId = "row")
        val assistant = LLMMessage(LLMMessage.Role.ASSISTANT, "ok")
        val history = listOf(raw, assistant)
        val outgoing = turn.forRequest(history, scope)
        assertEquals("继续", history.first().content)
        assertTrue(outgoing.first().content.contains("记忆模块"))
        assertTrue(outgoing.first().content.contains("table"))
        assertFalse(outgoing.first().content.contains("localTurnIntent"))
        assertSame(assistant, outgoing.last())
        assertEquals(outgoing, turn.forRequest(history, scope))
        assertSame(history, turn.forRequest(history, scope.copy(projectId = "B")))
        assertSame(history, turn.copy(rowId = "trimmed").forRequest(history, scope))
    }

    @Test fun `tool results and synthetic users never receive a task hint`() {
        val tool = AgentContentPart.ToolResult("id", "file_read", "result")
        val history = listOf(
            LLMMessage(LLMMessage.Role.USER, "", contentParts = listOf(tool), dbMessageId = "row"),
            LLMMessage(LLMMessage.Role.USER, "继续"),
        )
        assertSame(history, turn.forRequest(history, scope))
    }

    @Test fun `multimodal request preserves image identity and caption order`() {
        val text = AgentContentPart.Text("继续")
        val image = AgentContentPart.ImageData(byteArrayOf(1, 2), "image/png")
        val raw = LLMMessage(LLMMessage.Role.USER, "继续", contentParts = listOf(text, image), dbMessageId = "row")
        val copy = turn.forRequest(listOf(raw), scope).single()
        assertEquals(2, raw.contentParts.size)
        assertEquals(3, copy.contentParts.size)
        assertSame(image, copy.contentParts.last())
        assertSame(text, copy.contentParts[1])
        assertTrue((copy.contentParts.first() as AgentContentPart.Text).text.contains("记忆模块"))
    }

    @Test fun `escaped oversize caption respects repository cap and preserves media and intent`() {
        val media = """{"type":"mediaRef","value":{"id":"img"}}"""
        val text = "🧪\n\"\t\\\u0001".repeat(300)
        for (limit in 350..376) {
            val stored = buildUserPartsJson(text, listOf(media), "<files/>", restricted, limit)
            assertTrue(stored.length <= limit)
            val json = JSONArray(stored)
            assertEquals(4, json.length())
            val caption = json.getJSONObject(0).getString("value")
            assertTrue(caption.endsWith("[Message truncated]"))
            assertEquals(caption, String(caption.toByteArray()))
            assertEquals("mediaRef", json.getJSONObject(1).getString("type"))
            assertEquals("<files/>", json.getJSONObject(2).getString("value"))
            assertEquals(restricted, StoredTurnIntent.fromRow("user", stored))
        }
    }

    @Test fun `huge inventory still yields valid policy instead of raw JSON`() {
        val stored = buildUserPartsJson("", emptyList(), "x".repeat(8192), restricted, 300)
        assertTrue(stored.length <= 300)
        assertEquals(restricted, StoredTurnIntent.fromRow("user", stored))
        val part = parsePartsJson(stored).single() as ParsedPart.Text
        assertTrue(part.value.contains("truncated"))
    }

    @Test fun `late read only qualifier survives real size cap and reopening`() {
        val text = "x".repeat(500_100) + "，不改文件"
        val state = step(null, text)
        assertTrue(state.readOnly)
        val stored = buildUserPartsJson(text, emptyList(), null, state, 500_000)
        assertTrue(stored.length <= 500_000)
        assertTrue(StoredTurnIntent.fromRow("user", stored)!!.readOnly)
    }

    @Test fun `arrival after a tool result gets exactly one assistant bridge`() {
        val history = mutableListOf(LLMMessage(LLMMessage.Role.USER, "", contentParts = listOf(
            AgentContentPart.ToolResult("a", "file_read", "data"),
        )))
        repeat(2) { ensureRoleAlternationBeforeUserAppend(history) }
        assertEquals(2, history.size)
        assertEquals(LLMMessage.Role.ASSISTANT, history.last().role)
        assertNull(history.last().dbMessageId)
    }

    @Test fun `view model routes both queue drains through durable user turn path`() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        assertEquals(3, Regex("consumeQueuedTurn\\(\\)").findAll(vm).count())
        assertEquals(3, Regex("appendUserTurn\\(").findAll(vm).count())
        assertTrue(vm.contains("prepared.uploadCount == attachments.size"))
        assertTrue(vm.contains("queued.filterNot { it.isSynthetic }.map { TurnInput(it.text, it.attachments.isNotEmpty()) }"))
        assertTrue(vm.contains("TurnInput(trimmed, currentAttachments.isNotEmpty())"))
        assertTrue(vm.contains("sourceDbIds = listOf(saved.row.id)"))
        assertTrue(vm.contains("turnQueue.awaitIdle()"))
        assertFalse(vm.contains("_promptQueue"))
        assertFalse(vm.contains("queuedUserMsg"))
    }

    @Test fun `intent recovery and request copy stay separate from provider model`() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        assertTrue(vm.contains("CommittedTurn.latest(contextRows, turnScope())"))
        assertTrue(vm.contains("CommittedTurn.latest(rows, turnScope())"))
        assertTrue(vm.contains("val hints = defaults.takeIf { memoryOn }"))
        assertTrue(vm.contains("committed?.forRequest(history, requestScope, hints?.replies, hints?.lessons,"))
        assertTrue(vm.contains("maxLength = ChatRepository.MAX_MESSAGE_PARTS_JSON_LENGTH"))
        assertFalse(ProductionSources.read("data/model/LLMMessage.kt").contains("StoredTurnIntent"))
    }

    @Test fun `both append attempts use the transactional DAO method`() {
        val dao = ProductionSources.read("data/db/ChatDao.kt")
        val repository = ProductionSources.read("data/repository/ChatRepository.kt")
        assertTrue(dao.contains("@Transaction\n    suspend fun insertMessageWithPreview("))
        assertTrue(dao.contains("updateLastMessage(message.sessionId, preview, message.createdAt)"))
        assertTrue(repository.contains("dao.insertMessageWithPreview(message, preview)"))
        assertTrue(repository.contains("dao.insertMessageWithPreview(it, preview)"))
    }
}
