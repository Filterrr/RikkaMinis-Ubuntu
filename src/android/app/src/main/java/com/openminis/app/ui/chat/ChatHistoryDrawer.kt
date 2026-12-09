package com.openminis.app.ui.chat

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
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
import kotlinx.coroutines.launch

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
 * @param onNewChat start a fresh draft chat — used only as the fallback when
 *        the user deletes the chat they are currently viewing from the drawer
 *        (no visible button: creating a chat lives in the "..." menu and the
 *        session list).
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
    onNewChat: () -> Unit,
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
) {
    val sessions by chatRepository.observeSessions()
        .collectAsState(initial = emptyList())

    // [feat-drawer-search] Search box above the list. Empty query = the
    // normal grouped view; non-empty = a flat, relevance-ordered result
    // list straight off ChatDao.searchSessions (title OR body LIKE match,
    // Room indices make it cheap at this scale). Debounce lives in the
    // LaunchedEffect below (150ms) so each keystroke doesn't hammer the DB.
    var searchQuery by remember { mutableStateOf("") }
    /**
     * [drawer-search-consolidate] 搜索框默认收起。
     *
     * 原来抽屉里有两个搜索控件：一个「搜索」按钮 + 一个输入框，两者共用
     * 同一个 searchQuery，按钮的唯一动作只是 requestFocus —— 纯重复，
     * 还占掉一整行高度（列表少露 2 条会话）。
     *
     * 现在只有一个输入框，且平时不占位：点标题栏的放大镜才展开并聚焦。
     * 会话多的人天天搜，所以入口必须一眼可见（图标常驻标题栏），
     * 但输入框本身不必常驻。
     */
    var searchExpanded by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<ChatSessionEntity>>(emptyList()) }
    var searchActive by remember { mutableStateOf(false) }
    LaunchedEffect(searchQuery) {
        if (searchQuery.isBlank()) {
            searchActive = false
            searchResults = emptyList()
        } else {
            kotlinx.coroutines.delay(150)
            val q = searchQuery.trim()
            searchResults = runCatching {
                chatRepository.searchSessions("%$q%")
            }.getOrDefault(emptyList())
            searchActive = true
        }
    }

    // [P0-1-drawer-title-visibility] Visibility must not depend on the
    // auto-generated title: a session that has real messages has to be
    // findable even while its title is still pending (or after title
    // generation failed), and message-less draft rows (the current unsent
    // chat, ghost rows from /memory or /thinking toggles) stay hidden.
    val messageCounts by chatRepository.observeMessageCountsPerSession()
        .collectAsState(initial = emptyMap())
    val visibleSessions = remember(sessions, messageCounts) {
        sessions.filter { it.pinnedAt != null || (messageCounts[it.id] ?: 0) > 0 }
    }
    val grouped = remember(visibleSessions) { groupSessionsByDate(visibleSessions) }

    // [P2-project-space-fix] 项目名映射：抽屉在项目分组模式下需要它。
    // 一次查全量（项目表很小），失败就当没有项目，绝不因为读库失败让抽屉打不开。
    var projectNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(sessions.size) {
        projectNames = runCatching {
            chatRepository.projectDao?.listActive()?.associate { it.id to it.name }
        }.getOrNull().orEmpty()
    }
    /**
     * 项目分组开关。默认关 —— 没有项目的用户看到的抽屉必须和以前一模一样。
     * 只有存在归属项目且用户在设置里打开时才切换。
     */
    var groupByProject by remember { mutableStateOf(false) }

    var deleteTarget by remember { mutableStateOf<ChatSessionEntity?>(null) }

    // [porcelain-ui] 抽屉的材质判定提到函数作用域，标题 / 双按钮 / 统计条三处
    // 共用。默认主题下这三个块全部不渲染，抽屉还是原来那副样子。
    val palette = LocalChatPalette.current
    val porcelain = LocalPorcelainStyle.current
    val context = LocalContext.current
    val latestUpdate = visibleSessions.maxOfOrNull { it.updatedAt }
    val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }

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
                    // [drawer-search-consolidate] 标题栏右侧：搜索（展开输入框）
                    // + 新建。新建从原来的整行按钮降级成图标 —— 抽屉里
                    // "右上角一个 +" 是最标准的做法，省下的那一行给会话列表。
                    Row(
                        modifier = Modifier.align(Alignment.TopEnd),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PorcelainIconButton(
                            icon = if (searchExpanded) Icons.Default.Close else Icons.Default.Search,
                            label = if (searchExpanded) {
                                stringResource(R.string.action_cancel)
                            } else {
                                stringResource(R.string.drawer_search_action)
                            },
                            onClick = {
                                searchExpanded = !searchExpanded
                                if (!searchExpanded) searchQuery = ""
                            },
                        )
                        PorcelainIconButton(
                            icon = Icons.Default.Add,
                            label = stringResource(R.string.drawer_new_chat),
                            filled = true,
                            onClick = onNewChat,
                        )
                    }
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
                    // [drawer-search-consolidate] 和瓷羽同一套动作，视觉跟随
                    // 默认主题（圆角方块 + 图标），不引入瓷羽的装饰。
                    IconButton(
                        onClick = {
                            searchExpanded = !searchExpanded
                            if (!searchExpanded) searchQuery = ""
                        },
                    ) {
                        Icon(
                            imageVector = if (searchExpanded) Icons.Default.Close else Icons.Default.Search,
                            contentDescription = stringResource(R.string.drawer_search_action),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onNewChat) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(R.string.drawer_new_chat),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }


            // [drawer-search-consolidate] 展开后自动聚焦：用户点放大镜的
            // 意图就是"我要打字"，不该再点一次输入框。
            LaunchedEffect(searchExpanded) {
                if (searchExpanded) {
                    // 等一帧，让输入框先进入组合树再请求焦点。
                    kotlinx.coroutines.delay(50)
                    runCatching { searchFocus.requestFocus() }
                }
            }
            // [drawer-search-consolidate] 输入框只在展开时出现。收起状态下
            // 标题栏那个放大镜就是入口，不再额外占一行。
            if (searchExpanded && porcelain) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .heightIn(min = 48.dp)
                        .clickable { searchFocus.requestFocus() },
                    contentAlignment = Alignment.Center,
                ) {
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = palette.primaryText,
                        ),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.primaryText),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFocus),
                        decorationBox = { innerTextField ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 32.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (palette.isDark) PorcelainColors.nightSearch else PorcelainColors.search)
                                    .border(0.5.dp, palette.inputBorder, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = palette.secondaryText,
                                )
                                Spacer(Modifier.width(8.dp))
                                Box(modifier = Modifier.weight(1f)) {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.drawer_search_hint),
                                            fontSize = 13.sp,
                                            lineHeight = 20.sp,
                                            color = palette.secondaryText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    innerTextField()
                                }
                                if (searchQuery.isNotEmpty()) Spacer(Modifier.width(32.dp))
                            }
                        },
                    )
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { searchQuery = "" },
                            modifier = Modifier.align(Alignment.CenterEnd).size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.action_cancel),
                                modifier = Modifier.size(18.dp),
                                tint = palette.secondaryText,
                            )
                        }
                    }
                }
            } else if (searchExpanded) {
                // Default material retains its original OutlinedTextField.
                androidx.compose.material3.OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.drawer_search_hint),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.action_cancel),
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 4.dp)
                        .focusRequester(searchFocus),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp),
                    shape = RoundedCornerShape(12.dp),
                )
            }

            // [composer-draft-v1] Persistent unsent-draft entry. Click resumes
            // the draft session; long-press discards it. Shown above the
            // session list, even when there are no sessions yet.
            var discardDraft by remember { mutableStateOf(false) }
            draft?.let { d ->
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

            if (searchActive) {
                // [feat-drawer-search] Flat result list, most recently
                // updated first (DAO orders by s.updated_at DESC). Header
                // states the match count so empty results are unambiguous.
                LazyColumn(modifier = Modifier.weight(1f)) {
                    item(key = "search-header") {
                        Text(
                            text = androidx.compose.ui.res.pluralStringResource(
                                R.plurals.drawer_search_result_count,
                                searchResults.size,
                                searchResults.size,
                            ),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 2.dp),
                        )
                    }
                    items(searchResults, key = { it.id }) { session ->
                        val lineage = remember(session.source) {
                            ForkMapper.parseForkSource(session.source)
                        }
                        DrawerSessionRow(
                            session = session,
                            selected = session.id == currentSessionId,
                            onClick = { onSessionClick(session.id) },
                            onLongClick = { deleteTarget = session },
                            isPinned = session.pinnedAt != null,
                            onTogglePin = { onPinSession(session.id) },
                            forkLineage = lineage,
                            onOpenForkParent = onOpenForkParent,
                        )
                    }
                    item { Spacer(modifier = Modifier.height(8.dp)) }
                }
            } else if (visibleSessions.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.no_sessions),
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
                            DrawerSectionHeader(period, group.size)
                        }
                        items(group, key = { it.id }) { session ->
                            val lineage = remember(session.source) {
                                ForkMapper.parseForkSource(session.source)
                            }
                            DrawerSessionRow(
                                session = session,
                                selected = session.id == currentSessionId,
                                onClick = { onSessionClick(session.id) },
                                onLongClick = { deleteTarget = session },
                                isPinned = session.pinnedAt != null,
                                onTogglePin = { onPinSession(session.id) },
                                // [T-message-fork-polish] Branch lineage badge:
                                // forked sessions show a CallSplit chip that
                                // jumps to the SOURCE session's anchor message.
                                forkLineage = lineage,
                                onOpenForkParent = onOpenForkParent,
                                projectName = session.projectId?.let { projectNames[it] },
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
                val totalMessages = visibleSessions.sumOf { messageCounts[it.id] ?: 0 }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = visibleSessions.size.toString(),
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
                if (id == currentSessionId) onNewChat()
            },
        )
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
private fun DrawerSectionHeader(period: DatePeriod, count: Int) {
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
    }
}

/**
 * [drawer-search-consolidate] 标题栏里的方形图标按钮。
 *
 * [filled] = 主操作（新建），用主色实心；否则是次要操作，描边 + 浅底。
 * 尺寸 30dp 是拇指能稳点的下限，外面还留了 6dp 间距。
 */
@Composable
private fun PorcelainIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    filled: Boolean = false,
) {
    val palette = LocalChatPalette.current
    val shape = RoundedCornerShape(9.dp)
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(shape)
            .background(
                if (filled) {
                    MaterialTheme.colorScheme.primary
                } else if (palette.isDark) {
                    PorcelainColors.nightSearch
                } else {
                    PorcelainColors.search
                },
            )
            .then(
                if (filled) {
                    Modifier
                } else {
                    Modifier.border(0.5.dp, palette.inputBorder, shape)
                },
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (filled) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                palette.secondaryText
            },
            modifier = Modifier.size(16.dp),
        )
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
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = session.title ?: stringResource(R.string.chat_menu_new_chat),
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
