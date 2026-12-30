package com.openminis.app.data.db

import android.content.Context
import androidx.room.*
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.openminis.app.conversation.*
import java.io.File
import java.util.concurrent.Callable

@Entity(tableName = "project_reply_heads")
internal data class ProjectReplyHead(@PrimaryKey val projectId: String, val revision: String)

@Entity(tableName = "project_reply_events", indices = [Index(value = ["confirmationId"], unique = true)])
internal data class ProjectReplyEvent(
    @PrimaryKey val eventId: String,
    val projectId: String, val ordinal: Int, val revision: String,
    val preferenceKey: String?, val choice: String?, val action: String, val createdAt: Long,
    val provenance: String, val confirmationId: String?, val sessionId: String?,
    val bindingRevision: Long?, val composerRevision: Long?, val draft: Boolean?,
)

@Entity(tableName = "project_reply_active", primaryKeys = ["projectId", "preferenceKey"])
internal data class ProjectReplyActive(val projectId: String, val preferenceKey: String, val choice: String, val eventId: String)

@Dao
internal interface ProjectReplyDao {
    @Query("SELECT * FROM project_reply_heads WHERE projectId = :id") fun head(id: String): ProjectReplyHead?
    @Query("SELECT * FROM project_reply_events WHERE projectId = :id ORDER BY ordinal") fun events(id: String): List<ProjectReplyEvent>
    @Query("SELECT * FROM project_reply_active WHERE projectId = :id") fun active(id: String): List<ProjectReplyActive>
    @Insert(onConflict = OnConflictStrategy.ABORT) fun insertHead(row: ProjectReplyHead)
    @Insert(onConflict = OnConflictStrategy.ABORT) fun append(rows: List<ProjectReplyEvent>)
    @Insert(onConflict = OnConflictStrategy.ABORT) fun materialize(rows: List<ProjectReplyActive>)
    @Query("UPDATE project_reply_heads SET revision = :next WHERE projectId = :id AND revision = :expected")
    fun compareAndSet(id: String, expected: String, next: String): Int
    @Query("DELETE FROM project_reply_active WHERE projectId = :id") fun deleteActive(id: String)
    @Query("DELETE FROM project_reply_events WHERE projectId = :id") fun deleteEvents(id: String)
    @Query("DELETE FROM project_reply_heads WHERE projectId = :id") fun deleteHead(id: String)
}

@Database(entities = [ProjectReplyHead::class, ProjectReplyEvent::class, ProjectReplyActive::class], version = 1, exportSchema = false)
internal abstract class ProjectReplyDatabase : RoomDatabase() {
    abstract fun replies(): ProjectReplyDao
    companion object {
        @Volatile private var instance: ProjectReplyDatabase? = null
        internal fun open(context: Context, path: File): ProjectReplyDatabase =
            Room.databaseBuilder(context.applicationContext, ProjectReplyDatabase::class.java, path.absolutePath)
                .openHelperFactory { configuration ->
                    val original = configuration.callback
                    FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                        .name(configuration.name).callback(object : SupportSQLiteOpenHelper.Callback(original.version) {
                            override fun onConfigure(db: SupportSQLiteDatabase) = original.onConfigure(db)
                            override fun onCreate(db: SupportSQLiteDatabase) = original.onCreate(db)
                            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = original.onUpgrade(db, oldVersion, newVersion)
                            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = original.onDowngrade(db, oldVersion, newVersion)
                            override fun onOpen(db: SupportSQLiteDatabase) = original.onOpen(db)
                            override fun onCorruption(db: SupportSQLiteDatabase) { error("Project preference database corrupt; refusing reset") }
                        }).build())
                }.build()
        private fun get(context: Context): ProjectReplyDatabase = instance ?: synchronized(this) {
            instance ?: open(context, File(context.noBackupFilesDir, "project-replies.db")).also { instance = it }
        }
        fun store(context: Context): ReplyStorage = RoomReplyStorage(get(context))
        // Retirement marker blocks all readers before physical removal; no import can race this purge.
        fun purge(context: Context, projectId: String) = get(context).runInTransaction {
            get(context).replies().run { deleteActive(projectId); deleteEvents(projectId); deleteHead(projectId) }
        }
    }
}

internal class RoomReplyStorage(private val database: ProjectReplyDatabase) : ReplyStorage {
    override fun snapshot(projectId: String, legacy: () -> PreferenceBook,
                          update: (PreferenceBook) -> PreferenceBook?): PreferenceBook = database.runInTransaction(Callable {
        val dao = database.replies()
        val head = dao.head(projectId)
        val rows = dao.events(projectId)
        val materialized = dao.active(projectId)
        val current = if (head == null) {
            check(rows.isEmpty() && materialized.isEmpty()) { "Orphan preference rows" }
            legacy()
        } else {
            val events = rows.mapIndexed { index, row ->
                check(row.projectId == projectId && row.ordinal == index)
                val approval = row.confirmationId?.let {
                    PreferenceApproval(it, TurnScope(requireNotNull(row.sessionId), projectId, requireNotNull(row.bindingRevision)),
                        requireNotNull(row.composerRevision), requireNotNull(row.draft))
                }
                if (approval == null) check(row.sessionId == null && row.bindingRevision == null && row.composerRevision == null && row.draft == null)
                PreferenceEvent(projectId, row.eventId, row.revision, row.preferenceKey?.let { persistedEnum<ReplyKey>(it) },
                    row.choice?.let { persistedEnum<ReplyChoice>(it) }, persistedEnum<PreferenceAction>(row.action), row.createdAt,
                    persistedEnum<PreferenceProvenance>(row.provenance), approval)
            }
            PreferenceBook(projectId, head.revision, events).also { book ->
                check(materialized.toSet() == activeRows(book).toSet()) { "Preference snapshot does not match audit" }
            }
        }
        check(current.projectId == projectId)
        current.profile()
        val next = update(current) ?: current
        check(next.projectId == projectId)
        next.profile()
        check(next.events.take(current.events.size) == current.events) { "Audit is append-only" }
        if (head == null) {
            dao.insertHead(ProjectReplyHead(projectId, next.revision))
            dao.append(eventRows(next))
        } else if (next != current) {
            check(next.events.size == current.events.size + 1)
            check(dao.compareAndSet(projectId, current.revision, next.revision) == 1) { "Stale preference revision" }
            dao.append(eventRows(next).drop(current.events.size))
        }
        if (head == null || next != current) {
            dao.deleteActive(projectId)
            dao.materialize(activeRows(next))
        }
        // Legacy bytes deliberately stay untouched, including successful nested transactions.
        // The persisted head alone is the import marker; never consult legacy when it exists.
        current
    })

    // A newer or damaged database must fail closed, never silently restore the legacy file.
    private inline fun <reified T : Enum<T>> persistedEnum(value: String): T =
        enumValues<T>().singleOrNull { it.name == value }
            ?: error("Unknown persisted preference enum; refusing fallback")

    private fun activeRows(book: PreferenceBook) = book.profile().provenance.map { (key, event) ->
        ProjectReplyActive(book.projectId, key.name, event.choice!!.name, event.eventId)
    }
    private fun eventRows(book: PreferenceBook) = book.events.mapIndexed { index, event ->
        val a = event.approval
        ProjectReplyEvent(event.eventId, book.projectId, index, event.revision, event.key?.name, event.choice?.name,
            event.action.name, event.createdAt, event.provenance.name, a?.confirmationId, a?.scope?.sessionId,
            a?.scope?.bindingRevision, a?.composerRevision, a?.draft)
    }
}
