package com.openminis.app.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.openminis.app.deeplink.DeepLinkAction
import com.openminis.app.deeplink.DeepLinkCoordinator
import com.openminis.app.ui.settings.KEY_LAUNCH_SESSION
import com.openminis.app.ui.settings.getAppearancePrefs
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.dialog
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.chat.ChatScreen
import com.openminis.app.ui.settings.AddAgentLoopGroupsScreen
import com.openminis.app.ui.settings.AddAgentLoopModelsScreen
import com.openminis.app.ui.settings.AgentLoopModelsScreen
import com.openminis.app.ui.settings.AddCustomModelScreen
import com.openminis.app.ui.settings.BackgroundSettingsScreen
import com.openminis.app.ui.settings.AddModelsToGroupScreen
import com.openminis.app.ui.settings.AddProviderScreen
import com.openminis.app.ui.settings.ModelEntryDetailScreen
import com.openminis.app.ui.settings.ModelGroupDetailScreen
import com.openminis.app.ui.settings.ModelGroupsScreen
import com.openminis.app.ui.settings.ProviderConnectionScreen
import com.openminis.app.ui.settings.ProviderDetailScreen
import com.openminis.app.ui.settings.ProviderListScreen
import com.openminis.app.ui.sandbox.FileBrowserScreen
import com.openminis.app.ui.sandbox.FileBrowserViewModel
import com.openminis.app.ui.trace.TraceDetailScreen
import com.openminis.app.ui.trace.TraceListScreen
import com.openminis.app.ui.trace.TraceViewModel
import com.openminis.app.ui.artifacts.ArtifactVersionsScreen
import com.openminis.app.ui.artifacts.ArtifactVersionsViewModel
import com.openminis.app.ui.artifacts.ArtifactsScreen
import com.openminis.app.ui.artifacts.ArtifactsViewModel
import com.openminis.app.ui.artifacts.EditCanvasScreen
import com.openminis.app.ui.artifacts.EditCanvasViewModel
import com.openminis.app.ui.project.ProjectSessionsScreen
import com.openminis.app.ui.project.ProjectPickerScreen
import com.openminis.app.ui.project.ProjectPickerViewModel
import com.openminis.app.ui.workflow.WorkflowRunScreen
import com.openminis.app.ui.workflow.WorkflowRunViewModel
import com.openminis.app.ui.workflow.WorkflowTemplateDetailScreen
import com.openminis.app.ui.workflow.WorkflowTemplateDetailViewModel
import com.openminis.app.ui.workflow.WorkflowTemplatesScreen
import com.openminis.app.ui.workflow.WorkflowTemplatesViewModel
import com.openminis.app.ui.project.ProjectSessionsViewModel
import com.openminis.app.ui.project.ProjectsScreen
import com.openminis.app.ui.project.ProjectsViewModel
import com.openminis.app.ui.sandbox.FileItem
import com.openminis.app.ui.sandbox.FilePreviewScreen
import com.openminis.app.ui.sandbox.RootfsManagementScreen
import com.openminis.app.ui.subagent.SubagentDetailScreen
import com.openminis.app.ui.settings.EnvironmentVariablesScreen
import com.openminis.app.ui.settings.AppearanceScreen
import com.openminis.app.ui.settings.ChatMenuSettingsScreen
import com.openminis.app.ui.settings.SettingsScreen
import com.openminis.app.ui.settings.ScheduledTasksScreen
import com.openminis.app.ui.settings.ClientSpoofScreen
import com.openminis.app.ui.settings.NetworkSettingsScreen
import com.openminis.app.ui.settings.NetworkDiagnosticsScreen
import com.openminis.app.ui.settings.SystemPermissionsScreen
import com.openminis.app.ui.settings.SessionStorageDetailScreen
import com.openminis.app.ui.settings.SkillDetailScreen
import com.openminis.app.ui.settings.StorageManagementScreen
import com.openminis.app.ui.settings.SkillFileViewerScreen
import com.openminis.app.ui.settings.ProviderHealthScreen
import com.openminis.app.ui.settings.UsageStatsScreen
import com.openminis.app.ui.settings.MinisSkillsBrowserScreen
import com.openminis.app.ui.settings.MountDetailScreen
import com.openminis.app.ui.settings.MountedFoldersScreen
import com.openminis.app.ui.settings.SharedFolderDetailScreen
import com.openminis.app.ui.settings.SharedFoldersScreen
import com.openminis.app.ui.settings.SkillsManagementScreen
import com.openminis.app.ui.settings.SubAgentManagementScreen
import com.openminis.app.data.repository.EnvVarRepository
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.data.repository.SkillRepository
import com.openminis.app.ui.settings.LogDetailScreen
import com.openminis.app.ui.settings.LogManagementScreen
import com.openminis.app.ui.settings.MemoryFileEditScreen
import com.openminis.app.ui.settings.MemoryManagementScreen
import com.openminis.app.ui.settings.OffloadPermissionScreen
import com.openminis.app.ui.settings.ShizukuPermissionScreen
import com.openminis.app.sandbox.RootfsManager
import com.openminis.app.sandbox.TerminalSession
import com.openminis.app.ui.terminal.TerminalScreen
import com.openminis.app.ui.onboarding.OnboardingModelSelectionScreen

// T342: Material 3 motion easing curves. Compose-Material3 (1.3.x) ships
// `MotionScheme` only in 1.4-alpha; mirror the spec values directly so we
// don't take a dependency-bump tax just for two CubicBezierEasing instances.
// Source: m3.material.io/styles/motion/easing-and-duration/tokens-specs
private val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
private val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)

/**
 * Cold-start placeholder detection.
 *
 * [AppNavigation] always mounts the NavHost at a throwaway "__new__" draft
 * chat (startDestination), then the launch-mode dispatcher immediately
 * re-navigates to the real target (last session / fresh draft / restored
 * session). That post-mount hop is an implementation detail of startup —
 * playing the M3 shared-axis slide for it reads as a bogus "enter the app"
 * gesture: the user taps the launcher icon and the whole screen slides left
 * into the chat instead of just being there.
 *
 * Real session ids are plain UUIDs (ChatRepository); only the draft
 * placeholder carries the "__new__" prefix, so the match is unambiguous.
 * The gate applies to the outgoing side (initialState) — on every cold-start
 * hop the placeholder is the entry being replaced. In-app navigations
 * (drawer session switch, New Chat from a real session, settings, …) have a
 * real chat on the outgoing side and keep the slide.
 */
private val NavBackStackEntry.isColdStartPlaceholder: Boolean
    get() = arguments?.getString("sessionId")?.startsWith("__new__") == true

object Routes {
    /**
     * [P0-0] `focusMessageId` is an OPTIONAL query arg: any caller that just
     * wants "open this session" keeps calling [chat] with one argument and
     * gets the exact pre-P0-0 behaviour (nav supplies null via defaultValue).
     * When present, ChatScreen scrolls to that message once and briefly
     * highlights it — the shared primitive behind search results, bookmarks,
     * translation and range export.
     *
     * Declared as a query param rather than a second path segment so
     * `destination.route` string comparisons elsewhere (e.g. MainActivity's
     * SessionActivityTracker hook, which matches on the route TEMPLATE) keep
     * working, and so all 20+ existing `Routes.chat(id)` call sites compile
     * untouched.
     */
    /**
     * [P2-project-space-fix] 多一个可选 `projectId`：从项目页开的新会话靠它
     * 把归属带进 ChatScreen。旧调用 `Routes.chat(id)` 不受影响（nullable +
     * defaultValue）。
     */
    const val CHAT = "chat/{sessionId}?focusMessageId={focusMessageId}&projectId={projectId}"
    const val SETTINGS = "settings"
    const val ABOUT = "about"
    const val PROVIDER_LIST = "providers"
    const val ADD_PROVIDER = "add_provider"
    const val PROVIDER_DETAIL = "provider/{instanceId}"
    /** [T-provider-connection-screen] Connection/credential sub-page for a
     *  provider (API key, OAuth, custom base URL, format, image endpoint).
     *  Reached from the "API & Connection" row on ProviderDetailScreen. */
    const val PROVIDER_CONNECTION = "provider_connection/{instanceId}"
    /** [T-android-provider-voice] Read-only shadow Voice Service detail. */
    const val MODEL_GROUPS = "model_groups"
    const val MODEL_GROUP_DETAIL = "model_group/{groupId}"
    const val ADD_MODELS_TO_GROUP = "add_models_to_group/{groupId}"
    /** T185: picker that adds model *entries* to the agent-loop set. */
    const val ADD_MODELS_TO_AGENT_LOOP = "add_models_to_agent_loop"
    /** T185: picker that adds model *groups* to the agent-loop set. */
    const val ADD_GROUPS_TO_AGENT_LOOP = "add_groups_to_agent_loop"
    /** [model-groups-simplify] Agent Loop Models — standalone screen reached
     *  from the entry row on ModelGroupsScreen. */
    const val AGENT_LOOP_MODELS = "agent_loop_models"
    const val MODEL_ENTRY_DETAIL = "model_entry/{instanceId}/{entryId}"
    const val ADD_CUSTOM_MODEL = "add_custom_model/{instanceId}"
    const val STORAGE = "storage"
    const val SESSION_STORAGE_DETAIL = "session_storage/{sessionId}"
    const val ROOTFS_MANAGEMENT = "rootfs_management"
    const val FILE_BROWSER = "file_browser"
    const val FILE_PREVIEW = "file_preview"
    const val ENV_VARS = "env_vars"
    const val SKILLS = "skills"
    // [feat/subagent-roster-routing] P0-A — the configured sub-agent
    // roster editor.
    const val SUB_AGENTS = "sub_agents"
    // [feat/scheduled-agent-ux] Task list / editor.
    const val SCHEDULED_TASKS = "scheduled_tasks"
    const val SKILL_DETAIL = "skill/{skillId}"
    const val SKILL_FILE = "skill_file/{skillId}/{relativePath}"
    const val MINIS_SKILLS_BROWSER = "minis_skills_browser"
    /** [T-subagent-ui] Sub-agent run detail (second-level page under chat). */
    const val SUBAGENT_DETAIL = "subagent_detail/{runId}"
    fun subagentDetail(runId: String): String = "subagent_detail/$runId"

    fun skillDetail(skillId: String) = "skill/$skillId"
    fun skillFile(skillId: String, relativePath: String = "SKILL.md"): String {
        // Path may contain `/`, which the nav library treats as a route
        // separator. URL-encode so subdirectory paths survive a round-trip.
        val encoded = java.net.URLEncoder.encode(relativePath, "UTF-8").replace("+", "%20")
        return "skill_file/$skillId/$encoded"
    }
    const val TERMINAL = "terminal?initCommand={initCommand}&sessionId={sessionId}"
    fun terminal(initCommand: String? = null, sessionId: String? = null): String {
        // URLEncoder follows application/x-www-form-urlencoded — spaces become `+`.
        // Nav library only %-decodes the route, so `+` would reach the screen literally.
        // Replace `+` with `%20` so Nav decodes it back to a space.
        fun enc(v: String) = java.net.URLEncoder.encode(v, "UTF-8").replace("+", "%20")
        val params = buildList {
            if (initCommand != null) add("initCommand=${enc(initCommand)}")
            if (sessionId != null) add("sessionId=${enc(sessionId)}")
        }
        return if (params.isEmpty()) "terminal" else "terminal?${params.joinToString("&")}"
    }
    /** Chat-files browser: opens FileBrowser rooted at /var/minis for the session. */
    const val CHAT_FILES = "chat_files/{sessionId}"
    fun chatFiles(sessionId: String) = "chat_files/$sessionId"

    /** [T-android-trace-viewer] Agent traces for one session (list → detail). */
    const val AGENT_TRACES = "agent_traces/{sessionId}"
    fun agentTraces(sessionId: String) = "agent_traces/$sessionId"

    /** [P1-artifact-center] 本会话成果清单（list → versions/diff）。 */
    const val ARTIFACTS = "artifacts/{sessionId}"
    fun artifacts(sessionId: String) = "artifacts/$sessionId"

    /** [P1-artifact-center] 单个成果的版本链 / diff / 回滚。 */
    const val ARTIFACT_VERSIONS = "artifact_versions/{sessionId}/{artifactId}"
    fun artifactVersions(sessionId: String, artifactId: String) =
        "artifact_versions/$sessionId/$artifactId"

    /** [P2-project-space] 项目列表（设置 → 项目）。 */
    const val PROJECTS = "projects"
    /** [P2-project-space] 某个项目下的会话列表。 */
    const val PROJECT_SESSIONS = "project_sessions/{projectId}"
    fun projectSessions(projectId: String) = "project_sessions/$projectId"

    /** [P2-project-space] 把某个会话归入项目（null = 移出）。 */
    const val PROJECT_PICKER = "project_picker/{sessionId}"
    fun projectPicker(sessionId: String) = "project_picker/$sessionId"

    /**
     * [P3-workflow] 模板列表。`sessionId` 是产物归属会话 —— **必填**。
     *
     * 为什么不带参不行：启动一个 run 必须知道产物归哪个会话（验收根 =
     * 该会话 workspace）。之前这里是无参路由，`onOpenTemplate` 也不传，
     * 于是 `ownerSessionId` 恒为空串、`startRun` 直接拒绝 —— 生产环境
     * 一个 `workflow_runs` 行都产生不出来，整条 P3/P4 链对用户不存在。
     * 从设置进（没有会话上下文）时显式传空，让页面说清"先去开会话"。
     */
    const val WORKFLOWS = "workflows?sessionId={sessionId}"
    fun workflows(sessionId: String? = null): String {
        val sid = java.net.URLEncoder.encode(sessionId ?: "", "UTF-8").replace("+", "%20")
        return "workflows?sessionId=$sid"
    }
    /** [P3-workflow] 模板详情 + 启动。`sessionId` 是产物归属会话。 */
    const val WORKFLOW_TEMPLATE = "workflow_template/{templateId}?sessionId={sessionId}"
    fun workflowTemplate(templateId: String, sessionId: String? = null): String {
        val sid = java.net.URLEncoder.encode(sessionId ?: "", "UTF-8").replace("+", "%20")
        return "workflow_template/$templateId?sessionId=$sid"
    }
    /** [P3-workflow] 一次运行的详情。 */
    const val WORKFLOW_RUN = "workflow_run/{runId}"
    fun workflowRun(runId: String) = "workflow_run/$runId"

    /** [P4-edit-canvas] 文本编辑画布。 */
    const val ARTIFACT_EDIT = "artifact_edit/{sessionId}/{artifactId}"
    fun artifactEdit(sessionId: String, artifactId: String) =
        "artifact_edit/$sessionId/$artifactId"

    /** [T-android-trace-viewer] One trace file's detail. */
    const val TRACE_DETAIL = "trace_detail/{sessionId}/{traceId}"
    fun traceDetail(sessionId: String, traceId: String) = "trace_detail/$sessionId/$traceId"
    const val MEMORY = "memory"
    /** [T-mcp-integration-android] MCP Integrations management screen. */
    const val MCP = "mcp"
    /** [T-soul-md] SOUL.md editor. */
    const val SOUL = "soul"
    const val MEMORY_FILE_EDIT = "memory_file/{fileName}/{isGlobal}"
    const val PERMISSIONS = "permissions"
    /**
     * T322 / [T-android-privileged-backend]: Shizuku-protocol manager
     * walkthrough — handles both Shizuku and AXManager (they share the same
     * binder protocol + client SDK).
     */
    const val SHIZUKU = "shizuku"
    /** T323: System Permissions (Accessibility service status, etc.). */
    const val SYSTEM_PERMISSIONS = "system_permissions"
    const val USAGE_STATS = "usage_stats"
    /** [feat-provider-health] Provider Health panel (per-model TTFB/success). */
    const val PROVIDER_HEALTH = "provider_health"
    const val LOGS = "logs"
    const val LOG_DETAIL = "log_detail/{fileName}"
    const val APPEARANCE = "appearance"
    /** [OPT-restore-doh] Network settings (DoH). */
    const val NETWORK_SETTINGS = "network_settings"
    /** [feat1-network-diagnostics] Staged per-origin network probe panel. */
    const val NETWORK_DIAGNOSTICS = "network_diagnostics"
    /** [T-client-spoof] 客户端伪装设置页。 */
    const val CLIENT_SPOOF = "client_spoof"
    /** [OPT-doh/OPT-proxy] Network settings (DoH / app proxy / pool size). */
    const val CHAT_MENU = "appearance/chat_menu"
    const val BACKGROUND = "background"
    const val ONBOARDING_MODELS = "onboarding_models"
    /** T219-2: Mount external folders settings + detail. */
    const val MOUNTED_FOLDERS = "mounted_folders"
    const val MOUNTED_FOLDERS_DETAIL = "mounted_folders_detail/{mountId}"
    fun mountedFoldersDetail(mountId: String) = "mounted_folders_detail/$mountId"
    /** T235: Shared folders (Shared / Skills / Memory) — fixed list. */
    const val SHARED_FOLDERS = "shared_folders"
    const val BACKUP = "backup"
    // ---- [backup-upstream-1.14] backup/restore routes ----------------------
    const val BACKUP_INITIAL_TAB_KEY = "backup_initial_tab"
    const val BACKUP_DESTINATIONS = "backup_destinations"
    const val BACKUP_HISTORY_DETAIL = "backup_history_detail"
    const val BACKUP_DESTINATION_BROWSE = "backup_destination_browse"
    const val RESTORE_BROWSE = "restore_browse"
    // Reached from the restore tab's "Choose from Server…" — always, configured
    // or not, so an Add Server entry exists in that flow.
    const val RESTORE_SERVERS = "restore_servers"
    const val SHARED_FOLDERS_DETAIL = "shared_folders_detail/{folderId}"
    fun sharedFoldersDetail(folderId: String) = "shared_folders_detail/$folderId"
    fun logDetail(fileName: String) = "log_detail/$fileName"
    fun sessionStorageDetail(sessionId: String) = "session_storage/$sessionId"
    fun memoryFileEdit(fileName: String, isGlobal: Boolean) = "memory_file/$fileName/$isGlobal"
    /**
     * [P0-0] `focusMessageId` defaults to null so every existing single-arg
     * caller is unchanged. Encoded the same way as [terminal]: URLEncoder
     * emits `+` for spaces but Nav only %-decodes, so `+` is rewritten to
     * `%20`. Message ids are UUID-ish today, but encoding costs nothing and
     * protects against ids that ever carry reserved characters.
     */
    fun chat(
        sessionId: String,
        focusMessageId: String? = null,
        projectId: String? = null,
    ): String {
        val base = "chat/$sessionId"
        val params = ArrayList<String>(2)
        focusMessageId?.takeIf { it.isNotBlank() }?.let {
            params += "focusMessageId=" + java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }
        projectId?.takeIf { it.isNotBlank() }?.let {
            params += "projectId=" + java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }
        if (params.isEmpty()) return base
        return base + "?" + params.joinToString("&")
    }
    fun providerDetail(instanceId: String) = "provider/$instanceId"
    fun providerConnection(instanceId: String) = "provider_connection/$instanceId"
    fun modelGroupDetail(groupId: String) = "model_group/$groupId"
    fun addModelsToGroup(groupId: String) = "add_models_to_group/$groupId"
    // [T-android-model-entry-route-slash-crash] entryId is a composite key
    // "<instanceId>/<modelId>" (compositeEntryKey) — it CONTAINS a '/'. Left
    // raw, that slash splits the route into an extra path segment, so the
    // built route no longer matches the registered MODEL_ENTRY_DETAIL pattern
    // (model_entry/{instanceId}/{entryId}) and navigate() throws
    // IllegalArgumentException "destination … cannot be found" — a guaranteed
    // crash on tapping any model whose id carries a '/'. URL-encode it so the
    // slash becomes %2F (one segment); the receiver decodes it back.
    fun modelEntryDetail(instanceId: String, entryId: String) =
        "model_entry/${android.net.Uri.encode(instanceId)}/${android.net.Uri.encode(entryId)}"
    fun addCustomModel(instanceId: String) = "add_custom_model/$instanceId"
}

/**
 * [P1-artifacts-fix] 把子代理登记的产物写进成果库（B 级来源）。
 *
 * 子代理跑完时 `Run.artifacts` 是它自己声明"我写了这些"的路径（相对
 * `/var/minis/workspace`）。这里解析成 host 文件、算哈希、登记成
 * `SUBAGENT_REGISTER` —— 状态是 UNVERIFIED，因为"路径存在"不等于"内容可信"。
 *
 * 失败不抛：登记是旁路，不能让一次成功的执行因为记账失败变成失败。
 */
private suspend fun registerSubagentArtifacts(
    context: android.content.Context,
    sessionId: String,
    subagentRunId: String,
    relPaths: List<String>,
) {
    try {
        val app = context.applicationContext
        val root = com.openminis.app.artifacts.ArtifactRecorder.sessionWorkspaceRoot(app, sessionId)
        val dao = com.openminis.app.data.db.AppDatabase.getInstance(app).artifactDao()
        val repo = com.openminis.app.artifacts.ArtifactRepository(
            dao,
            com.openminis.app.artifacts.ArtifactBlobStore(
                com.openminis.app.artifacts.ArtifactRecorder.blobRoot(app),
            ),
        )
        for (raw in relPaths) {
            // 子代理给的路径可能是 `/var/minis/workspace/subagents/<run>/x.md`
            // 或相对形式，统一按受管根归一化。
            val rel = raw.trim()
                .removePrefix("/var/minis/workspace/")
                .removePrefix("workspace/")
                .trimStart('/')
            val normalized = com.openminis.app.artifacts.ArtifactPathPolicy
                .normalizeRelative(rel) ?: continue
            val file = com.openminis.app.artifacts.ArtifactPathPolicy
                .resolveWithin(root, normalized)?.takeIf { it.isFile } ?: continue
            repo.recordRegisteredPath(
                sessionId = sessionId,
                projectId = null,
                rootKind = com.openminis.app.artifacts.ArtifactRootKind.SESSION_WORKSPACE,
                relPath = normalized,
                file = file,
                runId = subagentRunId,
            )
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        // 旁路登记，失败只记日志。
        android.util.Log.w("AppNavigation", "subagent artifact register failed: ${e.message}")
    }
}

/** Holder for file preview navigation state (not serializable via nav args). */
internal object FilePreviewHolder {
    var currentItem: FileItem? = null
    var fileBrowserViewModel: FileBrowserViewModel? = null
}

@Composable
fun AppNavigation(
    chatRepository: ChatRepository,
    providerRepository: ProviderRepository,
    envVarRepository: EnvVarRepository? = null,
    skillRepository: SkillRepository? = null,
    mcpRepository: com.openminis.app.data.repository.MCPRepository? = null,
    memoryRepository: MemoryRepository? = null,
    navController: NavHostController = rememberNavController(),
    initialDeepLink: DeepLinkAction? = null,
    /**
     * True when the NavController already has saved state to restore — i.e.
     * this composition follows an Activity recreation (config change, e.g.
     * language switch) or a process-death restore. In both cases the
     * cold-start launch-mode dispatch must be skipped (see the
     * LaunchedEffect(Unit) below); it must only run on a genuine cold start.
     */
    isActivityRecreation: Boolean = false,
) {
    val context = LocalContext.current

    // T219-5: use the application-scoped singleton from MinisApp so UI
    // add/remove shares state with PRootKernel and the lifecycle re-probe
    // path. Pre-T219-5 this `remember { MountedFoldersStore(...) }` created
    // a SECOND independent instance — UI list updated but PRoot never
    // saw the change because PRootKernel.mountedFoldersStore pointed at
    // the application-scoped singleton in MinisApp.
    val mountedFoldersStore = remember {
        (context.applicationContext as com.openminis.app.MinisApp).mountedFoldersStore
    }

    // Handle initial deep link after composition
    LaunchedEffect(initialDeepLink) {
        when (initialDeepLink) {
            is DeepLinkAction.OpenTerminal -> {
                navController.safeNavigate(Routes.terminal(initialDeepLink.initCommand))
            }
            is DeepLinkAction.OpenSession -> {
                // T-double-chat-fix: on process-death recreation NavController
                // auto-restores the single chat entry AND MainActivity
                // synthesizes an OpenSession deep-link from saved state. A
                // bare navigate() pushed a SECOND chat entry, forcing the
                // user to press back twice. launchSingleTop collapses the
                // duplicate; popUpTo(start) + saveState=true +
                // restoreState=true preserves chat-screen state across the
                // hop. When the synthesized deep-link is a no-op (chat
                // already on top) launchSingleTop short-circuits.
                navController.safeNavigate(Routes.chat(initialDeepLink.sessionId)) {
                    popUpTo(navController.graph.startDestinationId) {
                        inclusive = true
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }
            is DeepLinkAction.RunPrompt -> {
                // [T-deeplink-run] Stage the prompt through the SAME pending
                // share channel the share-sheet uses, then land in the target
                // chat. ChatScreen consumes it into the composer; sending
                // stays a user action (see DeepLinkHandler.RunPrompt).
                runCatching {
                    com.openminis.app.share.SharedShareStore.savePendingShare(
                        context,
                        com.openminis.app.share.PendingShare(
                            items = listOf(
                                com.openminis.app.share.PendingShare.Item(
                                    com.openminis.app.share.PendingShare.Item.Kind.INLINE_TEXT,
                                    initialDeepLink.prompt,
                                ),
                            ),
                            timestampMs = System.currentTimeMillis(),
                        ),
                    )
                }
                val target = initialDeepLink.sessionId?.takeIf { it.isNotBlank() } ?: "__new__"
                navController.safeNavigate(Routes.chat(target)) {
                    popUpTo(navController.graph.startDestinationId) {
                        inclusive = true
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }
            is DeepLinkAction.CreateEnvironmentVariable -> {
                DeepLinkCoordinator.setPendingEnvVarCreate(
                    initialDeepLink.key,
                    initialDeepLink.value,
                    initialDeepLink.note,
                )
                navController.safeNavigate(Routes.ENV_VARS)
            }
            // T183: any settings screen reachable by route string. The
            // parser already resolved the path → route mapping so we
            // just navigate.
            is DeepLinkAction.OpenSettingsScreen -> {
                navController.safeNavigate(initialDeepLink.route)
            }
            is DeepLinkAction.OpenPermissionSettings -> {
                navController.safeNavigate(Routes.PERMISSIONS)
            }
            // OpenHtmlPreview is handled by setting startDestination
            // (see below) so the NavHost mounts directly into the right
            // chat — no safeNavigate dance, no sessions-list flash.
            is DeepLinkAction.OpenHtmlPreview -> {}
            // App-icon quick actions: both open a fresh draft chat.
            // Camera additionally seeds DeepLinkCoordinator.pendingChatAction
            // (done up-front in startDestination block below so the seed
            // lands before ChatScreen's first compose).
            is DeepLinkAction.NewChat,
            is DeepLinkAction.NewCameraChat -> {
                // Navigation handled by startDestination = chat/<__new__…>
                // when the launch intent carries one of these actions.
                // Nothing to do here — see startDestination block below.
            }
            else -> {}
        }
    }

    // Resolve launch session preference once into a deferred navigation target.
    // T314: this LaunchedEffect fires the same frame the NavHost mounts, so
    // the SESSION_LIST start-destination's NavBackStackEntry is still in
    // STARTED state when we'd otherwise call navigate(). safeNavigate() —
    // designed to defang the back-then-tap race — early-returns whenever
    // the current entry isn't RESUMED, which silently dropped every
    // launch-session navigation and left the user on the home screen
    // regardless of mode 1 / 2 / 0. Wait for the start destination to
    // settle into RESUMED before navigating; for mode 3 (Home) we don't
    // need to navigate at all so we can skip the wait entirely.
    LaunchedEffect(Unit) {
        // [fix/lang-switch-nav-jump] On anything that is NOT a genuine cold
        // start (Activity recreation from a config change — e.g. switching
        // language in Settings → Appearance — or a process-death/LMK restore),
        // the NavController's own state restoration already rebuilds the back
        // stack to whatever screen the user was on. Re-running the
        // cold-start launch-mode dispatch here would yank them back into a
        // chat (per the "Launch Session" preference) the moment they tap a
        // language, overwriting the settings screen they were standing on.
        // The launch-mode dispatcher must only run on a genuine cold start.
        if (isActivityRecreation) return@LaunchedEffect
        val hasDeepLink = initialDeepLink != null && initialDeepLink !is DeepLinkAction.Unknown
        if (hasDeepLink) return@LaunchedEffect
        val hasPendingShare =
            com.openminis.app.share.ShareCoordinator.bufferVersion.value > 0
        val rawMode = getAppearancePrefs(context).getInt(KEY_LAUNCH_SESSION, 0)
        // Hang-detector circuit breaker: if the previous launches racked up
        // ≥3 main-thread hangs, force mode = 3 (home) so we don't reopen
        // the session/chat that was hanging. The user clears this either
        // by completing a chat session quietly (HangDetector.markHealthyTick
        // on ChatScreen) or by tapping the manual reset in Settings.
        //
        // Crash-frequency circuit breaker: same effect, different trigger.
        // When CrashFrequencyDetector tripped on the previous boot it set
        // a 1-hour force-home grace window — within that window every
        // launch lands on Home regardless of the user's Launch Session
        // preference, even after they dismissed the share dialog. Avoids
        // re-entering the session that may have been the crash trigger.
        //
        // [T-android-larky-longsession-followup] Beacon-driven restart-count
        // gate: the previous cycle ended in crash_or_stall AND the rolling
        // count of consecutive crashed launches exceeds the threshold
        // (default 3). Catches the "process repeatedly killed re-entering
        // the same monster session" pattern that the existing
        // HangDetector breaker misses when hangs short-circuit before the
        // SharedPreferences counter increments. Resets automatically the
        // moment the user has ANY non-crash_or_stall cycle (clean_exit /
        // silent_kill / first_launch) — see LaunchCycleBeacon.lastRestartCount.
        val mode = if (
            com.openminis.app.diagnostics.HangDetector.shouldForceHomeOnLaunch(context) ||
            com.openminis.app.crash.CrashFrequencyDetector.shouldForceHomeOnLaunch(context) ||
            com.openminis.app.diagnostics.LaunchCycleBeacon.shouldForceHomeOnLaunch()
        ) 3 else rawMode
        val autoThresholdMs = 15L * 60 * 1000
        val target: String? = when {
            // T185: if a system share is buffered, the fresh chat below is
            // where it lands. Mode 3 ("Safe") now also opens a new draft chat
            // (the stock session list is gone), so the share consumer always
            // mounts.
            hasPendingShare && mode == 3 -> Routes.chat(com.openminis.app.data.ComposerDraftStore.nextDraftId(context))
            // [port/upstream-subagent-child-session] ROOT sessions only: the
            // most recent row may now be a hidden sub-agent run, and opening
            // the app into one would strand the user in a read-only child.
            mode == 1 -> chatRepository.dao.listRootSessions().firstOrNull()?.let { Routes.chat(it.id) }
            mode == 2 -> Routes.chat(com.openminis.app.data.ComposerDraftStore.nextDraftId(context))
            // [remove-session-list] Mode 3 was "Home" (the deleted session
            // list). It now means "Safe Start": always open a fresh draft
            // chat so the force-home/HangDetector breakers still avoid
            // re-entering a session that may have crashed, but never land
            // on a page that no longer exists.
            mode == 3 -> Routes.chat(com.openminis.app.data.ComposerDraftStore.nextDraftId(context))
            else -> {
                val latest = chatRepository.dao.listRootSessions().firstOrNull()
                val fresh = latest != null && System.currentTimeMillis() - latest.updatedAt < autoThresholdMs
                if (fresh) Routes.chat(latest!!.id) else Routes.chat(com.openminis.app.data.ComposerDraftStore.nextDraftId(context))
            }
        }
        if (target != null) {
            // T314: navigate directly without the safeNavigate guard.
            // safeNavigate exists to defang back-then-tap-settings races
            // where a popped destination is mid-tear-down — it requires
            // RESUMED to be safe. But this LaunchedEffect fires on the
            // first composition pass, when the start destination is
            // STARTED but not yet RESUMED. There's no race here: we're
            // the deterministic startup dispatcher, the start destination
            // hasn't even rendered, and we want to navigate to it BEFORE
            // it shows. Calling navigate() unconditionally produces the
            // intended cold-start dispatch (mode 1 → last session, mode 2
            // → new chat, mode 0 → auto). The start destination is always
            // a chat now (no SESSION_LIST), so we pop to it inclusively to
            // replace the placeholder draft with the real target.
            navController.navigate(target) {
                popUpTo(navController.graph.startDestinationId) { inclusive = true }
            }
        }
    }

    // [remove-session-list] The share fallback that used to watch for the
    // user sitting on the (deleted) session-list is gone: startDestination
    // is always a chat now, so a buffered share is always drained by a
    // ChatScreen's LaunchedEffect(shareBufferVersion). Consuming is
    // idempotent (one-shot consumeBuffer), so no double-inject.

    // Pinned-shortcut cold start: when launched via
     // `minis://session/<id>/<resource-path>`, set the pending HTML
     // preview synchronously and start NavHost directly at the matching
     // chat so ChatScreen's LaunchedEffect consumes the pending state on
     // first composition — no sessions-list flash, no launch-session
     // preference detour.
    val htmlShortcut = initialDeepLink as? DeepLinkAction.OpenHtmlPreview
    // App-icon quick action cold start: mount NavHost directly at a fresh
    // draft chat, seeding the pending action so ChatScreen consumes it on
    // its first LaunchedEffect tick. Mirrors the htmlShortcut path —
    // avoids a sessions-list flash and a duplicate back-stack entry.
    val quickActionStart: String? = when (initialDeepLink) {
        is DeepLinkAction.NewCameraChat -> {
            DeepLinkCoordinator.setPendingChatAction(
                DeepLinkCoordinator.ChatAction.OPEN_CAMERA,
            )
            Routes.chat(com.openminis.app.data.ComposerDraftStore.nextDraftId(context))
        }
        is DeepLinkAction.NewChat -> Routes.chat(com.openminis.app.data.ComposerDraftStore.nextDraftId(context))
        else -> null
    }
    val startDestination = when {
        htmlShortcut != null -> {
            // Seed coordinator before NavHost composition so ChatScreen sees
            // the pending state on its very first LaunchedEffect tick.
            DeepLinkCoordinator.setPendingHtmlPreview(
                htmlShortcut.sessionId,
                htmlShortcut.resourcePath,
                htmlShortcut.title,
            )
            Routes.chat(htmlShortcut.sessionId)
        }
        quickActionStart != null -> quickActionStart
        // [remove-session-list] No stock session list: the conversation
        // drawer is the only session switcher, so cold-start heads straight
        // into a fresh draft chat (mirrors the New Chat launch mode).
        else -> Routes.chat(com.openminis.app.data.ComposerDraftStore.nextDraftId(context))
    }
    NavHost(
        navController = navController,
        startDestination = startDestination,
        // T153: paint the in-app theme color underneath every transition
        // frame. Without this the NavHost's transition surface is
        // transparent and the window background bleeds through during
        // enter/exit animations — on dark mode the base Light window
        // background flashes white between screens. Tying the host to
        // the active Material colorScheme also keeps the first frame
        // correct on cold start.
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        // T342: Material 3 motion — shared-axis X transition.
        // Spec (m3.material.io/styles/motion/transitions):
        //   - enter uses EmphasizedDecelerate (cubic-bezier 0.05, 0.7, 0.1, 1.0)
        //     so the new destination eases in confidently
        //   - exit uses EmphasizedAccelerate (cubic-bezier 0.3, 0.0, 0.8, 0.15)
        //     so the leaving destination clears out fast
        //   - both legs together feel like a single 300ms motion (200ms
        //     exit overlapping 300ms enter), short enough that a rapid second
        //     tap still lands on the next destination once safeNavigate's
        //     RESUMED guard releases
        //   - the small slide distance (~SlideDirection default ≈ container
        //     width ÷ N — Compose's slideIntoContainer already picks a
        //     subtle distance) plus fade reads as a single coordinated
        //     motion rather than a hard cut, matching Settings/Files in
        //     Material You system apps.
        // RESUMED guard via safeNavigate + the colorScheme.background
        // modifier above (T333) still defend against rapid-tap white
        // flashes; the slightly longer enter spec (300ms vs 220ms) is
        // covered by the same guard.
        enterTransition = {
            // Cold-start hop → instant, no directional motion (see
            // isColdStartPlaceholder). Everything else → M3 shared-axis X.
            if (initialState.isColdStartPlaceholder) {
                EnterTransition.None
            } else {
                slideIntoContainer(
                    AnimatedContentTransitionScope.SlideDirection.Start,
                    animationSpec = tween(300, easing = EmphasizedDecelerate),
                ) + fadeIn(animationSpec = tween(300, easing = EmphasizedDecelerate))
            }
        },
        exitTransition = {
            if (initialState.isColdStartPlaceholder) {
                ExitTransition.None
            } else {
                slideOutOfContainer(
                    AnimatedContentTransitionScope.SlideDirection.Start,
                    animationSpec = tween(200, easing = EmphasizedAccelerate),
                ) + fadeOut(animationSpec = tween(200, easing = EmphasizedAccelerate))
            }
        },
        popEnterTransition = {
            if (initialState.isColdStartPlaceholder) {
                EnterTransition.None
            } else {
                slideIntoContainer(
                    AnimatedContentTransitionScope.SlideDirection.End,
                    animationSpec = tween(300, easing = EmphasizedDecelerate),
                ) + fadeIn(animationSpec = tween(300, easing = EmphasizedDecelerate))
            }
        },
        popExitTransition = {
            if (initialState.isColdStartPlaceholder) {
                ExitTransition.None
            } else {
                slideOutOfContainer(
                    AnimatedContentTransitionScope.SlideDirection.End,
                    animationSpec = tween(200, easing = EmphasizedAccelerate),
                ) + fadeOut(animationSpec = tween(200, easing = EmphasizedAccelerate))
            }
        },
    ) {
        composable(
            route = Routes.CHAT,
            arguments = listOf(
                navArgument("sessionId") { type = NavType.StringType },
                // [P0-0] Optional focus target. nullable + defaultValue=null is
                // what makes the 20+ existing `Routes.chat(id)` navigations
                // resolve against this route unchanged.
                navArgument("focusMessageId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                // [P2-project-space-fix] 从项目页开的新会话带归属。
                navArgument("projectId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { backStackEntry ->
            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: return@composable
            val focusMessageId = backStackEntry.arguments
                ?.getString("focusMessageId")
                ?.takeIf { it.isNotBlank() }
            val routeProjectId = backStackEntry.arguments
                ?.getString("projectId")
                ?.takeIf { it.isNotBlank() }
            ChatScreen(
                sessionId = sessionId,
                focusMessageId = focusMessageId,
                // [P2-project-space-fix] 从项目页进来的新会话：把归属交给
                // ChatViewModel，草稿落库时写进 sessions.project_id。
                initialProjectId = routeProjectId,
                chatRepository = chatRepository,
                providerRepository = providerRepository,
                memoryRepository = memoryRepository,
                skillRepository = skillRepository,
                mcpRepository = mcpRepository,
                onBack = { navController.safePopBackStack() },
                // [T-new-chat-menu-entry] Chat-menu "New Chat": same draft-id
                // funnel as the session list / NewChat deep link — a fresh
                // "__new__" route whose DB record is only created on first
                // send, so abandoning it leaves no empty session. popUpTo
                // removes the current chat from the stack (back → the stack
                // root) and a double-fire just replaces one unpersisted
                // draft with another instead of stacking two chats.
                onNewChat = { projectId ->
                    val draftId = com.openminis.app.data.ComposerDraftStore.nextDraftId(context)
                    navController.safeNavigate(Routes.chat(draftId, projectId = projectId)) {
                        popUpTo(navController.graph.startDestinationId) { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onOpenTerminal = {
                    navController.safeNavigate(Routes.terminal(sessionId = sessionId))
                },
                onOpenTerminalWithCommand = { command ->
                    navController.safeNavigate(
                        Routes.terminal(initCommand = command, sessionId = sessionId),
                    )
                },
                onMoveToSession = { targetId ->
                    navController.safeNavigate(Routes.chat(targetId)) {
                        popUpTo(navController.graph.startDestinationId) { inclusive = true }
                    }
                },
                // [T-message-fork-polish] Drawer lineage chip: land on the
                // source session WITH the anchor message highlighted —
                // focusMessageId drives the existing scroll + pulse machinery.
                onMoveToSessionFocus = { targetId, focusMessageId ->
                    navController.safeNavigate(Routes.chat(targetId, focusMessageId)) {
                        popUpTo(navController.graph.startDestinationId) { inclusive = true }
                    }
                },
                onBrowseChatFiles = {
                    navController.safeNavigate(Routes.chatFiles(sessionId))
                },
                // [T-android-trace-viewer] Agent traces for this chat.
                onOpenAgentTraces = {
                    navController.safeNavigate(Routes.agentTraces(sessionId))
                },
                // [P1-artifact-center] 本会话成果。
                onOpenArtifacts = {
                    navController.safeNavigate(Routes.artifacts(sessionId))
                },
                // [P2-project-space] 会话归入/移出项目。
                // [P2-chat-route] 用 VM 交上来的真实会话 id，而不是路由参数。
                onPickProject = { targetSessionId ->
                    navController.safeNavigate(Routes.projectPicker(targetSessionId))
                },
                onPickProjectSession = { targetSessionId ->
                    navController.safeNavigate(Routes.projectPicker(targetSessionId))
                },
                // [P2-project-space-fix] 抽屉直达项目列表。
                onOpenProjects = {
                    navController.safeNavigate(Routes.PROJECTS)
                },
                // [P3-workflow] 工作流模板列表，产物归本会话。
                // 必须带 sessionId：不带的话 startRun 拿到的 ownerSessionId 是空串，
                // 直接拒绝启动 —— 整条工作流链在生产里就不可达。
                onOpenWorkflows = {
                    navController.safeNavigate(Routes.workflows(sessionId))
                },
                onPreviewAttachment = { item ->
                    FilePreviewHolder.currentItem = item
                    navController.safeNavigate(Routes.FILE_PREVIEW)
                },
                onModelGroupsClick = { navController.safeNavigate(Routes.MODEL_GROUPS) },
                // Chat-history drawer: open another conversation (same funnel
                // as the session click) or jump to Settings.
                onOpenSession = { targetId ->
                    navController.safeNavigate(Routes.chat(targetId)) {
                        popUpTo(navController.graph.startDestinationId) { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onOpenSettings = { navController.safeNavigate(Routes.SETTINGS) },
                // [T-subagent-ui] Sub-agent run detail (second-level page).
                // ChatScreen publishes its registry flow into
                // ChatSubagentRunsHolder on every composition (SideEffect),
                // so by the time this fires the holder carries the live flow.
                onOpenSubagentDetail = { runId ->
                    navController.safeNavigate(Routes.subagentDetail(runId))
                },
            )
        }

        composable(Routes.SETTINGS) {
            SettingsScreen(
                // Settings is a top-level page: no onBack passed — system back
                // gesture / bottom nav handle returning to the chat.
                onProvidersClick = { navController.safeNavigate(Routes.PROVIDER_LIST) },
                onModelGroupsClick = { navController.safeNavigate(Routes.MODEL_GROUPS) },
                onRootfsClick = { navController.safeNavigate(Routes.STORAGE) },
                // [P2-project-space]
                onProjectsClick = { navController.safeNavigate(Routes.PROJECTS) },
                // [P3-workflow]
                // 从设置进来没有会话上下文：显式传空，由页面提示"先去开会话"。
                onWorkflowsClick = { navController.safeNavigate(Routes.workflows()) },
                onEnvVarsClick = { navController.safeNavigate(Routes.ENV_VARS) },
                onSkillsClick = { navController.safeNavigate(Routes.SKILLS) },
                // [feat/subagent-roster-routing] P0-A — reach the roster
                // editor.
                onSubAgentsClick = { navController.safeNavigate(Routes.SUB_AGENTS) },
                onScheduledTasksClick = { navController.safeNavigate(Routes.SCHEDULED_TASKS) },
                onTerminalClick = { navController.safeNavigate(Routes.terminal()) },
                onMemoryClick = { navController.safeNavigate(Routes.MEMORY) },
                onMcpClick = { navController.safeNavigate(Routes.MCP) },
                onSoulClick = { navController.safeNavigate(Routes.SOUL) },
                onPermissionsClick = { navController.safeNavigate(Routes.PERMISSIONS) },
                onUsageClick = { navController.safeNavigate(Routes.USAGE_STATS) },
                onProviderHealthClick = { navController.safeNavigate(Routes.PROVIDER_HEALTH) },
                onAppearanceClick = { navController.safeNavigate(Routes.APPEARANCE) },
                onNetworkClick = { navController.safeNavigate(Routes.NETWORK_SETTINGS) },
                onClientSpoofClick = { navController.safeNavigate(Routes.CLIENT_SPOOF) },
                onBackgroundClick = { navController.safeNavigate(Routes.BACKGROUND) },
                onLogsClick = { navController.safeNavigate(Routes.LOGS) },
                onMountedFoldersClick = { navController.safeNavigate(Routes.MOUNTED_FOLDERS) },
                onSharedFoldersClick = { navController.safeNavigate(Routes.SHARED_FOLDERS) },
                onBackupClick = { navController.safeNavigate(Routes.BACKUP) },
                onAboutClick = { navController.safeNavigate(Routes.ABOUT) },
            )
        }

        composable(Routes.ABOUT) {
            com.openminis.app.ui.settings.AboutScreen(
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(Routes.SHARED_FOLDERS) {
            SharedFoldersScreen(
                onBack = { navController.safePopBackStack() },
                onFolderClick = { folderId ->
                    navController.safeNavigate(Routes.sharedFoldersDetail(folderId))
                },
            )
        }

        composable(Routes.BACKUP) { entry ->
            // [backup-upstream-1.14] Upstream 1.14 backup & restore (rclone
            // destinations, encrypted package, history), with the fork's
            // WebDAV panel embedded in its Backup tab ([T-webdav-in-backup-
            // screen] — see WebDavBackupSection). Read once per entry and
            // consumed, so a later visit from Settings opens on Backup again.
            val initialTab = remember(entry) {
                navController.previousBackStackEntry?.savedStateHandle
                    ?.remove<Int>(Routes.BACKUP_INITIAL_TAB_KEY) ?: 0
            }
            com.openminis.app.ui.settings.backup.BackupAndRestoreScreen(
                initialTab = initialTab,
                onBack = { navController.safePopBackStack() },
                onManageDestinations = { navController.safeNavigate(Routes.BACKUP_DESTINATIONS) },
                onChooseRestoreServer = { navController.safeNavigate(Routes.RESTORE_SERVERS) },
                onOpenHistoryRecord = { id ->
                    navController.safeNavigate("${Routes.BACKUP_HISTORY_DETAIL}/$id")
                },
                onBrowseDestination = { name ->
                    navController.safeNavigate(
                        "${Routes.RESTORE_BROWSE}/" + android.net.Uri.encode(name),
                    )
                },
                // [T-webdav-in-backup-screen] The fork's WebDAV panel lives
                // inside this screen now, so it needs the repositories the
                // embedded section uses.
                providerRepository = providerRepository,
                envVarRepository = envVarRepository,
                skillRepository = skillRepository,
                memoryRepository = memoryRepository,
                mcpRepository = mcpRepository,
                chatRepository = chatRepository,
            )
        }

        composable(
            "${Routes.BACKUP_HISTORY_DETAIL}/{recordId}",
            arguments = listOf(navArgument("recordId") { type = NavType.StringType }),
        ) { entry ->
            val id = entry.arguments?.getString("recordId").orEmpty()
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val history = remember { com.openminis.app.backup.BackupHistory.get(ctx) }
            val record = remember(id) { history.records().firstOrNull { it.id == id } }
            if (record == null) {
                // The record was removed (or pruned) while this screen was on
                // the stack; leave rather than render an empty shell.
                androidx.compose.runtime.LaunchedEffect(Unit) { navController.safePopBackStack() }
            } else {
                // ViewModel for the delete-with-files path (talks to rclone);
                // scoped to this entry so it dies with the screen.
                val vm: com.openminis.app.ui.settings.backup.BackupViewModel =
                    androidx.lifecycle.viewmodel.compose.viewModel()
                com.openminis.app.ui.settings.backup.BackupHistoryDetailScreen(
                    record = record,
                    onBack = { navController.safePopBackStack() },
                    onRemove = {
                        history.remove(id)
                        navController.safePopBackStack()
                    },
                    // Await the delete and hand the screen its outcome —
                    // popping before the IO block runs cancels the ViewModel
                    // scope and deletes nothing (upstream T-android-backup-
                    // delete-files-feedback). The screen pops itself via
                    // onRemoved once the record is really gone.
                    onRemoveWithFiles = { vm.removeHistoryRecordWithFiles(id) },
                    onRemoved = { navController.safePopBackStack() },
                    onOpenDestination = { name ->
                        navController.safeNavigate(
                            "${Routes.BACKUP_DESTINATION_BROWSE}/" +
                                android.net.Uri.encode(name),
                        )
                    },
                )
            }
        }

        composable(
            "${Routes.BACKUP_DESTINATION_BROWSE}/{remoteName}",
            arguments = listOf(navArgument("remoteName") { type = NavType.StringType }),
        ) { entry ->
            val name = entry.arguments?.getString("remoteName").orEmpty()
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val remote = remember(name) {
                com.openminis.app.backup.remote.RcloneRemoteStore(ctx).remote(name)
            }
            if (remote == null) {
                // The destination was removed since the record was written.
                androidx.compose.runtime.LaunchedEffect(Unit) { navController.safePopBackStack() }
            } else {
                val vm: com.openminis.app.ui.settings.backup.BackupViewModel =
                    androidx.lifecycle.viewmodel.compose.viewModel()
                com.openminis.app.ui.settings.backup.BackupDestinationBrowseScreen(
                    remote = remote,
                    vm = vm,
                    onBack = { navController.safePopBackStack() },
                )
            }
        }

        // Reached from the restore tab's "Choose from Server…" — always,
        // configured or not, so picking a row (or finishing an add) continues
        // to that server's package browser.
        composable(Routes.RESTORE_SERVERS) {
            com.openminis.app.ui.settings.backup.RestoreServersScreen(
                onBack = { navController.safePopBackStack() },
                onPickServer = { name ->
                    navController.safeNavigate(
                        "${Routes.RESTORE_BROWSE}/" + android.net.Uri.encode(name),
                    )
                },
            )
        }

        composable(
            "${Routes.RESTORE_BROWSE}/{remoteName}",
            arguments = listOf(navArgument("remoteName") { type = NavType.StringType }),
        ) { entry ->
            val name = entry.arguments?.getString("remoteName").orEmpty()
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val remote = remember(name) {
                com.openminis.app.backup.remote.RcloneRemoteStore(ctx).remote(name)
            }
            if (remote == null) {
                androidx.compose.runtime.LaunchedEffect(Unit) { navController.safePopBackStack() }
            } else {
                // Scoped to the BACKUP entry so the browser and the restore
                // screen share one ViewModel — the picked package has to be
                // visible to the screen that restores it.
                val parent = remember(entry) { navController.getBackStackEntry(Routes.BACKUP) }
                val vm: com.openminis.app.ui.settings.backup.BackupViewModel =
                    androidx.lifecycle.viewmodel.compose.viewModel(parent)
                com.openminis.app.ui.settings.backup.RestoreBrowseScreen(
                    remote = remote,
                    vm = vm,
                    onBack = { navController.safePopBackStack() },
                    // Pop to BACKUP, not one level up: this screen is reachable
                    // at two depths (direct or via RESTORE_SERVERS), and after
                    // a multi-GB restore the user must land on the Backup
                    // screen where the opened package renders.
                    onPicked = {
                        navController.safePopBackStack(
                            route = Routes.BACKUP,
                            inclusive = false,
                        )
                    },
                )
            }
        }

        composable(Routes.BACKUP_DESTINATIONS) {
            com.openminis.app.ui.settings.backup.RcloneDestinationsScreen(
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(
            route = Routes.SHARED_FOLDERS_DETAIL,
            arguments = listOf(navArgument("folderId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val folderId = backStackEntry.arguments?.getString("folderId") ?: return@composable
            val ctx = androidx.compose.ui.platform.LocalContext.current
            SharedFolderDetailScreen(
                folderId = folderId,
                onBack = { navController.safePopBackStack() },
                onBrowseFiles = {
                    val rootfs = RootfsManager.getInstance(ctx.applicationContext)
                    val hostPath = java.io.File(rootfs.rootfsDir, "var/minis/$folderId")
                    val label = when (folderId) {
                        "shared" -> ctx.getString(com.openminis.app.R.string.shared_folder_name_shared)
                        "skills" -> ctx.getString(com.openminis.app.R.string.shared_folder_name_skills)
                        "memory" -> ctx.getString(com.openminis.app.R.string.shared_folder_name_memory)
                        else -> folderId
                    }
                    FilePreviewHolder.fileBrowserViewModel = FileBrowserViewModel(
                        rootPath = hostPath,
                        rootLabel = label,
                        // Route reads through PRoot bind mounts so the host
                        // dirs that back /var/minis/{shared,skills,memory}
                        // resolve, matching how chat-files browse works.
                        linuxRootPath = "/var/minis/$folderId",
                        appContext = ctx.applicationContext,
                    )
                    navController.safeNavigate(Routes.FILE_BROWSER)
                },
            )
        }

        composable(Routes.MOUNTED_FOLDERS) {
            MountedFoldersScreen(
                store = mountedFoldersStore,
                onBack = { navController.safePopBackStack() },
                onMountClick = { mountId ->
                    navController.safeNavigate(Routes.mountedFoldersDetail(mountId))
                },
            )
        }

        composable(
            route = Routes.MOUNTED_FOLDERS_DETAIL,
            arguments = listOf(navArgument("mountId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val mountId = backStackEntry.arguments?.getString("mountId") ?: return@composable
            val context = androidx.compose.ui.platform.LocalContext.current
            MountDetailScreen(
                store = mountedFoldersStore,
                mountId = mountId,
                onBack = { navController.safePopBackStack() },
                onBrowseFiles = {
                    val entry = mountedFoldersStore.entries.value.firstOrNull { it.id == mountId }
                    val hostPath = entry?.resolvedHostPath
                    if (hostPath != null) {
                        FilePreviewHolder.fileBrowserViewModel = FileBrowserViewModel(
                            rootPath = java.io.File(hostPath),
                            rootLabel = entry.name,
                        )
                        navController.safeNavigate(Routes.FILE_BROWSER)
                    } else {
                        // resolvedHostPath null = SAF tree from a non-externalstorage
                        // provider (cloud / Drive). Picker normally rejects these at
                        // add time, so this is a defensive fallback.
                        android.widget.Toast.makeText(
                            context,
                            "Mount path unavailable",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
            )
        }

        composable(Routes.PROVIDER_LIST) {
            ProviderListScreen(
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
                onAddProvider = { navController.safeNavigate(Routes.ADD_PROVIDER) },
                onProviderClick = { instanceId ->
                    navController.safeNavigate(Routes.providerDetail(instanceId))
                },
                // [feat3-lan-discovery] Stash the picked URL, then navigate.
                onAddProviderWithLanPick = { baseUrl ->
                    navController.currentBackStackEntry
                        ?.savedStateHandle?.set("lan_pick_base_url", baseUrl)
                    navController.safeNavigate(Routes.ADD_PROVIDER)
                },
            )
        }

        composable(Routes.ADD_PROVIDER) {
            AddProviderScreen(
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
                onSaved = { navController.safePopBackStack() },
                // [feat3-lan-discovery] Arrive with a LAN-scan-picked base.
                initialBaseUrl = navController.currentBackStackEntry
                    ?.savedStateHandle?.get<String>("lan_pick_base_url")
                    ?: navController.previousBackStackEntry
                        ?.savedStateHandle?.get<String>("lan_pick_base_url"),
            )
        }

        composable(
            route = Routes.PROVIDER_DETAIL,
            arguments = listOf(navArgument("instanceId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val instanceId = backStackEntry.arguments?.getString("instanceId") ?: return@composable
            ProviderDetailScreen(
                instanceId = instanceId,
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
                onModelEntryClick = { entryId ->
                    navController.safeNavigate(Routes.modelEntryDetail(instanceId, entryId))
                },
                onAddCustomModel = {
                    navController.safeNavigate(Routes.addCustomModel(instanceId))
                },
                onConnectionClick = {
                    navController.safeNavigate(Routes.providerConnection(instanceId))
                },
            )
        }

        composable(
            route = Routes.PROVIDER_CONNECTION,
            arguments = listOf(navArgument("instanceId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val cInstanceId = backStackEntry.arguments?.getString("instanceId") ?: return@composable
            ProviderConnectionScreen(
                instanceId = cInstanceId,
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(Routes.MODEL_GROUPS) {
            ModelGroupsScreen(
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
                onGroupClick = { groupId ->
                    navController.safeNavigate(Routes.modelGroupDetail(groupId))
                },
                onAgentLoopClick = {
                    navController.safeNavigate(Routes.AGENT_LOOP_MODELS)
                },
            )
        }

        composable(
            route = Routes.MODEL_GROUP_DETAIL,
            arguments = listOf(navArgument("groupId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val groupId = backStackEntry.arguments?.getString("groupId") ?: return@composable
            ModelGroupDetailScreen(
                groupId = groupId,
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
                onAddModels = {
                    navController.safeNavigate(Routes.addModelsToGroup(groupId))
                },
            )
        }

        composable(
            route = Routes.ADD_MODELS_TO_GROUP,
            arguments = listOf(navArgument("groupId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val groupId = backStackEntry.arguments?.getString("groupId") ?: return@composable
            AddModelsToGroupScreen(
                groupId = groupId,
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
            )
        }

        // T185: full-screen picker for adding entries to the agent-loop
        // usable set (replaces the T182 ModalBottomSheet so the visual
        // matches AddModelsToGroupScreen — same shared
        // modelEntryPickerItems composable in ui/components/).
        composable(Routes.ADD_MODELS_TO_AGENT_LOOP) {
            AddAgentLoopModelsScreen(
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
            )
        }

        // T185: companion picker for adding model groups to the agent-loop
        // set. Simpler layout (no per-provider sectioning) but same
        // selection/confirm semantics as the entries picker.
        composable(Routes.ADD_GROUPS_TO_AGENT_LOOP) {
            AddAgentLoopGroupsScreen(
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
            )
        }

        // [model-groups-simplify] Agent Loop Models is a standalone screen
        // again (reached via the entry row on ModelGroupsScreen). Routes
        // AGENT_LOOP_MODELS now renders it; the old inline AgentLoopModelsSection
        // inside ModelGroupsScreen was extracted here.
        composable(Routes.AGENT_LOOP_MODELS) {
            AgentLoopModelsScreen(
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
                onAddModelsTap = {
                    navController.safeNavigate(Routes.ADD_MODELS_TO_AGENT_LOOP)
                },
                onAddGroupsTap = {
                    navController.safeNavigate(Routes.ADD_GROUPS_TO_AGENT_LOOP)
                },
            )
        }

        composable(
            route = Routes.MODEL_ENTRY_DETAIL,
            arguments = listOf(
                navArgument("instanceId") { type = NavType.StringType },
                navArgument("entryId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            // [T-android-model-entry-route-slash-crash] Decode back the
            // %2F-encoded composite ids so ModelEntryDetailScreen can match
            // entry.id == "<instanceId>/<modelId>" (which carries a literal '/')
            // against the repo. Mirrors the encode in Routes.modelEntryDetail.
            val instanceId = backStackEntry.arguments?.getString("instanceId")
                ?.let { android.net.Uri.decode(it) } ?: return@composable
            val entryId = backStackEntry.arguments?.getString("entryId")
                ?.let { android.net.Uri.decode(it) } ?: return@composable
            ModelEntryDetailScreen(
                instanceId = instanceId,
                entryId = entryId,
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(
            route = Routes.ADD_CUSTOM_MODEL,
            arguments = listOf(navArgument("instanceId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val instanceId = backStackEntry.arguments?.getString("instanceId") ?: return@composable
            AddCustomModelScreen(
                instanceId = instanceId,
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(Routes.STORAGE) {
            StorageManagementScreen(
                chatRepository = chatRepository,
                onBack = { navController.safePopBackStack() },
                onRootfsClick = { navController.safeNavigate(Routes.ROOTFS_MANAGEMENT) },
                onSessionClick = { sessionId ->
                    navController.safeNavigate(Routes.sessionStorageDetail(sessionId))
                },
            )
        }

        composable(
            route = Routes.SESSION_STORAGE_DETAIL,
            arguments = listOf(navArgument("sessionId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: return@composable
            SessionStorageDetailScreen(
                sessionId = sessionId,
                chatDao = chatRepository.dao,
                onBack = { navController.safePopBackStack() },
                onBrowseFiles = { rootPath ->
                    // [T-android-copy-abs-path-fullpath] This browser is rooted at
                    // the per-session host dir (filesDir/minis-sessions/<sid>),
                    // whose immediate children (workspace/ attachments/ offloads/
                    // browser/) are exactly the PRoot /var/minis/* subdirs. The
                    // host listing already resolves correctly so we keep rootPath
                    // host-based (no linuxRootPath re-routing — that would redirect
                    // /var/minis to the global/empty placeholder dir). We only pass
                    // displayLinuxPrefix = "/var/minis" so "Copy Absolute Path"
                    // emits the agent-visible /var/minis/workspace/foo.py instead of
                    // the opaque /data/user/0/.../minis-sessions/<sid>/... host path.
                    FilePreviewHolder.fileBrowserViewModel = FileBrowserViewModel(
                        rootPath = java.io.File(rootPath),
                        rootLabel = "Session Files",
                        displayLinuxPrefix = "/var/minis",
                    )
                    navController.safeNavigate(Routes.FILE_BROWSER)
                },
            )
        }

        composable(Routes.ROOTFS_MANAGEMENT) {
            val context = androidx.compose.ui.platform.LocalContext.current
            RootfsManagementScreen(
                onBack = { navController.safePopBackStack() },
                onBrowseFiles = {
                    val rootfs = RootfsManager.getInstance(context.applicationContext)
                    FilePreviewHolder.fileBrowserViewModel = FileBrowserViewModel(
                        rootPath = rootfs.rootfsDir,
                        rootLabel = "/",
                    )
                    navController.safeNavigate(Routes.FILE_BROWSER)
                },
            )
        }

        composable(Routes.FILE_BROWSER) {
            val vm = FilePreviewHolder.fileBrowserViewModel ?: return@composable
            FileBrowserScreen(
                viewModel = vm,
                onBack = { navController.safePopBackStack() },
                onPreviewFile = { item ->
                    FilePreviewHolder.currentItem = item
                    navController.safeNavigate(Routes.FILE_PREVIEW)
                },
            )
        }

        // Browse Chat Files (iOS parity: open FileBrowser rooted at the full
        // Linux root, focused on /var/minis. Matches AIChatView.swift L490:
        //   FileBrowserView(rootPath: dataPath, initialPath: dataPath/var/minis,
        //                   rootLabel: "/")
        // so the user can navigate up out of /var/minis into the broader rootfs.
        composable(
            route = Routes.CHAT_FILES,
            arguments = listOf(navArgument("sessionId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val rootfs = RootfsManager.getInstance(context.applicationContext)
            val varMinis = java.io.File(rootfs.rootfsDir, "var/minis")
            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: return@composable
            val vm = remember(rootfs.rootfsDir.absolutePath, varMinis.absolutePath, sessionId) {
                FileBrowserViewModel(
                    rootPath = rootfs.rootfsDir,
                    initialPath = varMinis.takeIf { it.exists() },
                    rootLabel = "/",
                    // T121: route directory listings through PRootKernel bind
                    // mounts so /var/minis/{skills,memory,shared} resolve to
                    // their backing host dirs (filesDir/minis-global/<subdir>).
                    // Without this the browser walks the rootfs tarball
                    // directly and shows the empty placeholder dirs that ship
                    // inside the rootfs's var/minis/ — every subdir reads as
                    // "Empty folder" even though the agent has files there.
                    linuxRootPath = "/",
                    // T147: scope per-session subdirs (attachments / workspace
                    // / offloads / browser) to THIS chat's host dir even when
                    // another session was the last to boot a PRoot — that
                    // global bindMounts state is last-writer-wins and would
                    // otherwise hide the agent's generated files for the
                    // session the user is looking at.
                    sessionId = sessionId,
                    appContext = context.applicationContext,
                )
            }
            FileBrowserScreen(
                viewModel = vm,
                onBack = { navController.safePopBackStack() },
                onPreviewFile = { item ->
                    FilePreviewHolder.currentItem = item
                    navController.safeNavigate(Routes.FILE_PREVIEW)
                },
            )
        }

        // [T-android-trace-viewer] Agent traces for one chat: list → detail.
        // Reads workspace/.traces/agent-*.jsonl, the schema-2.0 evidence the
        // runtime has been writing since T6/T9 — see TraceRun for why the read
        // side exists at all.
        composable(
            route = Routes.AGENT_TRACES,
            arguments = listOf(navArgument("sessionId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: return@composable
            val vm = remember(sessionId) {
                TraceViewModel(context.applicationContext, sessionId)
            }
            TraceListScreen(
                viewModel = vm,
                onBack = { navController.safePopBackStack() },
                onOpenTrace = { traceId ->
                    navController.safeNavigate(Routes.traceDetail(sessionId, traceId))
                },
            )
        }

        // [P1-artifact-center] 本会话成果清单。数据来自 artifacts 底座，
        // 不是现场扫目录：列表只读 DB，扫描是用户显式点的动作。
        composable(
            route = Routes.ARTIFACTS,
            arguments = listOf(navArgument("sessionId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: return@composable
            // [P2-project-space-fix] 带上会话所属项目，扫描才会覆盖项目根。
            // 会话行可能在后台被改过项目，所以这里现查一次而不是靠路由参数。
            val vm = remember(sessionId) {
                ArtifactsViewModel(context.applicationContext, sessionId)
            }
            androidx.compose.runtime.LaunchedEffect(sessionId) {
                vm.reloadProjectBinding()
            }
            ArtifactsScreen(
                viewModel = vm,
                onBack = { navController.safePopBackStack() },
                onOpenArtifact = { artifactId ->
                    navController.safeNavigate(Routes.artifactVersions(sessionId, artifactId))
                },
            )
        }

        // [P1-artifact-center] 版本链 + diff + 回滚。
        composable(
            route = Routes.ARTIFACT_VERSIONS,
            arguments = listOf(
                navArgument("sessionId") { type = NavType.StringType },
                navArgument("artifactId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: return@composable
            val artifactId = backStackEntry.arguments?.getString("artifactId") ?: return@composable
            val vm = remember(sessionId, artifactId) {
                ArtifactVersionsViewModel(context.applicationContext, sessionId, artifactId)
            }
            ArtifactVersionsScreen(
                viewModel = vm,
                onBack = { navController.safePopBackStack() },
                onEdit = { id ->
                    navController.safeNavigate(Routes.artifactEdit(sessionId, id))
                },
            )
        }

        // [P4-edit-canvas] 文本编辑画布。草稿带 base 哈希，保存前复核，
        // 不会拿旧底稿覆盖别人刚写的内容。
        composable(
            route = Routes.ARTIFACT_EDIT,
            arguments = listOf(
                navArgument("sessionId") { type = NavType.StringType },
                navArgument("artifactId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: return@composable
            val artifactId = backStackEntry.arguments?.getString("artifactId") ?: return@composable
            val vm = remember(sessionId, artifactId) {
                EditCanvasViewModel(context.applicationContext, sessionId, artifactId)
            }
            EditCanvasScreen(
                viewModel = vm,
                onBack = { navController.safePopBackStack() },
                // [P4-edit-canvas-fix] 局部改写：选中一段 → 请模型改 → 看
                // before/after → 接受。模型调用在 VM 里走 :modelservice 网关。
                onRequestRewrite = { instruction -> vm.requestRewrite(instruction) },
            )
        }

        // [P2-project-space] 项目列表（设置 → 项目）。
        composable(Routes.PROJECTS) {
            val context = androidx.compose.ui.platform.LocalContext.current
            val vm = remember { ProjectsViewModel(context.applicationContext) }
            ProjectsScreen(
                viewModel = vm,
                onBack = { navController.safePopBackStack() },
                onOpenSessions = { project ->
                    navController.safeNavigate(Routes.projectSessions(project.id))
                },
            )
        }

        // [P2-project-space] 会话归入项目的选择器。选完自己 pop。
        composable(
            route = Routes.PROJECT_PICKER,
            arguments = listOf(navArgument("sessionId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: return@composable
            val vm = remember(sessionId) {
                ProjectPickerViewModel(context.applicationContext, sessionId)
            }
            ProjectPickerScreen(
                viewModel = vm,
                onBack = { navController.safePopBackStack() },
            )
        }

        // [P3-workflow] 模板列表。sessionId 一路透传到详情页的"启动"按钮：
        // 丢一次就等于整条链不可达（见 Routes.WORKFLOWS 的注释）。
        composable(
            route = Routes.WORKFLOWS,
            arguments = listOf(
                navArgument("sessionId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val ownerSessionId = backStackEntry.arguments?.getString("sessionId").orEmpty()
            val vm = remember { WorkflowTemplatesViewModel(context.applicationContext) }
            WorkflowTemplatesScreen(
                viewModel = vm,
                onBack = { navController.safePopBackStack() },
                onOpenTemplate = { id ->
                    navController.safeNavigate(Routes.workflowTemplate(id, ownerSessionId))
                },
            )
        }

        // [P3-workflow] 模板详情 + 启动。sessionId 为产物归属会话（可为空，
        // 由页面自己提示"请在会话里启动"）。
        composable(
            route = Routes.WORKFLOW_TEMPLATE,
            arguments = listOf(
                navArgument("templateId") { type = NavType.StringType },
                navArgument("sessionId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val templateId = backStackEntry.arguments?.getString("templateId") ?: return@composable
            val ownerSessionId = backStackEntry.arguments?.getString("sessionId").orEmpty()
            val vm = remember(templateId) {
                WorkflowTemplateDetailViewModel(context.applicationContext, templateId)
            }
            WorkflowTemplateDetailScreen(
                viewModel = vm,
                ownerSessionId = ownerSessionId,
                onBack = { navController.safePopBackStack() },
                onStarted = { runId -> navController.safeNavigate(Routes.workflowRun(runId)) },
            )
        }

        // [P3-workflow] 运行详情：执行与验收并排显示。
        composable(
            route = Routes.WORKFLOW_RUN,
            arguments = listOf(navArgument("runId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val runId = backStackEntry.arguments?.getString("runId") ?: return@composable
            // [P4-workflow] 注入真正能执行一步的实现。没有它，WorkflowRunner +
            // AcceptanceEngine 在生产代码里不可达，R8 会连字面量一起裁掉
            // （P3 交付时 dex 核对抓到的正是这个）。
            //
            // 执行动作由 ChatScreen 登记在 ChatSubagentRunsHolder 上（和 cancelRun
            // 同一个桥接手法：nav 层拿不到 ChatViewModel）。这里只转发，不重新装配。
            val vm = remember(runId) {
                WorkflowRunViewModel(
                    context.applicationContext,
                    runId,
                    executorFactory = { ownerSessionId ->
                        val dispatch = com.openminis.app.ui.subagent.ChatSubagentRunsHolder.workflowStepRunner
                        val runs = com.openminis.app.ui.subagent.ChatSubagentRunsHolder.currentRuns
                        if (dispatch == null || runs == null || ownerSessionId.isBlank()) {
                            null
                        } else {
                            com.openminis.app.workflow.SubagentStepExecutor(
                                spawn = { argsJson, blockId ->
                                    dispatch(ownerSessionId, argsJson, blockId)
                                },
                                runs = runs,
                                // [P1-artifacts-fix] B 级来源：子代理自己登记过的
                                // 产物写进成果库，来源标 SUBAGENT_REGISTER。
                                onArtifactsProduced = { subagentRunId, relPaths ->
                                    registerSubagentArtifacts(
                                        context = context,
                                        sessionId = ownerSessionId,
                                        subagentRunId = subagentRunId,
                                        relPaths = relPaths,
                                    )
                                },
                            )
                        }
                    },
                )
            }
            WorkflowRunScreen(viewModel = vm, onBack = { navController.safePopBackStack() })
        }

        // [P2-project-space] 项目下的会话。点一行走和抽屉同一条会话导航路径。
        composable(
            route = Routes.PROJECT_SESSIONS,
            arguments = listOf(navArgument("projectId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val projectId = backStackEntry.arguments?.getString("projectId") ?: return@composable
            // 挂在这条导航记录上，退出项目页要取消 Room 订阅，不能 remember 一个活到进程死的 VM。
            val vm: ProjectSessionsViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
                viewModelStoreOwner = backStackEntry,
                factory = ProjectSessionsViewModel.factory(context.applicationContext, projectId),
            )
            ProjectSessionsScreen(
                viewModel = vm,
                onBack = { navController.safePopBackStack() },
                onOpenSession = { id -> navController.safeNavigate(Routes.chat(id)) },
                // [P2-project-space-fix] 新会话带上项目归属：路由参数一路带到
                // ChatScreen，草稿落库时写进 sessions.project_id。
                onNewSession = { pid ->
                    navController.safeNavigate(
                        Routes.chat(
                            com.openminis.app.data.ComposerDraftStore.nextDraftId(context),
                            projectId = pid,
                        ),
                    )
                },
            )
        }

        // [T-android-trace-viewer] One trace in full. The ViewModel is scoped to
        // the session, so opening a run re-reads only that file.
        composable(
            route = Routes.TRACE_DETAIL,
            arguments = listOf(
                navArgument("sessionId") { type = NavType.StringType },
                navArgument("traceId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val sessionId = backStackEntry.arguments?.getString("sessionId") ?: return@composable
            val traceId = backStackEntry.arguments?.getString("traceId") ?: return@composable
            val vm = remember(sessionId) {
                TraceViewModel(context.applicationContext, sessionId)
            }
            TraceDetailScreen(
                viewModel = vm,
                traceId = traceId,
                onBack = { navController.safePopBackStack() },
            )
        }

        // Rendered as a Dialog destination (not a `composable`) so the
        // underlying screen — typically ChatScreen — stays in the composition
        // while preview is open. With `composable()`, NavHost unmounts the
        // previous entry, which detaches the chat LazyColumn from layout;
        // when the user pops back, LazyListState re-anchors to (0, 0) and
        // the user loses their scroll position (plus a white-flash on the
        // first frame before the list remeasures). `dialog()` keeps the
        // back entry's composition alive — listState retains both
        // firstVisibleItemIndex/Offset and its layoutInfo cache, so the
        // chat paints its previous viewport on the first frame after pop.
        // `usePlatformDefaultWidth=false` lets the dialog fill the screen
        // edge-to-edge, matching the prior full-screen composable feel;
        // `decorFitsSystemWindows=false` lets FilePreviewScreen handle its
        // own insets exactly like before.
        dialog(
            route = Routes.FILE_PREVIEW,
            dialogProperties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            val item = FilePreviewHolder.currentItem ?: return@dialog
            FilePreviewScreen(
                item = item,
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(Routes.ENV_VARS) {
            if (envVarRepository != null) {
                EnvironmentVariablesScreen(
                    envVarRepository = envVarRepository,
                    skillRepository = skillRepository,
                    onBack = { navController.safePopBackStack() },
                )
            }
        }

        // [feat/subagent-roster-routing] P0-A — the configured sub-agent
        // roster editor. The roster had storage and CRUD from the start;
        // this is the missing UI, and with it the roster becomes reachable
        // AND meaningful (the runtime consumes it).
        composable(Routes.SUB_AGENTS) {
            val config by providerRepository.config.collectAsState()
            SubAgentManagementScreen(
                definitions = config.subAgents,
                onUpsert = { def -> providerRepository.upsertSubAgent(def) },
                onDelete = { id -> providerRepository.deleteSubAgent(id) },
                onBack = { navController.popBackStack() },
                // [feat/subagent-roster-routing] The model groups the user
                // can pin an agent to.
                modelGroups = config.modelGroups,
                // [batch3-role-diagnostics] Installed sub-agent skill names
                // for the pre-spawn preview. Read lazily — the settings
                // route has no session, and the value is only needed when
                // the user taps "Test this role".
                availableSkillNames = {
                    skillRepository?.skills?.value
                        ?.map { it.name }
                        ?.toSet()
                        .orEmpty()
                },
            )
        }

        composable(Routes.SCHEDULED_TASKS) {
            ScheduledTasksScreen(
                onBack = { navController.safePopBackStack() },
                onOpenSession = { sid -> navController.safeNavigate(Routes.chat(sid)) },
            )
        }

        composable(Routes.SKILLS) {
            if (skillRepository != null) {
                SkillsManagementScreen(
                    skillRepository = skillRepository,
                    onBack = { navController.safePopBackStack() },
                    onSkillClick = { skillId -> navController.safeNavigate(Routes.skillDetail(skillId)) },
                    onMinisSkillsClick = { navController.safeNavigate(Routes.MINIS_SKILLS_BROWSER) },
                )
            }
        }

        composable(
            route = Routes.SKILL_DETAIL,
            arguments = listOf(navArgument("skillId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val skillId = backStackEntry.arguments?.getString("skillId") ?: return@composable
            if (skillRepository != null) {
                SkillDetailScreen(
                    skillId = skillId,
                    skillRepository = skillRepository,
                    onBack = { navController.safePopBackStack() },
                    onFileClick = { id, relativePath ->
                        navController.safeNavigate(Routes.skillFile(id, relativePath))
                    },
                )
            }
        }

        composable(
            route = Routes.SKILL_FILE,
            arguments = listOf(
                navArgument("skillId") { type = NavType.StringType },
                navArgument("relativePath") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val skillId = backStackEntry.arguments?.getString("skillId") ?: return@composable
            val rawPath = backStackEntry.arguments?.getString("relativePath") ?: "SKILL.md"
            val relativePath = java.net.URLDecoder.decode(rawPath, "UTF-8")
            if (skillRepository != null) {
                SkillFileViewerScreen(
                    skillId = skillId,
                    relativePath = relativePath,
                    skillRepository = skillRepository,
                    onBack = { navController.safePopBackStack() },
                )
            }
        }

        composable(Routes.MINIS_SKILLS_BROWSER) {
            if (skillRepository != null) {
                MinisSkillsBrowserScreen(
                    skillRepository = skillRepository,
                    onBack = { navController.safePopBackStack() },
                )
            }
        }

        // [T-subagent-ui] Second-level page: live execution process of one
        // sub-agent run. The run list is pushed from the ChatScreen's VM
        // (per-chat registry) so the page re-renders on every streaming
        // update; the route carries only the stable run id.
        composable(
            Routes.SUBAGENT_DETAIL,
            arguments = listOf(
                navArgument("runId") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val runId = backStackEntry.arguments?.getString("runId") ?: return@composable
            SubagentDetailScreen(
                runId = runId,
                onBack = { navController.safePopBackStack() },
                // [T-subagent-user-cancel] The holder carries the chat layer's
                // cancel action (nav has no VM reference) — same bridge that
                // supplies the runs flow.
                onStop = { id -> com.openminis.app.ui.subagent.ChatSubagentRunsHolder.cancelRun?.invoke(id) },
            )
        }

        composable(
            Routes.TERMINAL,
            arguments = listOf(
                androidx.navigation.navArgument("initCommand") {
                    type = androidx.navigation.NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                androidx.navigation.navArgument("sessionId") {
                    type = androidx.navigation.NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { backStackEntry ->
            val context = androidx.compose.ui.platform.LocalContext.current
            val initCommand = backStackEntry.arguments?.getString("initCommand")
            val sessionId = backStackEntry.arguments?.getString("sessionId")
            // [T-terminal-tabs] 多标签容器自己建 / 收 PTY；页面不再持有单个
            // session（那正是"只能开一个终端"的原因）。
            com.openminis.app.ui.terminal.TerminalTabsScreen(
                context = context.applicationContext,
                onBack = { navController.safePopBackStack() },
                initCommand = initCommand,
                sessionId = sessionId,
            )
        }

        composable(Routes.MEMORY) {
            if (memoryRepository != null) {
                MemoryManagementScreen(
                    memoryRepository = memoryRepository,
                    onBack = { navController.safePopBackStack() },
                    onFileClick = { fileName, isGlobal ->
                        navController.safeNavigate(Routes.memoryFileEdit(fileName, isGlobal))
                    },
                )
            }
        }

        // [T-mcp-integration-android] MCP Integrations management screen.
        composable(Routes.MCP) {
            if (mcpRepository != null) {
                com.openminis.app.ui.settings.MCPIntegrationsScreen(
                    mcpRepository = mcpRepository,
                    onBack = { navController.safePopBackStack() },
                    envVarRepository = envVarRepository,
                )
            }
        }

        // [T-soul-md] SOUL.md editor.
        composable(Routes.SOUL) {
            com.openminis.app.ui.settings.SoulSettingsScreen(
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(
            route = Routes.MEMORY_FILE_EDIT,
            arguments = listOf(
                navArgument("fileName") { type = NavType.StringType },
                navArgument("isGlobal") { type = NavType.BoolType },
            ),
        ) { backStackEntry ->
            val fileName = backStackEntry.arguments?.getString("fileName") ?: return@composable
            val isGlobal = backStackEntry.arguments?.getBoolean("isGlobal") ?: false
            if (memoryRepository != null) {
                MemoryFileEditScreen(
                    fileName = fileName,
                    isGlobal = isGlobal,
                    memoryRepository = memoryRepository,
                    onBack = { navController.safePopBackStack() },
                )
            }
        }

        composable(Routes.PERMISSIONS) {
            OffloadPermissionScreen(
                onBack = { navController.safePopBackStack() },
                // [T-android-privileged-backend] Single Shizuku-protocol screen
                // handles both Shizuku and AXManager managers; the old
                // multi-backend screen was retired in favour of a single
                // surface (the two managers share one binder slot, so a
                // multi-backend abstraction was misleading).
                onOpenPrivilegedBackend = { navController.safeNavigate(Routes.SHIZUKU) },
            )
        }

        composable(Routes.SHIZUKU) {
            ShizukuPermissionScreen(
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(Routes.SYSTEM_PERMISSIONS) {
            SystemPermissionsScreen(
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(Routes.USAGE_STATS) {
            UsageStatsScreen(
                chatDao = chatRepository.dao,
                providerConfig = providerRepository.config.value,
                onBack = { navController.safePopBackStack() },
            )
        }

        // [feat-provider-health] Per-model TTFB / success-rate panel.
        composable(Routes.PROVIDER_HEALTH) {
            ProviderHealthScreen(
                onBack = { navController.safePopBackStack() },
            )
        }

        // [OPT-restore-doh] Network settings — DoH.
        composable(Routes.NETWORK_SETTINGS) {
            NetworkSettingsScreen(
                onBack = { navController.safePopBackStack() },
                onDiagnosticsClick = { navController.safeNavigate(Routes.NETWORK_DIAGNOSTICS) },
            )
        }

        // [T-client-spoof] 客户端伪装设置页。
        composable(Routes.CLIENT_SPOOF) {
            ClientSpoofScreen(onBack = { navController.safePopBackStack() })
        }

        // [feat1-network-diagnostics] Staged per-origin probe panel.
        composable(Routes.NETWORK_DIAGNOSTICS) {
            val baseUrls = providerRepository.config.value.instances
                .mapNotNull { it.effectiveBaseURL }
                .plus(defaultProbeOrigins())
            NetworkDiagnosticsScreen(
                providerBaseUrls = baseUrls,
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(Routes.APPEARANCE) {
            AppearanceScreen(
                onBack = { navController.safePopBackStack() },
                onChatMenuClick = { navController.safeNavigate(Routes.CHAT_MENU) },
            )
        }

        composable(Routes.CHAT_MENU) {
            ChatMenuSettingsScreen(
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(Routes.BACKGROUND) {
            BackgroundSettingsScreen(
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(Routes.LOGS) {
            LogManagementScreen(
                onBack = { navController.safePopBackStack() },
                onLogFileClick = { fileName ->
                    navController.safeNavigate(Routes.logDetail(fileName))
                },
            )
        }

        composable(
            route = Routes.LOG_DETAIL,
            arguments = listOf(navArgument("fileName") { type = NavType.StringType }),
        ) { backStackEntry ->
            val fileName = backStackEntry.arguments?.getString("fileName") ?: return@composable
            LogDetailScreen(
                fileName = fileName,
                onBack = { navController.safePopBackStack() },
            )
        }

        composable(Routes.ONBOARDING_MODELS) {
            OnboardingModelSelectionScreen(
                providerRepository = providerRepository,
                onBack = { navController.safePopBackStack() },
            )
        }

    }
}

/**
 * [feat1-network-diagnostics] The default endpoint of each provider type —
 * always probed in the diagnostics panel even when no instance overrides
 * its base URL (an instance on the default base contributes its default
 * origin here). Mirrors ProviderFactory.defaultBaseFor.
 */
private fun defaultProbeOrigins(): List<String> = listOf(
    "https://api.anthropic.com",
    "https://api.openai.com/v1",
    "https://generativelanguage.googleapis.com/v1beta",
    "https://openrouter.ai/api/v1",
    "https://api.x.ai/v1",
    "https://api.deepseek.com/v1",
)
