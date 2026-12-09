package com.openminis.app.workflow

/**
 * [P3-workflow] 验收与工作流九张表的 DDL —— 与 artifacts/project 同一套路：
 * 迁移和真 SQLite 测试执行同一份字符串列表。
 *
 * 纯增量：v18 已有 sessions/projects/artifacts 四表，这里只 CREATE。
 * 所有状态列都是 TEXT（不是 ENUM），读取侧靠手写 fromWire 降级 —— 未知值
 * 必须变成"未知"，不许抛异常让整个工作流页面崩掉。
 */
object WorkflowSchema {

    const val TEMPLATES = "workflow_templates"
    const val TEMPLATE_VERSIONS = "workflow_template_versions"
    const val RUNS = "workflow_runs"
    const val STEP_ATTEMPTS = "workflow_step_attempts"
    const val ACCEPTANCE_CHECKS = "acceptance_checks"
    const val ACCEPTANCE_RESULTS = "acceptance_results"

    val statements: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS workflow_templates (
            id TEXT NOT NULL PRIMARY KEY,
            name TEXT NOT NULL,
            description TEXT,
            current_version INTEGER NOT NULL DEFAULT 1,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        )
        """.trimIndent(),

        /**
         * 不可变版本：编辑模板永远产生新版本，在途 run 固定引用旧版本。
         * `permission_fingerprint` 记录当时的工具权限形状 —— 权限变了之后
         * 旧模板不能静默自动开跑。
         */
        """
        CREATE TABLE IF NOT EXISTS workflow_template_versions (
            id TEXT NOT NULL PRIMARY KEY,
            template_id TEXT NOT NULL,
            version INTEGER NOT NULL,
            definition_json TEXT NOT NULL,
            content_sha256 TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            created_by TEXT,
            permission_fingerprint TEXT
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS index_workflow_template_versions_template_id_version " +
            "ON workflow_template_versions(template_id, version)",

        """
        CREATE TABLE IF NOT EXISTS workflow_runs (
            id TEXT NOT NULL PRIMARY KEY,
            template_id TEXT NOT NULL,
            template_version INTEGER NOT NULL,
            owner_session_id TEXT NOT NULL,
            project_id TEXT,
            params_json TEXT,
            state TEXT NOT NULL,
            acceptance_state TEXT NOT NULL,
            budget_json TEXT,
            created_at INTEGER NOT NULL,
            started_at INTEGER,
            finished_at INTEGER,
            last_error TEXT
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS index_workflow_runs_owner_session_id " +
            "ON workflow_runs(owner_session_id)",

        /**
         * 每个步骤每次尝试一行。`attempt_no` + `step_id` 唯一，重复执行必须
         * 换 attempt，不许覆盖上一轮 —— 覆盖就没有"重试了几次、每轮什么结果"
         * 的证据了。
         */
        """
        CREATE TABLE IF NOT EXISTS workflow_step_attempts (
            id TEXT NOT NULL PRIMARY KEY,
            run_id TEXT NOT NULL,
            step_id TEXT NOT NULL,
            attempt_no INTEGER NOT NULL,
            execution_kind TEXT NOT NULL,
            subagent_run_id TEXT,
            input_sha256 TEXT,
            output_manifest_json TEXT,
            state TEXT NOT NULL,
            idempotency_key TEXT,
            started_at INTEGER,
            finished_at INTEGER,
            error TEXT
        )
        """.trimIndent(),
        "CREATE UNIQUE INDEX IF NOT EXISTS index_workflow_step_attempts_run_step_attempt " +
            "ON workflow_step_attempts(run_id, step_id, attempt_no)",

        /**
         * 验收规则。`kind` 是规则类型（file_exists / sha256_equals / ...），
         * `spec_json` 是规则参数。规则属于**某个模板版本**，不是某个 run。
         */
        """
        CREATE TABLE IF NOT EXISTS acceptance_checks (
            id TEXT NOT NULL PRIMARY KEY,
            template_version INTEGER NOT NULL,
            check_id TEXT NOT NULL,
            kind TEXT NOT NULL,
            spec_json TEXT NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS index_acceptance_checks_template_version " +
            "ON acceptance_checks(template_version)",

        /**
         * 验收结论。`verdict` 只能由应用侧写 —— agent 的工具里没有这张表。
         * `evidence_sha256` 记录判定时的输入内容哈希，事后能回答"当时看的
         * 是哪一版文件"。
         */
        """
        CREATE TABLE IF NOT EXISTS acceptance_results (
            id TEXT NOT NULL PRIMARY KEY,
            run_id TEXT NOT NULL,
            step_id TEXT,
            attempt_no INTEGER,
            check_id TEXT NOT NULL,
            check_version INTEGER NOT NULL,
            verdict TEXT NOT NULL,
            evidence_sha256 TEXT,
            detail TEXT,
            checked_at INTEGER NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS index_acceptance_results_run_id " +
            "ON acceptance_results(run_id)",
    )
}