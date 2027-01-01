package com.openminis.app.project

import com.openminis.app.ProductionSources
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [P2-project-space] 接线漂移守卫。
 *
 * P0 的教训：纯逻辑测试全绿，代码也可能压根没被调用（R8 直接裁掉）。所以
 * 这里断言生产代码里真的存在调用点，而且顺序正确（片段在 skill 之前、绑定
 * 发生在落库之后等）。
 */
class ProjectStoreTest {

    @Test
    fun `project fragment is injected and not gated by memory`() {
        val assembler = ProductionSources.read("agent/SystemPromptAssembler.kt")
        assertTrue("Fragments must carry project", "val project: String? = null" in assembler)
        assertTrue("assembler must use shared prompt core", "PromptContext.append(base, memoryOn, listOf(" in assembler)
        assertTrue("project must be appended without memory gating", "Fragment(fragments.project)," in assembler)
        // 关键：项目片段必须在 memory 门控之外被 append。用 memory 变量
        // （`memory.project`）就意味着它跟着 memory 开关走了 —— 那是错的。
        assertFalse(
            "project must NOT be routed through the memory-gated copy",
            "memory.project" in assembler,
        )
        // 顺序：项目在 skill 之前。
        val projectIdx = assembler.indexOf("Fragment(fragments.project)")
        val skillIdx = assembler.indexOf("Fragment(fragments.skill)")
        assertTrue("project must precede skill", projectIdx in 1 until skillIdx)
    }

    @Test
    fun `builder exposes project fragment and forwards it`() {
        val builder = ProductionSources.read("agent/SystemPromptBuilder.kt")
        assertTrue("build() must accept projectFragment", "projectFragment: String? = null" in builder)
        assertTrue("must forward to Fragments", "project = projectFragment" in builder)
    }

    @Test
    fun `chat view model resolves the session project and passes the fragment`() {
        val vm = ProductionSources.read("ui/chat/ChatViewModel.kt")
        // The session row is already in hand inside loadSession(), so the
        // project is resolved from `session.projectId` — NOT by re-reading
        // getSession() from the (synchronous) buildSystemPrompt() path, which
        // does not compile because getSession is suspend. CI caught that.
        assertTrue("must resolve from the loaded session row", "resolveProjectFragment(session.projectId)" in vm)
        assertTrue("buildSystemPrompt must only read the cache", "_projectFragment.value" in vm)
        assertTrue("must build the fragment via ProjectPolicy", "ProjectPolicy.promptFragment" in vm)
        assertTrue("must pass it into build()", "projectFragment = projectFragment" in vm)
        // 每个 resolveProjectFragment() **调用点**都不能被 `if (memoryOn)`
        // 包住。用「调用点前 200 字符里有没有 memory 门」来判，比数全文
        // 下标可靠（函数定义位置和门控位置本来就没有固定先后）。
        val calls = Regex("""(?<!fun )resolveProjectFragment\((?![^)]*String\?)""")
            .findAll(vm).map { it.range.first }.toList()
        assertTrue("expected at least one call site", calls.isNotEmpty())
        for (at in calls) {
            val window = vm.substring(maxOf(0, at - 200), at)
            assertFalse(
                "project fragment call must not sit inside a memory gate",
                "if (memoryOn)" in window,
            )
        }
    }

    @Test
    fun `migration uses the schema as the single source of truth and is registered`() {
        val db = ProductionSources.read("data/db/AppDatabase.kt")
        assertTrue("MIGRATION_17_18 must exist", "MIGRATION_17_18" in db)
        assertTrue("must execute ProjectSchema", "ProjectSchema.statements" in db)
        // Same lesson as the artifacts guard: do NOT assert that this
        // constant is the last element of addMigrations(...), and do NOT pin
        // an exact schema number — both break on the next unrelated
        // migration and the failure points at the wrong change.
        assertTrue(
            "must be registered in addMigrations",
            db.contains("MIGRATION_17_18,") || db.contains("MIGRATION_17_18)"),
        )
        val declared = Regex("""version = (\d+)""").find(db)?.groupValues?.get(1)?.toIntOrNull()
        assertTrue("database version must be declared", declared != null)
        assertTrue("version must be >= 18 (got $declared)", declared!! >= 18)
        assertTrue("ProjectEntity must be registered", "ProjectEntity::class" in db)
        assertTrue("projectDao must be exposed", "abstract fun projectDao(): ProjectDao" in db)
    }

    @Test
    fun `session entity declares the project column and its index`() {
        val entity = ProductionSources.read("data/db/ChatSessionEntity.kt")
        assertTrue("project_id column", "name = \"project_id\"" in entity)
        assertTrue("project index", "index_sessions_project_id" in entity)
    }

    @Test
    fun `session creation writes project_id`() {
        val repo = ProductionSources.read("data/repository/ChatRepository.kt")
        assertTrue("createSession must accept projectId", "projectId: String? = null" in repo)
        assertTrue("must write it onto the row", "projectId = projectId" in repo)
        assertTrue("project dao must be injectable", "projectDao: ProjectDao? = null" in repo)
    }

    @Test
    fun `deleting a project unbinds its sessions instead of orphaning them`() {
        val store = ProductionSources.read("project/ProjectStore.kt")
        val unbind = store.indexOf("unbindAllSessions")
        val delete = store.indexOf("dao.delete(existing.id)")
        assertTrue("must unbind", unbind > 0)
        assertTrue("must delete", delete > 0)
        assertTrue(
            "unbind must happen BEFORE the row is deleted",
            unbind < delete,
        )
        // 删除不许碰磁盘：项目目录里是用户的工作文件。
        val tail = store.substring(delete, minOf(delete + 400, store.length))
        assertFalse("delete must not touch files", "deleteRecursively" in tail || "deleteSessionFiles" in tail)
    }

    @Test
    fun `binding a project refreshes the current chat prompt cache`() {
        // 选择器是独立路由，改完绑定必须回投，否则用户要重开会话才看到效果。
        val picker = ProductionSources.read("ui/project/ProjectPickerViewModel.kt")
        assertTrue("must notify on success", "ProjectBindingBridge.notifyBound(sessionId, projectId)" in picker)
        // 只在成功分支里通知：失败还刷缓存等于装作保存成功。
        val notify = picker.indexOf("notifyBound")
        val rejected = picker.indexOf("is ProjectStore.Result.Rejected")
        assertTrue("notify happens before the rejected branch", notify > 0 && notify < rejected)

        val chat = ProductionSources.read("ui/chat/ChatScreen.kt")
        assertTrue(
            "chat screen must register the bridge and filter by its own session",
            "ProjectBindingBridge.onBound" in chat && "boundSession == sessionId" in chat,
        )
    }

    @Test
    fun `every project entry point is reachable from the UI`() {
        // 三步链条：设置 → 项目列表；列表 → 会话；聊天菜单 → 选择器。
        val nav = ProductionSources.read("ui/navigation/AppNavigation.kt")
        assertTrue("projects route", "Routes.PROJECTS" in nav)
        assertTrue("project sessions route", "Routes.PROJECT_SESSIONS" in nav)
        assertTrue("project picker route", "Routes.PROJECT_PICKER" in nav)
        assertTrue("settings entry wiring", "onProjectsClick" in nav)
        assertTrue("chat entry wiring", "onPickProject" in nav)

        val settings = ProductionSources.read("ui/settings/SettingsScreen.kt")
        assertTrue("settings row must exist", "settings_projects" in settings)

        val chat = ProductionSources.read("ui/chat/ChatScreen.kt")
        // [P2-chat-route] 必须把**已落库的真实会话 id**交给选择器：草稿转正后
        // 路由参数还是 `__new__…`，拿它去 UPDATE 会命中 0 行，界面显示
        // "已保存"而 sessions.project_id 仍是 NULL。
        assertTrue(
            "menu key dispatch must pass the live session id",
            "ChatMenuPrefs.PROJECT -> onPickProject(viewModel.currentSessionId)" in chat,
        )
    }

    @Test
    fun `project menu key is in the pool and the catalog`() {
        val prefs = ProductionSources.read("config/ChatMenuPrefs.kt")
        assertTrue("key defined", "const val PROJECT = \"menu_project\"" in prefs)
        assertTrue("in default order", "PROJECT," in prefs)
        val catalog = ProductionSources.read("config/ChatActionCatalog.kt")
        assertTrue("spec exists", "ChatMenuPrefs.PROJECT" in catalog)
    }

    @Test
    fun `workflow menu key is appended and reachable`() {
        // [P3-workflow] 和 PROJECT 同一条规则：追加在池尾、在目录里、有分发。
        val prefs = ProductionSources.read("config/ChatMenuPrefs.kt")
        assertTrue("key defined", "const val WORKFLOW = \"menu_workflow\"" in prefs)
        assertTrue("in default order", "WORKFLOW," in prefs)
        assertTrue(
            "workflow must come after project (append-only)",
            prefs.indexOf("const val WORKFLOW") > 0 && prefs.indexOf("WORKFLOW,\n    )") > 0,
        )
        val catalog = ProductionSources.read("config/ChatActionCatalog.kt")
        assertTrue("spec exists", "ChatMenuPrefs.WORKFLOW" in catalog)
        val chat = ProductionSources.read("ui/chat/ChatScreen.kt")
        assertTrue("dispatch wired", "ChatMenuPrefs.WORKFLOW -> onOpenWorkflows()" in chat)
        val nav = ProductionSources.read("ui/navigation/AppNavigation.kt")
        assertTrue("route wired", "Routes.WORKFLOWS" in nav && "onOpenWorkflows" in nav)
        val settings = ProductionSources.read("ui/settings/SettingsScreen.kt")
        assertTrue("settings row", "settings_workflows" in settings)
    }

    // [P2-project-prompt] 主聊天必须把 projectId 传进片段，否则没有工作目录。
    @Test
    fun `main chat project fragment carries the project id`() {
        val chat = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val start = chat.indexOf("private suspend fun resolveProjectFragment")
        assertTrue("resolveProjectFragment must exist", start >= 0)
        val body = chat.substring(start, chat.indexOf("private fun envVarsSnapshot", start))
        assertTrue(
            "must pass projectId so the fragment names the shared workdir",
            "projectId = project.id" in body,
        )
    }

    // ── [P-project-defaults] 项目默认模型 + 思考强度 ──────────────────────

    @Test
    fun `project draft carries the default thinking level into the row`() {
        val store = ProductionSources.read("project/ProjectStore.kt")
        assertTrue("Draft must accept defaultThinkingLevel", "defaultThinkingLevel: String? = null" in store)
        assertTrue(
            "create must normalize and write it",
            "defaultThinkingLevel = ProjectPolicy.normalizeThinkingLevel(draft.defaultThinkingLevel)" in store,
        )
        assertTrue("update must pass it to the DAO", "thinkingLevel = thinking" in store)
        val dao = ProductionSources.read("data/db/ProjectDao.kt")
        assertTrue("DAO update must set the column", "default_thinking_level = :thinkingLevel" in dao)
    }

    @Test
    fun `project defaults migration is additive and registered`() {
        val db = ProductionSources.read("data/db/AppDatabase.kt")
        assertTrue("MIGRATION_21_22 must exist", "MIGRATION_21_22" in db)
        assertTrue("must execute ProjectSchema.v22Statements", "ProjectSchema.v22Statements" in db)
        assertTrue("must be registered", "MIGRATION_21_22)" in db)
        val schema = ProductionSources.read("project/ProjectSchema.kt")
        assertTrue("ALTER must add the column", "ADD COLUMN default_thinking_level TEXT" in schema)
        // 历史建表 DDL 不能带新列：从 v17 升上来的库会 duplicate column。
        val createTable = schema.substring(
            schema.indexOf("val createTable"),
            schema.indexOf("val createArchivedIndex"),
        )
        assertFalse(
            "createTable is the v18 DDL and must stay frozen",
            "default_thinking_level" in createTable,
        )
    }

    @Test
    fun `draft session applies project default model and thinking level`() {
        val chat = ProductionSources.read("ui/chat/ChatViewModel.kt")
        val start = chat.indexOf("private fun refreshProjectContext")
        assertTrue("refreshProjectContext must exist", start >= 0)
        val end = chat.indexOf("private suspend fun awaitProjectContext", start)
        val body = chat.substring(start, end)
        assertTrue("must parse the project thinking level", "parseThinkingLevel(project?.defaultThinkingLevel)" in body)
        assertTrue("must apply the project thinking level", "applyProjectThinkingLevel(projectLevel)" in body)
        assertTrue("must clamp to the model ceiling", "ProjectDefaults" in body && ".clamp(" in chat)
        assertTrue("must keep draft-only gate", "if (realSessionId.isEmpty())" in body)
        assertTrue("must not overwrite explicit model choice", "!modelUserSelected" in body)
        assertTrue("must not overwrite explicit thinking choice", "!thinkingLevelUserSelected" in body)
    }

    @Test
    fun `explicit user choices flip the guard flags`() {
        val chat = ProductionSources.read("ui/chat/ChatViewModel.kt")
        assertTrue("selectGroup marks user pick", "modelUserSelected = true" in chat)
        assertTrue("thinking setter marks user pick", "thinkingLevelUserSelected = true" in chat)
        assertTrue("project thinking clamp helper exists", "private fun applyProjectThinkingLevel" in chat)
    }

    @Test
    fun `project editor exposes model and thinking pickers`() {
        val screen = ProductionSources.read("ui/project/ProjectsScreen.kt")
        assertTrue("dialog must accept the model binding", "defaultModelBinding: String?" in screen)
        assertTrue("dialog must accept the thinking level", "defaultThinkingLevel: String?" in screen)
        assertTrue("must render the thinking picker", "ProjectDefaults.selectableLevels(ceiling)" in screen)
        assertTrue("must open the model picker", "ProjectModelPickerDialog(" in screen)
        val vm = ProductionSources.read("ui/project/ProjectsViewModel.kt")
        assertTrue("view model create takes the model", "defaultModelBinding: String? = null" in vm)
        assertTrue("view model create takes the thinking level", "defaultThinkingLevel: String? = null" in vm)
        assertTrue("provider config feeds the picker", "providerConfig: StateFlow<ProviderConfig>" in vm)
    }
}
