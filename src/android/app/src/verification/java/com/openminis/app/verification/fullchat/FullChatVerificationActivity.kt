package com.openminis.app.verification.fullchat

import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModelProvider
import com.openminis.app.conversation.ProjectMemorySpace
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.db.MessageEntity
import com.openminis.app.data.db.ProjectEntity
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.data.storage.SessionFileStore
import com.openminis.app.ui.chat.ChatScreen
import com.openminis.app.ui.chat.ChatViewModel
import com.openminis.app.ui.chat.ChatViewModelStore
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** Only an offline graph root. No substitute screen, owner, provider or storage. */
class FullChatVerificationActivity : ComponentActivity() {
    val fixtureId = "fullchat-" + UUID.randomUUID().toString()
    val projectId = fixtureId
    val sessionId = fixtureId
    lateinit var database: AppDatabase
        private set
    lateinit var providers: ProviderRepository
        private set
    lateinit var chats: ChatRepository
        private set
    val mounted = mutableStateOf(true)
    @Volatile var effectWorkerThreadId = 0L
        private set
    @Volatile var effectResumeThreadId = 0L
        private set

    val owner: ChatViewModel
        get() = ViewModelProvider(ChatViewModelStore.ownerFor(sessionId),
            ChatViewModel.factory(sessionId, chats, providers, applicationContext,
                memoryRepository = memory, skillRepository = null))[ChatViewModel::class.java]
    private lateinit var memory: MemoryRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(Build.VERSION.SDK_INT == 35) { "API35 emulator only" }
        check(Build.SUPPORTED_ABIS.first() == "x86_64") { "Synthetic x86_64 emulator only" }
        check(packageName == "com.rikkaminis.verification.fullchat")
        check(application.javaClass == Application::class.java) { "MinisApp must NEVER start" }
        check(packageManager.checkPermission("android.permission.INTERNET", packageName) != PackageManager.PERMISSION_GRANTED)
        database = AppDatabase.getInstance(applicationContext)
        chats = ChatRepository(database.chatDao(), SessionFileStore(applicationContext), database,
            projectDao = database.projectDao())
        providers = ProviderRepository(applicationContext)
        memory = MemoryRepository(File(noBackupFilesDir, "synthetic-global").apply { mkdirs() })
        // Tiny synthetic rows only; no device account, imported history or external path.
        runBlocking(Dispatchers.IO) {
            providers.awaitConfigLoaded()
            check(providers.config.value.instances.isEmpty()) { "Refuse configured providers" }
            check(providers.config.value.modelEntries.isEmpty())
            val now = 1_600_000_000_000L
            database.projectDao().insert(ProjectEntity(projectId, "Synthetic offline project", null,
                "projects/$projectId", null, 1, null, now, now))
            database.chatDao().insertSession(ChatSessionEntity(sessionId, "Synthetic offline chat", "",
                now, now, projectId = projectId))
            database.chatDao().insertMessage(MessageEntity("$sessionId-user", sessionId, "user",
                """[{"type":"text","value":"synthetic seed"}]""", now, sortOrder = 0))
            database.chatDao().insertMessage(MessageEntity("$sessionId-assistant", sessionId, "assistant",
                """[{"type":"text","value":"synthetic local reply"}]""", now + 1, sortOrder = 1))
            ProjectMemorySpace.access(noBackupFilesDir, projectId) { dir ->
                File(dir, "2020-01-01.md").writeText("<!-- 2020-01-01 10:00:00 -->\nAMBER-41 合成原始记录。\n\n")
            }
        }
        setContent {
            MaterialTheme {
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    effectWorkerThreadId = withContext(Dispatchers.Default) {
                        Thread.currentThread().id
                    }
                    effectResumeThreadId = Thread.currentThread().id
                }
                if (mounted.value) ChatScreen(sessionId = sessionId, chatRepository = chats,
                    providerRepository = providers, memoryRepository = memory, onBack = {})
            }
        }
    }

    /** Dispose composition before release; do not close process singleton DBs between methods. */
    fun releaseOwner() {
        check(!mounted.value)
        ChatViewModelStore.release(sessionId)
    }
}
