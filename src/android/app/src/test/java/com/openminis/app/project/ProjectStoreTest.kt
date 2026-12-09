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
        assertTrue("project must be appended", "if (fragments.project != null)" in assembler)
        // 关键：项目片段必须在 memory 门控之外被 append。用 memory 变量
        // （`memory.project`）就意味着它跟着 memory 开关走了 —— 那是错的。
        assertFalse(
            "project must NOT be routed through the memory-gated copy",
            "memory.project" in assembler,
        )
        // 顺序：项目在 skill 之前。
        val projectIdx = assembler.indexOf("append(fragments.project)")
        val skillIdx = assembler.indexOf("append(fragments.skill)")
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
        assertTrue("must resolve projectId from the session", "getSession(sid)?.projectId" in vm)
        assertTrue("must build the fragment via ProjectPolicy", "ProjectPolicy.promptFragment" in vm)
        assertTrue("must pass it into build()", "projectFragment = projectFragment" in vm)
        // 片段构造必须在 memory 门控之外（不能出现 `if (memoryOn) ... projectId`）。
        assertFalse(
            "project fragment must not be inside the memory gate",
            "memoryOn) memoryRepository" in vm && vm.indexOf("ProjectPolicy.promptFragment") < vm.indexOf("memoryOn) memoryRepository"),
        )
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
        assertTrue("menu key dispatch", "ChatMenuPrefs.PROJECT -> onPickProject()" in chat)
    }

    @Test
    fun `project menu key is in the pool and the catalog`() {
        val prefs = ProductionSources.read("config/ChatMenuPrefs.kt")
        assertTrue("key defined", "const val PROJECT = \"menu_project\"" in prefs)
        assertTrue("in default order", "PROJECT," in prefs)
        val catalog = ProductionSources.read("config/ChatActionCatalog.kt")
        assertTrue("spec exists", "ChatMenuPrefs.PROJECT" in catalog)
    }
}