package com.openminis.app.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.openminis.app.conversation.LessonBook
import com.openminis.app.conversation.LessonStorage
import com.openminis.app.conversation.ProjectLessons
import java.io.File

// Ordered chunks keep each row well below Android's CursorWindow limits.
// All chunks commit together; a nonempty set is the per-project import marker.
@Entity(tableName = "project_lesson_chunks", primaryKeys = ["projectId", "part"])
internal data class ProjectLessonChunk(val projectId: String, val part: Int, val payload: ByteArray)

@Dao
internal interface ProjectLessonDao {
    @Query("SELECT * FROM project_lesson_chunks WHERE projectId = :id ORDER BY part")
    fun get(id: String): List<ProjectLessonChunk>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    fun put(rows: List<ProjectLessonChunk>)

    @Query("DELETE FROM project_lesson_chunks WHERE projectId = :id")
    fun delete(id: String)
}

@Database(entities = [ProjectLessonChunk::class], version = 1, exportSchema = false)
internal abstract class ProjectLessonDatabase : RoomDatabase() {
    abstract fun lessons(): ProjectLessonDao

    companion object {
        @Volatile private var instance: ProjectLessonDatabase? = null

        internal fun open(context: Context, path: File): ProjectLessonDatabase =
            Room.databaseBuilder(context.applicationContext, ProjectLessonDatabase::class.java, path.absolutePath)
                .openHelperFactory { configuration ->
                    val original = configuration.callback
                    FrameworkSQLiteOpenHelperFactory().create(
                        SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                            .name(configuration.name)
                            .callback(object : SupportSQLiteOpenHelper.Callback(original.version) {
                                override fun onConfigure(db: SupportSQLiteDatabase) = original.onConfigure(db)
                                override fun onCreate(db: SupportSQLiteDatabase) = original.onCreate(db)
                                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                                    original.onUpgrade(db, oldVersion, newVersion)
                                override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                                    original.onDowngrade(db, oldVersion, newVersion)
                                override fun onOpen(db: SupportSQLiteDatabase) = original.onOpen(db)
                                override fun onCorruption(db: SupportSQLiteDatabase) {
                                    error("Project lesson database is corrupt; refusing to reset it")
                                }
                            })
                            .build(),
                    )
                }
                .build()

        private fun get(context: Context): ProjectLessonDatabase = instance ?: synchronized(this) {
            instance ?: open(context, File(context.noBackupFilesDir, "project-lessons.db")).also { instance = it }
        }

        fun store(context: Context): LessonStorage = RoomLessonStorage(get(context))

        // Called with the durable project-retirement marker already installed.
        fun purge(context: Context, projectId: String) = get(context).lessons().delete(projectId)
    }
}

internal class RoomLessonStorage(private val database: ProjectLessonDatabase) : LessonStorage {
    private companion object {
        const val CHUNK = 128 * 1024
    }

    override fun snapshot(projectId: String, legacy: () -> LessonBook, update: (LessonBook) -> LessonBook?,
                          onCommitted: () -> Unit): LessonBook {
        val before = database.runInTransaction(java.util.concurrent.Callable {
            val dao = database.lessons()
            val stored = dao.get(projectId)
            val current = if (stored.isEmpty()) legacy() else {
                check(stored.size <= ProjectLessons.MAX_BYTES / CHUNK)
                val bytes = java.io.ByteArrayOutputStream()
                stored.forEachIndexed { index, row ->
                    check(row.projectId == projectId && row.part == index && row.payload.size in 1..CHUNK)
                    check(index == stored.lastIndex || row.payload.size == CHUNK)
                    bytes.write(row.payload)
                }
                ProjectLessons.decode(bytes.toByteArray(), projectId)
            }
            check(current.projectId == projectId)
            val next = update(current)
            if (stored.isEmpty() || (next != null && next != current)) {
                val book = next ?: current
                check(book.projectId == projectId)
                val bytes = ProjectLessons.encode(book)
                val chunks = (bytes.indices step CHUNK).mapIndexed { part, start ->
                    ProjectLessonChunk(projectId, part, bytes.copyOfRange(start, minOf(start + CHUNK, bytes.size)))
                }
                dao.delete(projectId)
                dao.put(chunks)
            }
            current
        })
        // A successful nested Room write can still be rolled back by the caller.
        // Check on this thread, before releasing the project lock. Do not queue an unlink.
        if (!database.inTransaction()) onCommitted()
        return before
    }
}
