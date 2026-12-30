package com.openminis.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ChatSessionEntity::class,
        MessageEntity::class,
        CompactMarkerEntity::class,
        WebAppShortcutEntity::class,
        FolderEntity::class,
        ArtifactEntity::class,
        ArtifactVersionEntity::class,
        ArtifactChangeSetEntity::class,
        ArtifactChangeEntity::class,
        ProjectEntity::class,
        WorkflowTemplateEntity::class,
        WorkflowTemplateVersionEntity::class,
        WorkflowRunEntity::class,
        WorkflowStepAttemptEntity::class,
        AcceptanceCheckEntity::class,
        AcceptanceResultEntity::class,
        PendingQuestionEntity::class,
    ],
    version = 23,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao

    /** [T-session-search-fts] FTS 索引与待索引队列。 */
    abstract fun messageSearchDao(): MessageSearchDao
    abstract fun webAppShortcutDao(): WebAppShortcutDao

    /** [P0-artifacts] 成果-版本-变更集。 */
    abstract fun artifactDao(): ArtifactDao

    /** [P2-project-space] 项目空间。 */
    abstract fun projectDao(): ProjectDao

    /** [P3-workflow] 工作流模板 / 运行 / 验收。 */
    abstract fun workflowDao(): WorkflowDao

    abstract fun pendingQuestionDao(): PendingQuestionDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN last_message TEXT")
                db.execSQL("ALTER TABLE sessions ADD COLUMN model_binding TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN reasoning_content TEXT")
            }
        }

        /**
         * compact_markers: add Phase-A id-first boundary columns. The legacy
         * sort_order columns stay for backfill; when both are present the
         * id-first fields win on lookup (see ChatDao.latestCompactMarker).
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE compact_markers ADD COLUMN first_kept_message_id TEXT")
                db.execSQL("ALTER TABLE compact_markers ADD COLUMN last_compacted_message_id TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_compact_markers_first_kept_message_id ON compact_markers(first_kept_message_id)")
            }
        }

        /**
         * T239: per-session thinking-mode override. Nullable so existing
         * sessions transparently keep "unset" semantics; only sessions where
         * the user explicitly chooses a level start storing a non-null value.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN thinking_override TEXT")
            }
        }

        /**
         * T-pwa-1: pwa_shortcuts table backs the home-screen PWA pinning
         * flow. Pure additive migration — no existing entity is modified
         * and no data is rewritten.
         *
         * Superseded by MIGRATION_8_9 below (Pwa → WebApp rename); kept
         * here so users who already migrated from <=6 land on a
         * consistent state before the rename runs.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS pwa_shortcuts (
                        id TEXT NOT NULL PRIMARY KEY,
                        html_path TEXT NOT NULL,
                        path_scope TEXT NOT NULL,
                        scope_context TEXT,
                        title TEXT NOT NULL,
                        icon_ref TEXT NOT NULL,
                        icon_cache_path TEXT,
                        created_at INTEGER NOT NULL,
                        source_session_id TEXT
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * compact_markers: add `version` column for marker schema versioning.
         * Mirrors iOS Phase v2 — version=1 = legacy multi-field model,
         * version=2 = simplified id-only anchor model. Existing rows default
         * to 1 so legacy resolution code keeps running for them.
         */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE compact_markers ADD COLUMN version INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * Pwa → WebApp rename: copy every row from `pwa_shortcuts` into a
         * new `webapp_shortcuts` table with identical schema, then drop
         * the old table. Row contents (UUIDs, html paths, icon refs) are
         * preserved verbatim — only the table name changes — so existing
         * in-app shortcut lists keep showing the same entries.
         *
         * Note: pinned launcher icons created before this rename still
         * carry the old `ACTION_OPEN_PWA` intent action and will be dead
         * after the upgrade (manifest no longer registers it). The user
         * has to re-pin from inside the app. Per
         * `feedback_no_destructive_git` we do NOT silently delete data —
         * the DB row stays, only the launcher-side icon dies.
         */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS webapp_shortcuts (
                        id TEXT NOT NULL PRIMARY KEY,
                        html_path TEXT NOT NULL,
                        path_scope TEXT NOT NULL,
                        scope_context TEXT,
                        title TEXT NOT NULL,
                        icon_ref TEXT NOT NULL,
                        icon_cache_path TEXT,
                        created_at INTEGER NOT NULL,
                        source_session_id TEXT
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO webapp_shortcuts (
                        id, html_path, path_scope, scope_context, title,
                        icon_ref, icon_cache_path, created_at, source_session_id
                    )
                    SELECT
                        id, html_path, path_scope, scope_context, title,
                        icon_ref, icon_cache_path, created_at, source_session_id
                    FROM pwa_shortcuts
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE IF EXISTS pwa_shortcuts")
            }
        }

        /**
         * [T-error-persist-android] messages.error_info — persist the terminal
         * error sticker on an assistant turn so the inline error survives a
         * session reload (mirrors iOS messages.error_info). Pure additive,
         * nullable column; existing rows read back NULL (= no error). No data
         * rewrite.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN error_info TEXT")
            }
        }

        /**
         * [RC15] Enforce a unique (session_id, sort_order) combination on
         * `messages`. `nextSortOrder` reads MAX(sort_order)+1 outside a
         * transaction, so two concurrent appends in the same session can race
         * onto the same value and (with the prior non-unique index) silently
         * REPLACE each other — losing a message. A unique index turns that into
         * a hard constraint violation the append path can detect and retry.
         *
         * Before creating the unique index we have to defensively renumber any
         * existing duplicate (session_id, sort_order) groups in the field — a
         * legacy DB may already contain dupes (e.g. from the race above, or an
         * odd import). Duplicate sort_order values are reassigned in ascending
         * rowid order so the resulting order is stable and the unique index can
         * be created without failing on dirty data. This is a read-then-write
         * over the full table and must run inside a transaction (Room wraps
         * each Migration in one) so the renumber + index creation are atomic.
         */
        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Renumber sort_order within each session into a dense,
                //    gap-free 0..N-1 sequence ordered by (sort_order, rowid).
                //    This repairs any legacy duplicate (session_id, sort_order)
                //    groups in the field — the exact race we're closing, also
                //    reachable via odd imports — so the unique index can be
                //    created without failing on dirty data.
                //
                //    We snapshot the rank into a temp table FIRST, then apply
                //    it. A self-referencing UPDATE whose subquery reads the
                //    table being written would see rows land in undefined order
                //    and could mis-rank; the temp table forces a single stable
                //    read pass (rank = number of rows in the same session with
                //    a strictly-lower (sort_order, rowid) tuple — the
                //    AUTOINCREMENT-free rowid is a unique, stable tiebreaker).
                db.execSQL(
                    """
                    CREATE TEMP TABLE _sort_order_renumber (
                        rowid INTEGER PRIMARY KEY,
                        new_sort_order INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO _sort_order_renumber (rowid, new_sort_order)
                    SELECT m.rowid,
                           (SELECT COUNT(*)
                            FROM messages AS other
                            WHERE other.session_id = m.session_id
                              AND (other.sort_order < m.sort_order
                                   OR (other.sort_order = m.sort_order
                                       AND other.rowid < m.rowid)))
                    FROM messages AS m
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    UPDATE messages
                    SET sort_order = (
                        SELECT new_sort_order
                        FROM _sort_order_renumber
                        WHERE _sort_order_renumber.rowid = messages.rowid
                    )
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE _sort_order_renumber")

                // 2. Drop the old non-unique index (houskeeping) and create the
                //    unique one. Room names generated indices
                //    `index_<table>_<col>_<col>`; the older non-unique index has
                //    the same name so we replace it wholesale.
                db.execSQL("DROP INDEX IF EXISTS index_messages_session_id_sort_order")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_messages_session_id_sort_order " +
                        "ON messages(session_id, sort_order)"
                )
            }
        }

        /**
         * [T-usage-attribution] messages.usage_model_id / usage_entry_id —
         * carry the identity of the provider+model that actually produced a
         * turn's token usage (recorded at persist time, after fallback
         * resolution). Pure additive, nullable columns; legacy rows read back
         * NULL and allUsageRecords falls back to sessions.model_id. No data
         * rewrite.
         */
        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN usage_model_id TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN usage_entry_id TEXT")
            }
        }

        // ---- [backup-upstream-1.14] Migrations 12→15 ------------------------
        // Ported from upstream 1.13/1.14 (version 12→14 there) so the upstream
        // backup/restore module's data-layer expectations hold in this fork.
        // The fork keeps its own usage-attribution columns (usage_model_id /
        // usage_entry_id, v11→12 above) alongside these.

        /**
         * [T-p1-delegate-task] sessions.parent_session_id / parent_tool_use_id —
         * child-session links for delegated sub-agent runs. Pure additive,
         * nullable; a build that does not know them ignores them (documented
         * skew behaviour, not data loss).
         */
        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN parent_session_id TEXT")
                db.execSQL("ALTER TABLE sessions ADD COLUMN parent_tool_use_id TEXT")
            }
        }

        /** [T-android-moveto-perf] Index for ORDER BY updated_at DESC listings. */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_sessions_updated_at " +
                        "ON sessions(updated_at)",
                )
            }
        }

        /**
         * [backup-upstream-1.14] folders table (session groups) — the storage
         * the upstream 1.14 backup/restore module syncs (BackupCategory.FOLDERS
         * → ChatDao folder methods). Column-for-column upstream FolderEntity;
         * plus the folder_id index upstream declares on ChatSessionEntity.
         */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS folders (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        icon TEXT,
                        color TEXT,
                        origin TEXT NOT NULL,
                        sort_index INTEGER NOT NULL,
                        pinned_at INTEGER,
                        description TEXT,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_sessions_folder_id " +
                        "ON sessions(folder_id)",
                )
                // [backup-upstream-1.14] per-turn attribution snapshot columns
                // (upstream 1.14's MessageEntity) — additive, nullable.
                db.execSQL("ALTER TABLE messages ADD COLUMN model_id TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN model_display_name TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN provider_type TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN provider_instance_id TEXT")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // sessions: add iOS-parity columns
                db.execSQL("ALTER TABLE sessions ADD COLUMN source TEXT")
                db.execSQL("ALTER TABLE sessions ADD COLUMN memory_enabled INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE sessions ADD COLUMN pinned_at INTEGER")
                db.execSQL("ALTER TABLE sessions ADD COLUMN edit_count INTEGER NOT NULL DEFAULT 0")

                // messages: add iOS-parity columns
                db.execSQL("ALTER TABLE messages ADD COLUMN stream_interrupt_count INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN updated_at INTEGER")

                // compact_markers: new table mirroring iOS
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS compact_markers (
                        id TEXT NOT NULL PRIMARY KEY,
                        session_id TEXT NOT NULL,
                        summary TEXT NOT NULL,
                        first_kept_sort_order INTEGER NOT NULL,
                        compacted_count INTEGER NOT NULL,
                        created_at INTEGER NOT NULL,
                        ui_boundary_sort_order INTEGER,
                        boundary_message_id TEXT,
                        FOREIGN KEY (session_id) REFERENCES sessions(id) ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_compact_markers_session_id ON compact_markers(session_id)")
            }
        }


        /**
         * [T-session-search-fts] Full-text search index for messages.
         *
         * 原搜索是 `parts_json LIKE '%kw%'`：每次按键全表扫 + 每条命中行在
         * Kotlin 侧重新解析 JSON。这里换成 FTS4 倒排索引。
         *
         * 为什么是 FTS4 不是 FTS5：minSdk 26 对应 SQLite 3.18，FTS5 从
         * 3.20 才随系统分发，早期 Android 8.x 设备没有。FTS4 从 3.7.4 起
         * 就有，全设备可用。
         *
         * 为什么 `body` 存的是切好的词流而 `plain` 存原文：unicode61 对 CJK
         * 按连续字块切词，「上下文压缩」是一个 token，搜「压缩」永远 0 命中
         * （实测）。索引侧必须把每个汉字拆成独立 token，查询侧再用短语
         * `"压 缩"` 还原子串语义。`plain` 只用于回表取不到正文时的兜底，
         * 声明成 notindexed，不占倒排表。
         *
         * 触发器而不是代码写索引：`messages` 有 4 个写入点（appendMessage、
         * 批量恢复、ConfigBackup、BackupImporter）。靠调用方自觉，漏一处
         * 就是搜索结果静默缺条。触发器在数据库层，谁写都逃不掉。
         */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE VIRTUAL TABLE IF NOT EXISTS message_search USING fts4(
                        body,
                        plain,
                        session_id,
                        message_id,
                        role,
                        created_at,
                        notindexed=plain,
                        notindexed=session_id,
                        notindexed=message_id,
                        notindexed=role,
                        notindexed=created_at,
                        tokenize=unicode61
                    )
                    """.trimIndent()
                )
                // 待索引队列。enqueued_at 为 0 表示「立刻可排空」，不做时间
                // 排序依赖；保留这一列是为了将来看是否要做增量/优先级。
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS message_search_pending (
                        message_id TEXT NOT NULL PRIMARY KEY,
                        enqueued_at INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_message_search_pending_enqueued " +
                        "ON message_search_pending(enqueued_at)"
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS message_search_ai
                    AFTER INSERT ON messages BEGIN
                        INSERT OR IGNORE INTO message_search_pending(message_id, enqueued_at)
                        VALUES(new.id, 0);
                    END
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS message_search_au
                    AFTER UPDATE OF parts_json ON messages BEGIN
                        INSERT OR IGNORE INTO message_search_pending(message_id, enqueued_at)
                        VALUES(new.id, 0);
                    END
                    """.trimIndent()
                )
                // 删除走 rowid 清理。注意 ORDER：外键级联删除 messages 时
                // AFTER DELETE 触发器仍会执行（实测 SQLite 3.45 + FK ON），
                // 所以会话删除不需要额外清理路径。
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS message_search_ad
                    AFTER DELETE ON messages BEGIN
                        DELETE FROM message_search WHERE rowid = old.rowid;
                        DELETE FROM message_search_pending WHERE message_id = old.id;
                    END
                    """.trimIndent()
                )
            }
        }

        /**
         * [P0-artifacts] 成果-版本-变更集底座。纯增量：只建四张新表，
         * 不动任何旧表/旧行。DDL 唯一来源是 `artifacts/ArtifactSchema`，
         * 迁移与 sqlite 集成测试执行的是同一份字符串列表 —— 不允许再出现
         * "迁移和测试各抄一遍"的漂移。
         *
         * 为什么不把成果塞进 `minisbak/1`：备份包是跨平台格式，新表加进去
         * 会让旧版本导入直接失败；格式 v2 再统一考虑。这里只管本地库。
         */
        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in com.openminis.app.artifacts.ArtifactSchema.statements) {
                    db.execSQL(sql)
                }
            }
        }

        /**
         * [P2-project-space] 项目表 + `sessions.project_id`。纯增量：只建
         * 一张新表、加一列 + 两个索引，旧行读回 NULL（= 不属于任何项目，
         * 与 v17 之前行为一致），不做任何数据回填。
         *
         * DDL 仍走 ProjectSchema 单一来源，迁移和 sqlite 集成测试执行同一份
         * 字符串列表。
         */
        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in com.openminis.app.project.ProjectSchema.statements) {
                    db.execSQL(sql)
                }
            }
        }

        /**
         * [P3-workflow] 工作流模板/版本/运行/步骤尝试 + 验收规则/结果。
         * 纯增量，六张新表，不动任何旧表。DDL 仍走 WorkflowSchema 单一来源。
         */
        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in com.openminis.app.workflow.WorkflowSchema.statements) {
                    db.execSQL(sql)
                }
            }
        }

        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(com.openminis.app.data.SessionComposerDraft.ADD_COLUMN)
            }
        }

        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS pending_questions (
                        id TEXT NOT NULL PRIMARY KEY,
                        session_id TEXT NOT NULL,
                        tool_use_id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        steps_json TEXT NOT NULL,
                        current_step INTEGER NOT NULL DEFAULT 0,
                        answers_json TEXT NOT NULL DEFAULT '[]',
                        status TEXT NOT NULL DEFAULT 'pending',
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_pending_questions_session_id_status ON pending_questions(session_id, status)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_pending_questions_tool_use_id ON pending_questions(tool_use_id)")
            }
        }

        /**
         * [P-project-defaults] v21 → v22：projects 加 default_thinking_level。
         * 纯增量 ALTER，旧行读回 NULL（= 不指定，行为与之前完全一致）。
         */
        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in com.openminis.app.project.ProjectSchema.v22Statements) {
                    db.execSQL(sql)
                }
            }
        }

        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(com.openminis.app.project.ProjectSchema.addBindingEpoch)
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "minis.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19)
                    .addMigrations(MIGRATION_19_20)
                    .addMigrations(MIGRATION_20_21)
                    .addMigrations(MIGRATION_21_22)
                    .addMigrations(MIGRATION_22_23)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

/**
 * [P0-artifacts] 成果库入口保留为扩展函数，调用点不必关心 Room 生成类；
 * 真正的 DAO 由 [AppDatabase.artifactDao] 抽象方法提供。
 */
fun AppDatabase.artifacts(): ArtifactDao = artifactDao()
