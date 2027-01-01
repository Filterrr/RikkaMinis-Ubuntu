package com.openminis.app.verification

import android.content.Context
import com.openminis.app.conversation.*
import com.openminis.app.data.db.ProjectLessonDatabase
import com.openminis.app.data.db.RoomLessonStorage
import com.openminis.app.data.db.ProjectReplyDatabase
import com.openminis.app.data.db.RoomReplyStorage
import com.openminis.app.data.repository.MemoryRecordView
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.tools.MemoryTools
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** Synthetic fixtures over real production parsers, lifecycle files and Room-generated DAOs. */
internal class LearningFixture(val context: Context, val root: File) : AutoCloseable {
    constructor(context: Context) : this(context,
        Files.createTempDirectory(context.cacheDir.toPath(), "learning-ui-").toFile())

    private var database: ProjectLessonDatabase? = null
    private var replyDatabase: ProjectReplyDatabase? = null
    private lateinit var replyStorage: RoomReplyStorage
    lateinit var storage: RoomLessonStorage
        private set
    var input = ProjectInput(TurnScope("session-one", "A", 1), 1, "", false, true, false, false)
    // A controllable suspension at a real production collaborator, not an alternate action.
    var beforeActiveProject: suspend (ProjectInput) -> Unit = {}
    var resumeTarget: ResumeTarget? = null
    val actions = ProjectActions({ root }, { input }, { beforeActiveProject(it); it.scope.projectId },
        lessonStorage = object : LessonStorage {
            override fun snapshot(projectId: String, legacy: () -> LessonBook,
                update: (LessonBook) -> LessonBook?, onCommitted: () -> Unit): LessonBook =
                storage.snapshot(projectId, legacy, update, onCommitted)
        },
        replyStorage = object : ReplyStorage {
            override fun snapshot(projectId: String, legacy: () -> PreferenceBook,
                update: (PreferenceBook) -> PreferenceBook?): PreferenceBook =
                replyStorage.snapshot(projectId, legacy, update)
        },
        bindingRecords = { records(checkNotNull(it.scope.projectId)) },
        lookup = { _, _ -> resumeTarget })

    init { root.mkdirs(); reopen() }

    fun reopen() {
        database?.close()
        replyDatabase?.close()
        database = ProjectLessonDatabase.open(context, File(root, "lessons.db"))
        storage = RoomLessonStorage(checkNotNull(database))
        replyDatabase = ProjectReplyDatabase.open(context, File(root, "replies.db"))
        replyStorage = RoomReplyStorage(checkNotNull(replyDatabase))
    }

    fun seedFiles() {
        ProjectMemorySpace.access(root, "A") { directory ->
            File(directory, "2020-01-01.md").writeText("<!-- 2020-01-01 10:00:00 -->\nAMBER-41 完整原始记录。\n\n")
            File(directory, "2021-01-01.md").writeText("<!-- 2021-01-01 10:00:00 -->\nBLUE-72 独立第二条记录。\n\n")
        }
        ProjectMemorySpace.access(root, "B") { directory ->
            File(directory, "2022-01-01.md").writeText("<!-- 2022-01-01 10:00:00 -->\nGREEN-93 另一个项目。\n\n")
        }
    }

    fun records(id: String = "A"): List<MemoryRecordView> =
        ProjectMemorySpace.access(root, id) { MemoryRepository(it).listMemoryRecords() }
    fun record(marker: String = "AMBER-41"): MemoryRecordView = records().single { marker in it.original }
    fun read(id: String = "A"): LessonBook = io { ProjectLessons.read(root, id, storage) }
    fun replies(id: String = "A"): ReplyProfile = io { ProjectReplies.read(root, id, replyStorage) }
    fun dialog(text: String, session: String = "session-one", project: String = "A"): ProjectDialog.Lessons {
        input = input.copy(text = text, revision = input.revision + 1,
            scope = TurnScope(session, project, input.scope.bindingRevision + 1))
        val result = io { actions.prepare(input, false) }
        check(result is ProjectResult.Show && result.dialog is ProjectDialog.Lessons) { "Expected lessons, got $result" }
        return result.dialog as ProjectDialog.Lessons
    }
    fun learn(dialog: ProjectDialog.Lessons, change: ProjectLessons.Change, id: String?): ProjectResult =
        io { actions.learn(dialog, change, id) }
    fun once(dialog: ProjectDialog.Lessons): ProjectResult = io { actions.once(dialog) }
    fun seedBinding(marker: String = "AMBER-41"): LessonBook {
        val d = dialog("/learn alias 设计思路 = 原始方案")
        check(learn(d, ProjectLessons.Change.Add(checkNotNull(d.proposal).lesson), record(marker).record.id) == ProjectResult.Notice.LEARNED)
        return read()
    }
    fun withdraw(): LessonBook {
        val book = read()
        check(io { ProjectLessons.change(root, "A", book,
            ProjectLessons.Change.Forget(book.history.single()), storage = storage) })
        return read()
    }
    fun recall(manual: Boolean, project: String = "A"): String = io {
        ProjectMemorySpace.access(root, project) { directory ->
            val policy = ProjectLessons.recallPolicy(directory, project, storage)
            val repository = MemoryRepository(directory)
            if (manual) MemoryTools.executeMemoryGet("{\"keywords\":\"设计思路\"}", repository,
                policy::excludes, policy::canonical, policy::resolution).output
            else repository.loadTaskDailyMemoryFragment("设计思路", resolution = policy.resolution("设计思路"),
                excludeDaily = policy::excludes).orEmpty()
        }
    }
    fun <T> io(block: suspend () -> T): T = runBlocking(Dispatchers.IO) { block() }
    override fun close() { database?.close(); database = null; replyDatabase?.close(); replyDatabase = null }
    fun delete() { close(); check(root.deleteRecursively()) }
}
