package com.openminis.app.artifacts

/**
 * [P0-artifacts] 成果底座的 **DDL 单一来源**。
 *
 * 为什么把 SQL 抠到这个纯 JVM 文件里，而不是写在 AppDatabase.MIGRATION_16_17
 * 里：迁移和测试必须逐字一致。历史上 FTS 那次就是把 DDL 在迁移和测试里各抄
 * 一遍，靠注释说"逐字对齐"，漂移了没人知道。这里只有一个字符串列表，迁移
 * 执行它、sqlite 测试执行它、实体列名测试也读它，想漂移都没地方漂。
 *
 * 纯增量：v16 只有 5 张业务表 + 搜索设施，这里全是 CREATE，不动任何旧表。
 * 唯一索引/复合主键都是**故意**的：
 *  - artifacts(session_id, rel_path) 唯一 —— 同一会话同一相对路径只有一条成果；
 *  - artifact_versions(artifact_id, seq) 唯一 —— 版本号重复必须硬失败，
 *    绝不能 INSERT OR REPLACE 静默覆盖历史（那等于伪造版本链）；
 *  - artifact_changes(change_set_id, rel_path) 复合主键 —— 一个变更集里
 *    一个路径只能有一条结论。
 */
object ArtifactSchema {

    const val ARTIFACTS_TABLE = "artifacts"
    const val VERSIONS_TABLE = "artifact_versions"
    const val CHANGE_SETS_TABLE = "artifact_change_sets"
    const val CHANGES_TABLE = "artifact_changes"

    /** 迁移按顺序执行；测试也按同一顺序执行。 */
    val statements: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS artifacts (
            id TEXT NOT NULL PRIMARY KEY,
            project_id TEXT,
            session_id TEXT NOT NULL,
            managed_root TEXT NOT NULL,
            rel_path TEXT NOT NULL,
            display_name TEXT NOT NULL,
            mime TEXT,
            size INTEGER NOT NULL,
            sha256 TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            deleted_at INTEGER,
            last_run_id TEXT
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS index_artifacts_session_id_rel_path " +
            "ON artifacts(session_id, rel_path)",
        "CREATE INDEX IF NOT EXISTS index_artifacts_project_id ON artifacts(project_id)",
        "CREATE INDEX IF NOT EXISTS index_artifacts_sha256 ON artifacts(sha256)",

        """
        CREATE TABLE IF NOT EXISTS artifact_versions (
            id TEXT NOT NULL PRIMARY KEY,
            artifact_id TEXT NOT NULL,
            seq INTEGER NOT NULL,
            parent_version_id TEXT,
            sha256 TEXT NOT NULL,
            size INTEGER NOT NULL,
            blob_ref TEXT,
            captured_by TEXT NOT NULL,
            captured_at INTEGER NOT NULL,
            state TEXT NOT NULL
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS index_artifact_versions_artifact_id_seq " +
            "ON artifact_versions(artifact_id, seq)",
        "CREATE INDEX IF NOT EXISTS index_artifact_versions_sha256 " +
            "ON artifact_versions(sha256)",

        """
        CREATE TABLE IF NOT EXISTS artifact_change_sets (
            id TEXT NOT NULL PRIMARY KEY,
            project_id TEXT,
            session_id TEXT NOT NULL,
            run_id TEXT,
            source TEXT NOT NULL,
            observed_from INTEGER NOT NULL,
            observed_to INTEGER NOT NULL,
            completeness TEXT NOT NULL,
            created_at INTEGER NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS index_artifact_change_sets_session_id_created_at " +
            "ON artifact_change_sets(session_id, created_at)",

        """
        CREATE TABLE IF NOT EXISTS artifact_changes (
            change_set_id TEXT NOT NULL,
            rel_path TEXT NOT NULL,
            change_kind TEXT NOT NULL,
            before_sha TEXT,
            after_sha TEXT,
            before_absent INTEGER NOT NULL,
            after_absent INTEGER NOT NULL,
            PRIMARY KEY(change_set_id, rel_path)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS index_artifact_changes_change_set_id " +
            "ON artifact_changes(change_set_id)",
    )
}
