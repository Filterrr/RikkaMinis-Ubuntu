package com.openminis.app.project

/**
 * [P2-project-space] `projects` 表 DDL —— 与 [com.openminis.app.artifacts.ArtifactSchema]
 * 同一个套路：迁移和真实 SQLite 测试执行同一份字符串列表，不许各抄一遍。
 *
 * 纯增量：v17 已有 artifacts 四表 + sessions 业务列，这里只 CREATE 一张表
 * 并给 sessions 加一列。任何 `DROP`/`UPDATE 旧行` 都视为回归。
 */
object ProjectSchema {

    const val PROJECTS_TABLE = "projects"

    /** 建 projects 表。 */
    val createTable: String = """
        CREATE TABLE IF NOT EXISTS projects (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            description TEXT,
            workspace_subdir TEXT NOT NULL,
            default_model_binding TEXT,
            memory_enabled INTEGER NOT NULL DEFAULT 1,
            skills_allow_json TEXT,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            archived_at INTEGER
        )
    """.trimIndent()

    val createArchivedIndex: String =
        "CREATE INDEX IF NOT EXISTS index_projects_archived_at ON projects(archived_at)"

    /**
     * `sessions.project_id` —— 可空。旧会话读回 NULL 即"不属于任何项目"，
     * 语义等同 v17 之前的行为，不需要任何数据回填。
     */
    val addSessionProjectColumn: String =
        "ALTER TABLE sessions ADD COLUMN project_id TEXT"

    val createSessionProjectIndex: String =
        "CREATE INDEX IF NOT EXISTS index_sessions_project_id ON sessions(project_id)"

    /** 迁移按此顺序执行；测试也按同一顺序。 */
    val statements: List<String> = listOf(
        createTable,
        createArchivedIndex,
        addSessionProjectColumn,
        createSessionProjectIndex,
    )
}