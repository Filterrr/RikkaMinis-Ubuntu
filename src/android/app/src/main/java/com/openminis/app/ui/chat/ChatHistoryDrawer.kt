package com.openminis.app.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.openminis.app.R
import com.openminis.app.config.ChatActionSpec
import com.openminis.app.data.db.ChatSessionEntity
import com.openminis.app.data.db.ProjectEntity
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.service.SessionActivityTracker
import com.openminis.app.ui.components.MinisAlertDialog
import com.openminis.app.ui.sessions.DatePeriod
import com.openminis.app.ui.sessions.categoryStyle
import com.openminis.app.ui.sessions.groupSessionsByDate
import com.openminis.app.ui.sessions.relativeDate
// [ui-contrast] Category accent palette follows the in-app theme.
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.theme.LocalChatPalette
import com.openminis.app.ui.theme.LocalPorcelainStyle
import com.openminis.app.ui.theme.PorcelainColors
import com.openminis.app.ui.theme.PorcelainWatermark
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Stable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** 返回键和抽屉共用这份状态，别各管各的。筛选独立存，收搜索不动它。 */
@Stable
class DrawerSearchState {
    var expanded by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
        private set

    fun open() { expanded = true }
    fun updateQuery(value: String) { query = value }
    fun close() {
        query = ""
        expanded = false
    }
}

/**
 * RikkaHub-style chat-history drawer that slides out from the left of the
 * chat screen. Mirrors [com.openminis.app.ui.sessions.SessionListScreen] but
 * in a slimmer, always-available form so the user can switch conversations
 * without leaving the current chat (the session list remains reachable as the
 * navigation start destination).
 *
 * Data comes straight off [ChatRepository.observeSessions] — the same Room
 * flow the full list uses — so pins, deletions, titles and last-message
 * previews stay live and consistent with the standalone list. Section
 * grouping, category icons and relative timestamps reuse the (now `internal`)
 * helpers exported by SessionListScreen so there is a single source of truth.
 *
 * @param currentSessionId the chat currently displayed, highlighted in the list.
 * @param draft the persisted unsent-draft snapshot (id + text) to surface as a
 *        "Draft" row; null hides the row. The row is hidden while the user is
 *        already inside that draft.
 * @param onOpenDraft resume the draft session (caller closes the drawer).
 * @param onDiscardDraft drop the persisted draft (user confirms in the dialog).
 * @param onSessionClick open another conversation (caller closes the drawer).
 * @param onNewChat start a fresh draft, scoped to the selected project only when
 *        the user explicitly taps New inside that project.
 * @param footerActions the resolved, availability-filtered list of actions to
 *        render in the bottom bar. Empty list hides the footer entirely
 *        (divider + bar). Each spec carries the key, icon and title.
 * @param onAction single dispatcher for footer action taps — the caller
 *        resolves the key into the actual side effect (open sheet, navigate,
 *        toggle state).
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ChatHistoryDrawer(
    chatRepository: ChatRepository,
    currentSessionId: String,
    draft: com.openminis.app.data.ComposerDraftStore.DraftSnapshot? = null,
    onOpenDraft: () -> Unit = {},
    onDiscardDraft: () -> Unit = {},
    onSessionClick: (String) -> Unit,
    // [T-message-fork-polish] Open the fork's SOURCE session and highlight
    // the anchor message (Routes.chat(sid, focusMessageId)). Null → the
    // lineage badge doesn't render (host has no focus-capable navigation).
    onOpenForkParent: ((fromSid: String, anchorMessageId: String) -> Unit)? = null,
    onNewChat: (projectId: String?) -> Unit,
    footerActions: List<ChatActionSpec> = emptyList(),
    onAction: (String) -> Unit = {},
    onPinSession: (String) -> Unit = {},
    /**
     * [P2-project-space-fix] 抽屉里的"项目 / 工作流"快捷入口。
     *
     * 这两块原来只在 设置 → 项目 / 工作流 里能进，而抽屉是用户每天都在的
     * 地方 —— 建个项目要穿三层菜单。这里给一行直达，null = 不显示
     * （没有挂载这两块能力的宿主不该看到死按钮）。
     */
    onOpenProjects: (() -> Unit)? = null,
    onOpenWorkflows: (() -> Unit)? = null,
    /** 打开指定会话的项目选择器；null 时长按菜单隐藏项目动作。 */
    onPickProjectSession: ((String) -> Unit)? = null,
    browseState: DrawerBrowseState = remember { DrawerBrowseState() },
    searchState: DrawerSearchState = remember { DrawerSearchState() },
    drawerOpen: Boolean = true,
) {
    val sessions by remember(chatRepository) { chatRepository.observeSessions() }
        .collectAsState(initial = emptyList())

    // 查询词、展开、筛选各管各的。异步结果只认当前词，取消后不准回写旧结果。
    val searchQuery = searchState.query
    val searchExpanded = searchState.expanded
    var searchResults by remember { mutableStateOf<List<ChatSessionEntity>>(emptyList()) }
    var completedSearchQuery by remember { mutableStateOf("") }
    val searchActive = searchExpanded && searchQuery.isNotBlank()
    val filter = browseState.filter
    val projectListState = rememberLazyListState()

    val messageCounts by remember(chatRepository) { chatRepository.observeMessageCountsPerSession() }
        .collectAsState(initial = emptyMap())
    // [feat/assistant-question-badges] 全库待答 → sessionId 计数。
    // 抽屉是用户"看哪个对话在等我"的地方，所以徽标必须从这里出：
    // 每个会话各开一个 Flow 会在长列表上炸成 N 条查询，一条全库流就够。
    val pendingQuestionRows by remember(chatRepository) {
        chatRepository.observePendingQuestions()
    }.collectAsState(initial = emptyList())
    val pendingCounts = remember(pendingQuestionRows) {
        pendingQuestionCounts(
            pendingQuestionRows.map { PendingQuestionTarget(it.sessionId, it.id) },
        )
    }
    val visibleSessions = remember(sessions, messageCounts) {
        sessions.filter {
            // [P1-draft-loss] A promoted draft deliberately has NO message:
            // the complete unsent body is its only durable copy, so it must
            // stay reachable from history instead of vanishing. Same rule as
            // SessionComposerDraft.isVisible, kept inline here because this
            // filter is also a source-level contract (DrawerSearchWiringTest).
            it.pinnedAt != null || (messageCounts[it.id] ?: 0) > 0 ||
                !it.composerDraft.isNullOrBlank()
        }
    }
    LaunchedEffect(searchExpanded, searchQuery, sessions, messageCounts) {
        val q = searchQuery.trim()
        searchResults = emptyList()
        completedSearchQuery = ""
        if (!searchExpanded || q.isEmpty()) return@LaunchedEffect
        delay(150)
        val hits = try {
            chatRepository.searchSessions(q)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        currentCoroutineContext().ensureActive()
        searchResults = hits
        completedSearchQuery = q
    }
    val searchPending = searchActive && completedSearchQuery != searchQuery.trim()
    var filterNow by remember { mutableStateOf(System.currentTimeMillis()) }
    // 抽屉一直开着时，最近七天也得过期，不能把打开时的时间钉死。
    LaunchedEffect(drawerOpen, filter, sessions) {
        filterNow = System.currentTimeMillis()
        if (drawerOpen && filter == DrawerFilter.RECENT) {
            while (true) {
                delay(60_000)
                filterNow = System.currentTimeMillis()
            }
        }
    }

    // 项目必须从项目表订阅，不能拿成员会话反推：新建的空项目也得显示。
    var projects by remember(chatRepository) { mutableStateOf<List<ProjectEntity>>(emptyList()) }
    var projectsLoading by remember(chatRepository) { mutableStateOf(true) }
    var projectsLoadFailed by remember(chatRepository) { mutableStateOf(false) }
    LaunchedEffect(drawerOpen, chatRepository) {
        if (drawerOpen) {
            projectsLoading = true
            projectsLoadFailed = false
            try {
                val dao = chatRepository.projectDao
                if (dao == null) {
                    projects = emptyList()
                    projectsLoading = false
                } else {
                    dao.observeActive().collect { active ->
                        projects = active
                        projectsLoading = false
                        val selectedId = browseState.selectedProjectId
                        if (selectedId != null && active.none { it.id == selectedId }) {
                            browseState.backToProjects()
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                projects = emptyList()
                browseState.backToProjects()
                projectsLoadFailed = true
                projectsLoading = false
            }
        }
    }
    val projectNames = remember(projects) { projects.associate { it.id to it.name } }
    val projectRows = remember(projects, sessions) {
        val counts = DrawerProjectFilter.sessionCounts(sessions) { it.projectId }
        projects.map { DrawerProjectRow(it.id, it.name, it.description, counts[it.id] ?: 0) }
    }
    // 只从完整活动项目表解析选择，不能因为项目内搜索没有命中项目名而退出。
    val selectedProject = projectRows.firstOrNull { it.id == browseState.selectedProjectId }
    val showingProjects = filter == DrawerFilter.PROJECT && selectedProject == null
    val filteredProjects = remember(projectRows, sessions, showingProjects, searchActive, searchPending, searchResults, searchQuery) {
        if (!showingProjects || !searchActive) return@remember projectRows
        val rootsById = sessions.associateBy { it.id }
        val matchingProjectIds = if (searchPending) emptySet() else searchResults
            .mapNotNull { rootsById[it.id]?.projectId }.toSet()
        DrawerProjectFilter.apply(projectRows, searchQuery, matchingProjectIds)
    }

    // 明确归入项目的根会话即使还没有消息也要显示；全部/最近仍沿用原可见性规则。
    val scopedSessions = remember(sessions, visibleSessions, filter, selectedProject?.id) {
        if (filter == DrawerFilter.PROJECT) {
            DrawerProjectFilter.members(sessions, selectedProject?.id) { it.projectId }
        } else visibleSessions
    }
    val filteredSessions = remember(scopedSessions, filter, filterNow, searchActive, searchPending, searchResults) {
        // 命中行可能已经被移出项目，按实时成员 id 取最新行而不是直接渲染旧搜索快照。
        val candidates = when {
            !searchActive -> scopedSessions
            searchPending -> emptyList()
            else -> {
                val scopedById = scopedSessions.associateBy { it.id }
                searchResults.mapNotNull { scopedById[it.id] }
            }
        }
        if (filter == DrawerFilter.PROJECT) candidates
        else DrawerSessionFilter.apply(candidates, filter, filterNow, { it.projectId }, { it.updatedAt })
    }
    val grouped = remember(filteredSessions) { groupSessionsByDate(filteredSessions) }

    var longPressTarget by remember { mutableStateOf<ChatSessionEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<ChatSessionEntity?>(null) }

    // 材质仅控制颜色和装饰；两种主题共用搜索行和筛选逻辑。
    val palette = LocalChatPalette.current
    val porcelain = LocalPorcelainStyle.current
    val context = LocalContext.current
    val latestUpdate = visibleSessions.maxOfOrNull { it.updatedAt }
    val searchFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val closeSearch: () -> Unit = {
        searchState.close()
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }
    val startChat: () -> Unit = { onNewChat(selectedProject?.id) }
    val backToProjects: () -> Unit = {
        if (searchExpanded) closeSearch()
        browseState.backToProjects()
    }
    LaunchedEffect(drawerOpen, searchExpanded) {
        if (!drawerOpen) {
            if (searchExpanded) closeSearch()
            browseState.backToProjects()
        } else if (searchExpanded) {
            // AnimatedContent 先把输入框挂好，再要焦点，别对空气 requestFocus。
            delay(80)
            searchFocus.requestFocus()
            keyboardController?.show()
        } else {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }
    BackHandler(enabled = drawerOpen && (searchExpanded || selectedProject != null)) {
        if (searchExpanded) closeSearch() else backToProjects()
    }

    ModalDrawerSheet(
        modifier = Modifier.width(300.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (porcelain) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 8.dp),
                ) {
                    PorcelainWatermark(
                        modifier = Modifier.align(Alignment.TopEnd),
                        width = 128.dp,
                        alphaOverride = if (palette.isDark) 0.05f else 0.07f,
                    )
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "RikkaMinis",
                            fontSize = 10.sp,
                            letterSpacing = 0.12.em,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.secondaryText,
                        )
                        Text(
                            text = stringResource(R.string.porcelain_drawer_title),
                            fontSize = 21.sp,
                            lineHeight = 26.sp,
                            fontFamily = FontFamily.Serif,
                            fontWeight = FontWeight.Bold,
                            color = palette.primaryText,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Text(
                            text = if (latestUpdate != null) {
                                stringResource(
                                    R.string.porcelain_drawer_summary,
                                    visibleSessions.size,
                                    relativeDate(context, latestUpdate),
                                )
                            } else {
                                "${visibleSessions.size} ${stringResource(R.string.drawer_stat_sessions)}"
                            },
                            fontSize = 11.sp,
                            color = palette.secondaryText,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            } else {
                // Default material keeps its original bare app-name header.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        fontSize = 20.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // 两套材质共用原位搜索；宽度动画在父 Row 上跑，不是只换一张皮。
            DrawerSearchActions(
                expanded = searchExpanded,
                query = searchQuery,
                searchFocus = searchFocus,
                onQueryChange = searchState::updateQuery,
                onOpen = searchState::open,
                onClose = closeSearch,
                onNewChat = startChat,
                searchHint = stringResource(if (showingProjects) R.string.drawer_project_search_hint else R.string.drawer_search_hint),
            )

            // 原常驻搜索框让位给筛选片；搜索展开也不许把这行藏掉。
            DrawerFilterChips(
                selected = filter,
                sessions = visibleSessions,
                nowMillis = filterNow,
                onSelect = { tab ->
                    if (selectedProject != null && tab == DrawerFilter.PROJECT) backToProjects()
                    else browseState.selectFilter(tab)
                },
                projectCount = projects.size,
            )
            if (selectedProject != null) {
                DrawerProjectHeader(project = selectedProject, onBack = backToProjects)
            }

            // [composer-draft-v1] Persistent unsent-draft entry. Click resumes
            // the draft session; long-press discards it. Shown above the
            // session list, even when there are no sessions yet.
            var discardDraft by remember { mutableStateOf(false) }
            draft?.takeIf { filter != DrawerFilter.PROJECT }?.let { d ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = onOpenDraft,
                            onLongClick = { discardDraft = true },
                        )
                        .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = d.text.trim(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(R.string.draft_label),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }
            if (discardDraft) {
                MinisAlertDialog(
                    onDismissRequest = { discardDraft = false },
                    title = stringResource(R.string.draft_label),
                    confirmText = stringResource(R.string.delete),
                    onConfirm = {
                        onDiscardDraft()
                        discardDraft = false
                    },
                    text = stringResource(R.string.draft_discard_confirm),
                    isDestructive = true,
                )
            }

            if (showingProjects) {
                DrawerProjectList(
                    projects = filteredProjects,
                    loading = projectsLoading,
                    loadFailed = projectsLoadFailed,
                    searchActive = searchActive,
                    searchPending = searchPending,
                    onProjectClick = { projectId ->
                        // 搜项目名后点进去，不能拿项目名继续筛会话。
                        if (searchExpanded) closeSearch()
                        browseState.selectProject(projectId)
                    },
                    onManageProjects = onOpenProjects,
                    modifier = Modifier.weight(1f),
                    listState = projectListState,
                )
            } else if (searchActive) {
                // [feat-drawer-search] Flat result list, most recently
                // updated first (DAO orders by s.updated_at DESC). Header
                // states the match count so empty results are unambiguous.
                LazyColumn(modifier = Modifier.weight(1f)) {
                    item(key = "search-header") {
                        Text(
                            text = if (searchPending) stringResource(R.string.common_loading)
                            else androidx.compose.ui.res.pluralStringResource(
                                R.plurals.drawer_search_result_count,
                                filteredSessions.size,
                                filteredSessions.size,
                            ),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 2.dp),
                        )
                    }
                    if (!searchPending && filteredSessions.isEmpty()) {
                        item(key = "search-empty") {
                            Text(
                                text = stringResource(R.string.drawer_search_empty),
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                            )
                        }
                    }
                    items(filteredSessions, key = { it.id }) { session ->
                        val lineage = remember(session.source) {
                            ForkMapper.parseForkSource(session.source)
                        }
                        DrawerSessionRow(
                            session = session,
                            selected = session.id == currentSessionId,
                            onClick = { onSessionClick(session.id) },
                            onLongClick = { longPressTarget = session },
                            isPinned = session.pinnedAt != null,
                            onTogglePin = { onPinSession(session.id) },
                            forkLineage = lineage,
                            onOpenForkParent = onOpenForkParent,
                            projectName = if (selectedProject == null) session.projectId?.let { projectNames[it] } else null,
                            pendingQuestionCount = pendingCounts[session.id] ?: 0,
                        )
                    }
                    item { Spacer(modifier = Modifier.height(8.dp)) }
                }
            } else if (filteredSessions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(
                            when {
                                selectedProject != null -> R.string.projects_sessions_empty
                                filter == DrawerFilter.ALL -> R.string.no_sessions
                                else -> R.string.drawer_filter_empty
                            },
                        ),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                // weight(1f) is required: a bare LazyColumn inside the Column
                // would measure against the sheet's full maxHeight and push
                // the footer off-screen.
                LazyColumn(modifier = Modifier.weight(1f)) {
                    grouped.forEach { (period, group) ->
                        item(key = "header-${period.name}") {
                            // [ui-polish-B] Pass the group size so the header
                            // can state "Today 3". The grouped list already
                            // holds the sessions here, so this is free — and in
                            // a long scrolled list it is the only thing telling
                            // the user how much is in a section they have not
                            // finished reading.
                            DrawerSectionHeader(
                                period,
                                group.size,
                                groupPendingQuestionCount(group.map { it.id }, pendingCounts),
                            )
                        }
                        items(group, key = { it.id }) { session ->
                            val lineage = remember(session.source) {
                                ForkMapper.parseForkSource(session.source)
                            }
                            DrawerSessionRow(
                                session = session,
                                selected = session.id == currentSessionId,
                                onClick = { onSessionClick(session.id) },
                                onLongClick = { longPressTarget = session },
                                isPinned = session.pinnedAt != null,
                                onTogglePin = { onPinSession(session.id) },
                                // [T-message-fork-polish] Branch lineage badge:
                                // forked sessions show a CallSplit chip that
                                // jumps to the SOURCE session's anchor message.
                                forkLineage = lineage,
                                onOpenForkParent = onOpenForkParent,
                                projectName = if (selectedProject == null) session.projectId?.let { projectNames[it] } else null,
                                pendingQuestionCount = pendingCounts[session.id] ?: 0,
                            )
                        }
                    }
                    item { Spacer(modifier = Modifier.height(8.dp)) }
                }
            }

            // Footer: a configurable action bar rendered from the resolved pin
            // order, filtered by availability (Skills / MCPs / Memory only show
            // when their backing repository is present). FlowRow right-aligned
            // lets the icons wrap naturally when the user pins many actions,
            // while keeping the standard IconButton touch target. Empty list
            // (nothing pinned) hides the footer entirely — divider + bar both
            // gone — so the history list fills the drawer.
            // [porcelain-ui] 统计条：会话数 / 消息数。数字用衬线，跟标题同族，
            // 这是设计稿里「画册扉页」的那一笔。只报真实数据 —— 设计稿上的
            // token 用量在这个作用域拿不到，不编。
            if (porcelain) {
                val statSessions = if (showingProjects) {
                    val projectIds = filteredProjects.map { it.id }.toSet()
                    sessions.filter { it.projectId in projectIds }
                } else filteredSessions
                val totalMessages = statSessions.sumOf { messageCounts[it.id] ?: 0 }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = statSessions.size.toString(),
                            fontFamily = FontFamily.Serif,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.drawer_stat_sessions),
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = totalMessages.toString(),
                            fontFamily = FontFamily.Serif,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.drawer_stat_messages),
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 22.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }

            // [P2-project-space-fix] 项目 / 工作流直达入口。
            // 放在 footer 图标行之前、统计条之后：这是"去别处"的动作，
            // 和下面的会话操作分开，不会被误当成同一个操作组。
            if (onOpenProjects != null || onOpenWorkflows != null) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 22.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    onOpenProjects?.let { open ->
                        DrawerShortcut(
                            icon = Icons.Outlined.Folder,
                            label = stringResource(R.string.projects_title),
                            onClick = open,
                        )
                    }
                    onOpenWorkflows?.let { open ->
                        DrawerShortcut(
                            icon = Icons.Outlined.AccountTree,
                            label = stringResource(R.string.settings_workflows),
                            onClick = open,
                        )
                    }
                }
            }

            if (footerActions.isNotEmpty()) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalArrangement = Arrangement.Center,
                ) {
                    footerActions.forEach { spec ->
                        IconButton(onClick = { onAction(spec.key) }) {
                            Icon(
                                imageVector = spec.icon,
                                contentDescription = stringResource(spec.titleRes),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    longPressTarget?.let { target ->
        DrawerSessionActionsDialog(
            onDismissRequest = { longPressTarget = null },
            title = com.openminis.app.data.SessionTitleSanitizer.display(
                target.title,
                stringResource(R.string.projects_untitled_session),
            ),
            onDelete = {
                longPressTarget = null
                deleteTarget = target
            },
            onPickProject = onPickProjectSession?.let { pickProject ->
                {
                    longPressTarget = null
                    pickProject(target.id)
                }
            },
        )
    }

    deleteTarget?.let { target ->
        MinisAlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = stringResource(R.string.sessionlist_delete_one_title),
            // [T-message-fork-polish] Forked children survive a parent delete
            // (their rows AND media were copied at fork time) — say so, or the
            // user assumes the branches disappear too.
            text = deleteTextWithForkCount(chatRepository, target),
            confirmText = stringResource(R.string.delete),
            isDestructive = true,
            onConfirm = {
                val id = target.id
                deleteTarget = null
                // deletion is a fire-and-forget DB write mirroring
                // SessionListViewModel.deleteSession (row + messages gone,
                // VM store released, badges cleared).
                deleteSessionAndCleanup(chatRepository, id)
                // If the user just deleted the chat they're viewing, drop back
                // to a fresh draft so the screen isn't showing a dead session.
                if (id == currentSessionId) onNewChat(null)
            },
        )
    }
}

@Composable
internal fun DrawerSearchActions(
    expanded: Boolean,
    query: String,
    searchFocus: FocusRequester,
    onQueryChange: (String) -> Unit,
    onOpen: () -> Unit,
    onClose: () -> Unit,
    onNewChat: () -> Unit,
    searchHint: String = stringResource(R.string.drawer_search_hint),
) {
    val palette = LocalChatPalette.current
    val porcelain = LocalPorcelainStyle.current
    val newChatLabel = stringResource(R.string.drawer_new_chat)
    val newChatWeight by animateFloatAsState(
        targetValue = if (expanded) 0.4f else 1f,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "drawer-search-weight",
    )
    Row(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = if (porcelain) 20.dp else 12.dp, vertical = 2.dp)
            .testTag("drawer-search-actions"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(newChatWeight)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(MaterialTheme.colorScheme.primary)
                .clickable(onClick = onNewChat)
                .testTag("drawer-new-chat")
                .semantics(mergeDescendants = true) { contentDescription = newChatLabel }
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Default.Add, contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
            AnimatedVisibility(
                visible = !expanded,
                enter = fadeIn(tween(160)),
                exit = fadeOut(tween(100)),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.width(6.dp))
                    Text(newChatLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimary, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
        }
        AnimatedContent(
            targetState = expanded,
            modifier = Modifier.weight(2f - newChatWeight).heightIn(min = 48.dp),
            transitionSpec = {
                (fadeIn(tween(160, delayMillis = 40)) + scaleIn(tween(200), initialScale = 0.97f))
                    .togetherWith(fadeOut(tween(100)))
            },
            label = "drawer-search-content",
        ) { editing ->
            if (editing) {
                SearchInlineEditor(query, onQueryChange, searchFocus, onClose, searchHint)
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .border(0.5.dp, palette.inputBorder, RoundedCornerShape(11.dp))
                        .clickable(onClick = onOpen)
                        .testTag("drawer-search-button")
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Default.Search, contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.drawer_search_action), fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun SearchInlineEditor(
    query: String,
    onQueryChange: (String) -> Unit,
    searchFocus: FocusRequester,
    onClose: () -> Unit,
    hint: String,
) {
    val palette = LocalChatPalette.current
    val keyboardController = LocalSoftwareKeyboardController.current
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = androidx.compose.ui.text.TextStyle(
            fontSize = 13.sp, lineHeight = 20.sp, color = palette.primaryText,
        ),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .focusRequester(searchFocus)
            .clip(RoundedCornerShape(11.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(0.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(11.dp))
            .testTag("drawer-search-input"),
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Search, contentDescription = null,
                    tint = palette.secondaryText, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(7.dp))
                Box(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    if (query.isEmpty()) {
                        Text(hint, fontSize = 13.sp,
                            lineHeight = 20.sp, color = palette.secondaryText, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    innerTextField()
                }
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp).testTag("drawer-search-close")) {
                    Icon(Icons.Default.Close,
                        contentDescription = stringResource(R.string.drawer_search_close),
                        tint = palette.secondaryText, modifier = Modifier.size(18.dp))
                }
            }
        },
    )
}

@Composable
internal fun DrawerFilterChips(
    selected: DrawerFilter,
    sessions: List<ChatSessionEntity>,
    nowMillis: Long,
    onSelect: (DrawerFilter) -> Unit,
    projectCount: Int = 0,
) {
    val porcelain = LocalPorcelainStyle.current
    val palette = LocalChatPalette.current
    val options = listOf(
        DrawerFilter.ALL to R.string.drawer_filter_all,
        DrawerFilter.PROJECT to R.string.drawer_filter_project,
        DrawerFilter.RECENT to R.string.drawer_filter_recent,
    )
    Row(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = if (porcelain) 20.dp else 12.dp, vertical = 2.dp)
            .selectableGroup().testTag("drawer-filter-chips"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { (value, labelRes) ->
            val active = selected == value
            val label = stringResource(labelRes)
            val count = if (value == DrawerFilter.PROJECT) projectCount else sessions.count {
                DrawerSessionFilter.matches(value, it.projectId, it.updatedAt, nowMillis)
            }
            val spokenLabel = if (value == DrawerFilter.RECENT) {
                stringResource(R.string.drawer_filter_recent_description)
            } else label
            Box(
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .selectable(selected = active, role = Role.Tab, onClick = { onSelect(value) })
                    .semantics { contentDescription = spokenLabel }
                    .testTag("drawer-filter-${value.name.lowercase()}"),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                            else androidx.compose.ui.graphics.Color.Transparent)
                        .border(0.5.dp, if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                            else palette.inputBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = when (value) {
                            DrawerFilter.ALL -> Icons.Outlined.GridView
                            DrawerFilter.PROJECT -> Icons.Outlined.Folder
                            DrawerFilter.RECENT -> Icons.Outlined.AccessTime
                        },
                        contentDescription = null,
                        tint = if (active) MaterialTheme.colorScheme.primary else palette.secondaryText,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) MaterialTheme.colorScheme.primary else palette.secondaryText,
                        modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(4.dp))
                    Text(count.toString(), fontSize = 10.sp,
                        color = if (active) MaterialTheme.colorScheme.primary else palette.secondaryText)
                }
            }
        }
    }
}

/**
 * [T-message-fork-polish] Build the delete-confirmation text, appending a
 * lineage note when the target session has fork children. Blocking read is
 * acceptable here (single indexed query on open, drawer-scoped); a failure
 * falls back to the plain message. Both plural forms are pre-resolved as
 * strings (composable-safe); only the count arrives asynchronously.
 */
@Composable
private fun deleteTextWithForkCount(
    chatRepository: ChatRepository,
    target: ChatSessionEntity,
): String {
    val base = stringResource(R.string.sessionlist_delete_message)
    val oneTemplate = stringResource(R.string.fork_delete_children_one)
    val manyTemplate = stringResource(R.string.fork_delete_children_many)
    var childrenNote by remember(target.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(target.id) {
        childrenNote = runCatching {
            chatRepository.dao.forkChildrenOf(target.id).size
        }.getOrNull()?.takeIf { it > 0 }?.let { count ->
            val template = if (count == 1) oneTemplate else manyTemplate
            "\n\n" + java.text.MessageFormat.format(
                template.replace("%1\$d", "{0,number,integer}"),
                count,
            )
        }
    }
    return base + (childrenNote ?: "")
}

/**
 * Delete a session and release its resources. Mirrors
 * SessionListViewModel.deleteSession so drawer deletions behave identically to
 * list deletions (row + messages gone, VM store released, badges cleared).
 */
private val drawerIoScope =
    kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )

private fun deleteSessionAndCleanup(chatRepository: ChatRepository, id: String) {
    drawerIoScope.launch {
        chatRepository.deleteSession(id)
        ChatViewModelStore.release(id)
        com.openminis.app.service.SessionBadgeStore.clear(id)
        // [fix-todo-session-scope] A deleted conversation's task list must
        // not linger in the store (memory + stale content if the id were
        // ever reused).
        com.openminis.app.tools.TodoStore.dropSession(id)
    }
}

@Composable
private fun DrawerSectionHeader(period: DatePeriod, count: Int, pendingQuestions: Int = 0) {
    val title = when (period) {
        DatePeriod.PINNED -> stringResource(R.string.sessionlist_section_pinned)
        DatePeriod.TODAY -> stringResource(R.string.sessionlist_section_today)
        DatePeriod.YESTERDAY -> stringResource(R.string.sessionlist_section_yesterday)
        DatePeriod.THIS_WEEK -> stringResource(R.string.sessionlist_section_this_week)
        DatePeriod.THIS_MONTH -> stringResource(R.string.sessionlist_section_this_month)
        DatePeriod.EARLIER -> stringResource(R.string.sessionlist_section_earlier)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .padding(top = 4.dp),
    ) {
        if (period == DatePeriod.PINNED) {
            Icon(
                imageVector = Icons.Default.PushPin,
                contentDescription = null,
                // [T-dark-pin-visibility] onSurfaceVariant at 13dp reads as
                // near-invisible on the near-black ModalDrawerSheet surface
                // (#0E1514 dark background vs #BEC9C6 variant grey). Use the
                // theme primary (teal in both palettes) so the pinned-section
                // indicator keeps clear contrast in dark mode while staying
                // legible in light mode.
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(13.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        // [porcelain-ui] 瓷羽的分组标题走「微标 + 发丝横线」：字号压到 10sp、
        // 加字距，横线向右延伸把剩余宽度吃掉，计数落在最右。这是画册扉页的
        // 排法，跟默认主题的 13sp 半粗标签不是一回事，所以整体分支。
        val porcelain = LocalPorcelainStyle.current
        Text(
            text = title,
            fontSize = if (porcelain) 10.sp else 13.sp,
            letterSpacing = if (porcelain) 0.12.em else 0.em,
            fontWeight = if (porcelain) FontWeight.Bold else FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (porcelain) {
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(0.5.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        // [ui-polish-B] Section count, e.g. "Today 3". Derived from the group
        // the caller already has, so it costs nothing — and in a long scrolled
        // drawer it is the only cue telling the user how much sits in a
        // section they have not finished reading. Shown at every count
        // (including 1) so the header reads consistently rather than
        // appearing and disappearing between sections.
        if (!porcelain) Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = count.toString(),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
        // [feat/assistant-question-badges] 分组徽标：这一组里合计几题待答。
        // 只给数字太干，前面挂个小问号圆点，让"3"不会被读成会话数。
        if (pendingQuestions > 0) {
            Spacer(modifier = Modifier.width(8.dp))
            val groupBadgeLabel = stringResource(R.string.assistant_question_group_badge, pendingQuestions)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .background(
                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(6.dp),
                    )
                    .padding(horizontal = 5.dp, vertical = 1.dp)
                    .semantics { contentDescription = groupBadgeLabel },
            ) {
                Icon(
                    imageVector = Icons.Default.HelpOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(10.dp),
                )
                Spacer(modifier = Modifier.width(2.dp))
                Text(
                    text = pendingQuestions.toString(),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/**
 * [P2-project-space-fix] 抽屉里的文字+图标快捷入口。
 *
 * 不用 IconButton：图标行已经有一排，再加两个纯图标用户猜不出是什么。
 * 带文字的按钮在这里更贵但更清楚 —— 这一行是"去别处"，不是高频操作。
 */
@Composable
private fun DrawerShortcut(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    androidx.compose.material3.TextButton(
        onClick = onClick,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = 10.dp,
            vertical = 4.dp,
        ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerSessionRow(
    session: ChatSessionEntity,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    isPinned: Boolean,
    onTogglePin: () -> Unit,
    // [T-message-fork-polish] Non-null → this session is a fork; the badge
    // shows its origin and tapping it jumps to the source anchor message.
    forkLineage: ForkMapper.ForkLineage? = null,
    onOpenForkParent: ((String, String) -> Unit)? = null,
    /**
     * [P2-project-space-fix] 这个会话属于哪个项目（名字）。
     *
     * 用行内徽标而不是把列表重排成"项目分组"：重排会动到分组/搜索/虚拟
     * 滚动的既有逻辑，风险远大于收益；徽标解决的是同一个问题——"这些会话
     * 分别属于哪个项目"，一眼能看出来。null = 不属于任何项目。
     */
    projectName: String? = null,
    /**
     * [feat/assistant-question-badges] 这个会话里还有几题等你回答。
     * 0 = 不画徽标。行左侧分类图标右上角挂一个小红点数字，比塞进标题行更省宽度，
     * 也不会挤掉标题的 ellipsis。
     */
    pendingQuestionCount: Int = 0,
) {
    // [ui-contrast] isDark goes into the remember key so a cached style never
    // survives an in-app theme switch carrying the other palette's colours.
    val isDark = ChatColors.isDark
    val style = remember(session.category, isDark) { categoryStyle(session.category, isDark) }
    val ctx = LocalContext.current
    val timeText = remember(session.updatedAt, ctx) { relativeDate(ctx, session.updatedAt) }
    val activeSessions by SessionActivityTracker.activeSessions.collectAsState()
    val isActive = session.id in activeSessions
    val porcelain = LocalPorcelainStyle.current
    val palette = LocalChatPalette.current
    val selectedShape = RoundedCornerShape(12.dp)
    val targetBackground = when {
        selected && porcelain -> palette.secondaryBg
        selected -> MaterialTheme.colorScheme.secondaryContainer
        else -> androidx.compose.ui.graphics.Color.Transparent
    }
    val animatedBackground by animateColorAsState(
        targetValue = targetBackground,
        animationSpec = if (porcelain) tween(durationMillis = 120) else snap(),
        label = "drawerSelectionBackground",
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clip(selectedShape)
            // Bypass even a pending porcelain animation when returning to default.
            .background(if (porcelain) animatedBackground else targetBackground)
            .then(
                if (selected && porcelain) {
                    Modifier.border(0.5.dp, palette.inputBorder, selectedShape)
                } else Modifier,
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Selection belongs to the row, not to the category's running badge.
        // Keep a 5dp slot across porcelain rows so selecting does not shift text.
        if (porcelain) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .then(
                        if (selected) Modifier.background(
                            if (palette.isDark) PorcelainColors.tide else PorcelainColors.teal,
                            CircleShape,
                        ) else Modifier,
                    ),
            )
        }
        Box(
            modifier = Modifier
                .size(34.dp)
                // [ui-polish-B] Was CircleShape. All 16 categories drew the
                // same circle and differed only by hue at 18% alpha — for
                // red/green colour-blind users `code` (orange), `writing`
                // (blue) and `research` (cyan) were effectively the same chip.
                // A rounded square adds a second, orthogonal cue: which shape
                // the row's glyph sits in. Kept at 34dp so the row rhythm
                // (and its 17dp glyph) is unchanged.
                .background(color = style.color.copy(alpha = 0.18f), shape = RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = style.icon,
                contentDescription = null,
                tint = style.color,
                modifier = Modifier.size(17.dp),
            )
            if (isActive) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(style.color, CircleShape)
                        .align(Alignment.BottomEnd),
                )
            }
            // [feat/assistant-question-badges] 待答徽标：数字挂在分类图标右上角。
            // 只画数字不画图标，13dp 的高对比容器在 34dp 方块上还看得清；
            // 超过 9 题显示 9+，不然一个三位数会把徽标撑成一条。
            if (pendingQuestionCount > 0) {
                val badgeLabel = stringResource(R.string.assistant_question_row_badge, pendingQuestionCount)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 1.dp, end = 1.dp)
                        .heightIn(min = 13.dp)
                        .widthIn(min = 13.dp)
                        .background(MaterialTheme.colorScheme.error, CircleShape)
                        .padding(horizontal = 3.dp, vertical = 1.dp)
                        .semantics { contentDescription = badgeLabel },
                ) {
                    Text(
                        text = if (pendingQuestionCount > 9) "9+" else pendingQuestionCount.toString(),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onError,
                        maxLines = 1,
                    )
                }
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = com.openminis.app.data.SessionTitleSanitizer.display(
                    session.title,
                    stringResource(R.string.chat_menu_new_chat),
                ),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            session.lastMessage?.takeIf { it.isNotBlank() }?.let { preview ->
                Text(
                    text = preview,
                    fontSize = 12.sp,
                    // Porcelain's 12sp preview needs opaque secondary text on
                    // both the drawer and selected secondaryBg in day/night.
                    // Default retains its existing 0.85 alpha hierarchy; its
                    // earlier contrast measurements do not apply to porcelain.
                    color = if (porcelain) palette.secondaryText
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // [T-message-fork-polish] Branch lineage chip. Tappable — jumps to
            // the source session and highlights the anchor message, so the
            // user can always answer "which conversation did this branch come
            // from?" without hunting through the list.
            if (forkLineage != null && onOpenForkParent != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            onOpenForkParent(forkLineage.fromSid, forkLineage.anchorMessageId)
                        }
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CallSplit,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(11.dp),
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = stringResource(R.string.fork_badge_from_parent),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // [P2-project-space-fix] 项目徽标：会话属于哪个项目，一行字说清。
        projectName?.takeIf { it.isNotBlank() }?.let { name ->
            Text(
                text = "· $name",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 120.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = timeText,
            fontSize = 11.sp,
            // [ui-polish-B] Was `outline`, which in the light scheme is
            // #D1D1D6 — a *separator* colour being used as an 11sp text
            // colour. Measured against the white row it came out at 1.52:1,
            // so the timestamp was legible as a shape but not as a value.
            // onSurfaceVariant is #3F4947 light / #BEC9C6 dark, i.e. 9.31 and
            // 10.01 on their respective rows — well clear of AA, and it is
            // already the token every other secondary label in the app uses.
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Pin toggle — inline icon, same style as the provider's favorite
        // star. Placed at the right edge of the row, after the timestamp.
        IconButton(
            onClick = onTogglePin,
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                imageVector = if (isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                contentDescription = stringResource(
                    if (isPinned) R.string.sessionlist_unpin else R.string.sessionlist_pin,
                ),
                tint = if (isPinned) MaterialTheme.colorScheme.primary
                // [ui-polish-B] Was `outlineVariant` — #D1D1D6 light /
                // #38383A dark, measuring 1.52:1 and 1.58:1. This is a
                // *tappable* control (28dp IconButton), not decoration, so it
                // has to clear the 3:1 non-text threshold before the user can
                // know it is there. Deriving from onSurfaceVariant at 0.7 gives
                // 4.04:1 (light, on white) and 5.85:1 (dark, on the #0E1514
                // drawer) from one expression that follows both palettes.
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
