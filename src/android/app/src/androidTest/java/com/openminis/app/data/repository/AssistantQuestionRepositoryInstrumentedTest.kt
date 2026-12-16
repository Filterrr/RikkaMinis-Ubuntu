package com.openminis.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.db.MessageEntity
import com.openminis.app.tools.AskUserStep
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class AssistantQuestionRepositoryInstrumentedTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: AssistantQuestionRepository

    @Before fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repo = AssistantQuestionRepository(db)
        runBlocking { db.chatDao().insertSession(ChatSessionEntity(id = "s1", modelId = "m", createdAt = 1, updatedAt = 1)) }
    }

    @After fun tearDown() = db.close()

    @Test fun duplicateTapAndExpiredStepAreRejected() = runBlocking {
        val row = repo.create("s1", "tool-1", "Pick", listOf(AskUserStep("First", listOf("A", "B")), AskUserStep("Second", allowFreeText = true)))
        assertTrue(repo.answer(row.id, 0, 0, null))
        assertFalse(repo.answer(row.id, 0, 1, null))
        assertFalse(repo.answer(row.id, 1, 9, null))
        val advanced = repo.get(row.id)!!
        assertEquals(1, advanced.currentStep)
        assertEquals(listOf("A"), advanced.answers())
    }

    @Test fun invalidChoiceAndRemoteInputChoiceAreValidated() = runBlocking {
        val row = repo.create("s1", "tool-2", "Pick", listOf(AskUserStep("Pick", listOf("A", "B", "C", "D"))))
        assertFalse(repo.answer(row.id, 0, 4, null))
        assertFalse(repo.answer(row.id, 0, null, "not a choice"))
        assertTrue(repo.answer(row.id, 0, null, "C"))
        assertEquals("C", repo.get(row.id)!!.answers().single())
    }

    @Test fun repositoryRecreationRecoversProgressAndOnlyDeliversOnce() = runBlocking {
        val row = repo.create("s1", "tool-3", "Wizard", listOf(AskUserStep("Q1", listOf("Yes", "No")), AskUserStep("Q2", allowFreeText = true)))
        val toolUse = JSONObject().put("type", "toolUse").put("value", JSONObject().put("toolUseId", "tool-3").put("name", "ask_user").put("input", "{}"))
        db.chatDao().insertMessage(MessageEntity(UUID.randomUUID().toString(), "s1", "assistant", JSONArray().put(toolUse).toString(), 2, sortOrder = 0))
        assertTrue(repo.answer(row.id, 0, 0, null))
        val restored = AssistantQuestionRepository(db).getByToolUseId("tool-3")!!
        assertEquals(1, restored.currentStep)
        assertEquals(listOf("Yes"), restored.answers())
        assertTrue(repo.answer(row.id, 1, null, "details"))
        val first = repo.deliver("s1")
        assertEquals(1, first.size)
        assertEquals("delivered", repo.get(row.id)!!.status)
        assertTrue(repo.deliver("s1").isEmpty())
        val messages = db.chatDao().loadMessages("s1")
        val results = messages.flatMap { (0 until JSONArray(it.partsJson).length()).map { i -> JSONArray(it.partsJson).getJSONObject(i) } }
            .count { it.optString("type") == "toolResult" && it.optJSONObject("value")?.optString("toolUseId") == "tool-3" }
        assertEquals(1, results)
    }

    @Test fun noResultInventedWithoutMatchingToolUseAndCancelIsDurable() = runBlocking {
        val row = repo.create("s1", "tool-missing", "Cancel", listOf(AskUserStep("Q", allowFreeText = true)))
        assertTrue(repo.cancelPendingForSession("s1") > 0)
        assertEquals("cancelled", repo.get(row.id)!!.status)
        assertTrue(repo.deliver("s1").isEmpty())
        assertNotNull(repo.get(row.id)!!.resultBody())
    }
}
