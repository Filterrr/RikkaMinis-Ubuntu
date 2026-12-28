package com.openminis.app.ui.settings

import com.openminis.app.data.repository.HybridRecallPrefs
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Masks
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.DataUsage
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import com.openminis.app.R
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.theme.LocalChatPalette
import com.openminis.app.ui.theme.LocalPorcelainStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onProvidersClick: () -> Unit,
    onModelGroupsClick: () -> Unit,
    onRootfsClick: () -> Unit = {},
    /** [P2-project-space] 项目空间入口。 */
    onProjectsClick: () -> Unit = {},
    /** [P3-workflow] 工作流模板入口。 */
    onWorkflowsClick: () -> Unit = {},
    onEnvVarsClick: () -> Unit = {},
    onSkillsClick: () -> Unit = {},
    // [feat/subagent-roster-routing] P0-A — the editor for the configured
    // sub-agent roster. The roster had storage and CRUD from the start and
    // no way to reach it.
    onSubAgentsClick: () -> Unit = {},
    // [feat/scheduled-agent-ux] Scheduled-task management screen.
    onScheduledTasksClick: () -> Unit = {},
    onTerminalClick: () -> Unit = {},
    onMemoryClick: () -> Unit = {},
    // [T-mcp-integration-android] MCP Integrations page, listed directly below
    // Memory. Default no-op for callers that haven't wired the route yet.
    onMcpClick: () -> Unit = {},
    // [T-soul-md] Soul settings page lives between Skills and Memory in the
    // Agent Runtime section; default no-op for callers that haven't wired
    // the route yet.
    onSoulClick: () -> Unit = {},
    onPermissionsClick: () -> Unit = {},
    onUsageClick: () -> Unit = {},
    // [feat-provider-health] Provider Health panel entry.
    onProviderHealthClick: () -> Unit = {},
    onAppearanceClick: () -> Unit = {},
    onLogsClick: () -> Unit = {},
    onBackupClick: () -> Unit = {},
    // T219-2: Mount External Folders entry. Default no-op for any caller
    // that hasn't wired the route yet.
    onMountedFoldersClick: () -> Unit = {},
    // T235: Shared Folders entry (Shared / Skills / Memory). Default no-op
    // for back-compat with callers wired before T235.
    onSharedFoldersClick: () -> Unit = {},
    // T50: Background & Notifications screen (battery optimisation +
    // OEM autostart guidance). Default no-op so older callers/tests
    // don't need to be retrofitted.
    onBackgroundClick: () -> Unit = {},
    // [OPT-restore-doh] Network settings entry (DoH).
    onNetworkClick: () -> Unit = {},
    // [T-client-spoof] 客户端伪装入口。默认 no-op，跟同区其它入口一致，
    // 老调用方不用改。
    onClientSpoofClick: () -> Unit = {},
    // 关于应用信息与版本更新。
    onAboutClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val porcelain = LocalPorcelainStyle.current
    var localRecall by remember(context) { mutableStateOf(HybridRecallPrefs.enabled(context)) }
    var semanticIntent by remember(context) { mutableStateOf(com.openminis.app.data.SemanticIntentPrefs.enabled(context)) }
    Scaffold(
        topBar = {
            TopAppBar(
                expandedHeight = if (porcelain) 64.dp * LocalDensity.current.fontScale.coerceAtLeast(1f) else 64.dp,
                title = {
                    if (porcelain) {
                        Column {
                            Text(
                                stringResource(R.string.settings_preferences_micro_label),
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 9.sp,
                                letterSpacing = 2.sp,
                                color = LocalChatPalette.current.secondaryText,
                            )
                            Text(
                                stringResource(R.string.settings_title),
                                fontFamily = FontFamily.Serif,
                                fontWeight = FontWeight.Bold,
                                fontSize = 21.sp,
                                color = LocalChatPalette.current.primaryText,
                            )
                        }
                    } else {
                        Text(stringResource(R.string.settings_title))
                    }
                },
                // No back arrow: Settings is a top-level surface reached from
                // the chat-history drawer / bottom nav, so system back gesture
                // and the bottom navigation bar are the natural return paths.
                // Keeping the arrow here would be redundant chrome on modern
                // Android (same reasoning as the RikkaHub-style top bar).
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            // -- LLM Providers --
            SettingsSection(
                title = stringResource(R.string.settings_section_llm_providers),
                footer = stringResource(R.string.settings_section_llm_providers_footer),
            ) {
                SettingsItem(
                    icon = Icons.Outlined.Lock,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.settings_manage_providers),
                    subtitle = stringResource(R.string.settings_manage_providers_subtitle),
                    onClick = onProvidersClick,
                )
                SettingsItem(
                    icon = Icons.Outlined.Settings,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.settings_model_groups),
                    subtitle = stringResource(R.string.settings_model_groups_subtitle),
                    onClick = onModelGroupsClick,
                )
                SettingsItem(
                    icon = Icons.Outlined.BarChart,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.settings_token_usage),
                    subtitle = stringResource(R.string.settings_token_usage_subtitle),
                    onClick = onUsageClick,
                )
                SettingsItem(
                    icon = Icons.Outlined.MonitorHeart,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.provider_health_title),
                    subtitle = stringResource(R.string.provider_health_subtitle),
                    onClick = onProviderHealthClick,
                    showDivider = false,
                )
            }

            // -- Appearance --
            SettingsSection(title = stringResource(R.string.settings_section_appearance)) {
                SettingsItem(
                    icon = Icons.Outlined.Palette,
                    iconColor = Color(0xFF5856D6),
                    title = stringResource(R.string.settings_section_appearance),
                    subtitle = stringResource(R.string.settings_appearance_subtitle),
                    onClick = onAppearanceClick,
                    showDivider = false,
                )
            }

            // -- Agent Runtime --
            SettingsSection(title = stringResource(R.string.settings_section_agent_runtime)) {
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_local_recall_title),
                    subtitle = stringResource(R.string.settings_local_recall_subtitle),
                    checked = localRecall,
                    onCheckedChange = {
                        HybridRecallPrefs.setEnabled(context, it)
                        localRecall = it
                    },
                )
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_semantic_intent_title),
                    subtitle = stringResource(R.string.settings_semantic_intent_subtitle),
                    checked = semanticIntent,
                    onCheckedChange = {
                        com.openminis.app.data.SemanticIntentPrefs.setEnabled(context, it)
                        semanticIntent = it
                    },
                )
                SettingsItem(
                    icon = Icons.Outlined.Extension,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.settings_skills),
                    subtitle = stringResource(R.string.settings_skills_subtitle),
                    onClick = onSkillsClick,
                )
                // [feat/subagent-roster-routing] P0-A — the sub-agent
                // roster editor, right next to Skills (they are the two
                // halves of delegation: the skills are the runtimes, the
                // roster says when to use them).
                SettingsItem(
                    icon = Icons.Outlined.Psychology,
                    iconColor = Color(0xFFAF52DE),
                    title = stringResource(R.string.settings_sub_agents),
                    subtitle = stringResource(R.string.settings_sub_agents_subtitle),
                    onClick = onSubAgentsClick,
                )
                // [feat/scheduled-agent-ux] Scheduled tasks: the visible half
                // of the agent scheduler (list / edit / run now / results).
                SettingsItem(
                    icon = Icons.Outlined.Schedule,
                    iconColor = Color(0xFF34C759),
                    title = stringResource(R.string.scheduled_tasks_title),
                    subtitle = stringResource(R.string.settings_scheduled_tasks_subtitle),
                    onClick = onScheduledTasksClick,
                )
                // [T-soul-md] insertion between Skills and Memory per spec.
                SettingsItem(
                    icon = Icons.Outlined.AutoAwesome,
                    iconColor = Color(0xFFFF9500),
                    title = stringResource(R.string.settings_soul),
                    subtitle = stringResource(R.string.settings_soul_subtitle),
                    onClick = onSoulClick,
                )
                SettingsItem(
                    icon = Icons.Outlined.Psychology,
                    iconColor = Color(0xFF5856D6),
                    title = stringResource(R.string.settings_memory),
                    subtitle = stringResource(R.string.settings_memory_subtitle),
                    onClick = onMemoryClick,
                )
                // [T-mcp-integration-android] MCP Integrations — directly below Memory.
                // [T-android-mcp-icon-distinct] Dashboard (2x2 block grid) instead of
                // Extension so MCP no longer shares the Skills row's puzzle-piece icon —
                // the grid reads as "multiple composed blocks/servers". teal unchanged.
                SettingsItem(
                    icon = Icons.Outlined.Dashboard,
                    iconColor = Color(0xFF30B0C7),
                    title = stringResource(R.string.settings_mcp),
                    subtitle = stringResource(R.string.settings_mcp_subtitle),
                    onClick = onMcpClick,
                )
                SettingsItem(
                    icon = Icons.Outlined.Terminal,
                    iconColor = ChatColors.success,
                    title = stringResource(R.string.settings_env_vars),
                    subtitle = stringResource(R.string.settings_env_vars_subtitle),
                    onClick = onEnvVarsClick,
                    showDivider = false,
                )
                // [D-2] Cross-session concurrency cap — configurable + observable.
                // Lets the user run at the Phase-0 floor (2 slots) for a while,
                // read live occupancy (running/waiting) and evaluate widening to 3.
                ConcurrencySlotSetting()

                // [feat/subagent-master-switch] Whole-subsystem on/off. The
                // one setting that removes the capability instead of just
                // limiting it.
                SubagentEnabledSetting()
                // [feat/subagent-roster-routing] P2-4 — the chat-global cap
                // on concurrent sub-agent runs. It used to be a constant, so
                // a user on a slow device (or paying per token) had no way
                // to stop four delegates from running at once. It can be
                // lowered; it can never be raised past the scheduler's
                // designed ceiling.
                SubagentConcurrencySetting()
                // [feat/subagent-no-spawn-confirm] 派发前要不要人工确认。
                // 默认关：主 agent 派发子 agent 是用户自己要的协作，不该
                // 每次卡一道弹窗；需要逐次把关的人自己打开。
                SubagentSpawnConfirmationSetting()
                // [T-token-budget-warning] 花费提醒的阈值入口。之前只有常量，
                // 用户既看不到也不知道能改。
                TokenBudgetSetting()
                // [feat/desensitize-mode] 脱敏模式：发往模型前把敏感内容换成
                // 占位符，回答回来再还原。默认关，用户主动开启。
                DesensitizeModeSetting()
            }

            // -- Storage --
            SettingsSection(title = stringResource(R.string.settings_section_storage)) {
                // [P2-project-space] 项目放在 Storage 区第一项：它定义的是
                // "工作目录 + 共享上下文"，和下面几行管理的是同一种东西。
                SettingsItem(
                    icon = Icons.Outlined.Folder,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.settings_projects),
                    subtitle = stringResource(R.string.settings_projects_subtitle),
                    onClick = onProjectsClick,
                )
                // [P3-workflow] 工作流紧随项目：都是"组织工作方式"的设置。
                SettingsItem(
                    icon = Icons.Outlined.AccountTree,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.settings_workflows),
                    subtitle = stringResource(R.string.settings_workflows_subtitle),
                    onClick = onWorkflowsClick,
                )
                SettingsItem(
                    icon = Icons.Outlined.Inventory2,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.settings_section_storage),
                    subtitle = stringResource(R.string.settings_storage_subtitle),
                    onClick = onRootfsClick,
                )
                SettingsItem(
                    icon = Icons.Outlined.Folder,
                    iconColor = ChatColors.success,
                    title = stringResource(R.string.settings_shared_folders),
                    subtitle = stringResource(R.string.settings_shared_folders_subtitle),
                    onClick = onSharedFoldersClick,
                )
                SettingsItem(
                    icon = Icons.Outlined.FolderShared,
                    iconColor = Color(0xFFFF9500),
                    title = stringResource(R.string.settings_mount_external_folders),
                    subtitle = stringResource(R.string.settings_mount_external_folders_subtitle),
                    onClick = onMountedFoldersClick,
                )
                // Backup lives under Storage rather than getting its own
                // section: it is a file-in / file-out operation on the same
                // local storage the rows above manage, and a one-item section
                // would just add vertical noise to the settings list.
                SettingsItem(
                    icon = Icons.Outlined.Backup,
                    iconColor = Color(0xFF5AC8FA),
                    title = stringResource(R.string.settings_backup),
                    subtitle = stringResource(R.string.settings_backup_subtitle),
                    onClick = onBackupClick,
                    showDivider = false,
                )
            }

            // -- Permissions --
            SettingsSection(title = stringResource(R.string.settings_section_permissions)) {
                SettingsItem(
                    icon = Icons.Outlined.Shield,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.settings_section_permissions),
                    subtitle = stringResource(R.string.settings_permissions_subtitle),
                    onClick = onPermissionsClick,
                    showDivider = false,
                )
            }

            // -- Background & Notifications (T50) --
            SettingsSection(
                title = stringResource(R.string.bg_section_header),
                footer = stringResource(R.string.bg_section_footer),
            ) {
                SettingsItem(
                    icon = Icons.Outlined.BatteryFull,
                    iconColor = Color(0xFFFF9500),
                    title = stringResource(R.string.bg_section_header),
                    subtitle = stringResource(R.string.bg_section_subtitle),
                    onClick = onBackgroundClick,
                    showDivider = false,
                )
                // [OPT-restore-doh] Network — DoH.
                SettingsItem(
                    icon = Icons.Outlined.NetworkCheck,
                    iconColor = Color(0xFF34C759),
                    title = stringResource(R.string.settings_network_title),
                    subtitle = stringResource(R.string.settings_network_subtitle),
                    onClick = onNetworkClick,
                    showDivider = true,
                )
                // [T-client-spoof] 客户端伪装。放在 Network 旁边而不是 LLM
                // Providers 区：它改的是"这条请求在线上长什么样"，跟 DoH 一样
                // 是传输层的事，跟"用哪个模型"没关系。
                SettingsItem(
                    icon = Icons.Outlined.Masks,
                    iconColor = Color(0xFFFF9500),
                    title = stringResource(R.string.settings_client_spoof_title),
                    subtitle = stringResource(R.string.settings_client_spoof_subtitle),
                    onClick = onClientSpoofClick,
                    showDivider = false,
                )
            }

            // -- Logs --
            SettingsSection(title = stringResource(R.string.settings_section_logs)) {
                SettingsItem(
                    icon = Icons.Outlined.Description,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.settings_section_logs),
                    subtitle = stringResource(R.string.settings_logs_subtitle),
                    onClick = onLogsClick,
                    showDivider = false,
                )
            }

            // -- About --
            SettingsSection(title = stringResource(R.string.about_title)) {
                SettingsItem(
                    icon = Icons.Outlined.Info,
                    iconColor = ChatColors.link,
                    title = stringResource(R.string.about_title),
                    subtitle = stringResource(R.string.about_settings_subtitle),
                    onClick = onAboutClick,
                    showDivider = false,
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

/**
 * A grouped settings section with header and optional footer, matching iOS grouped List sections.
 */
@Composable
private fun SettingsSection(
    title: String,
    footer: String? = null,
    content: @Composable () -> Unit,
) {
    val porcelain = LocalPorcelainStyle.current
    val palette = LocalChatPalette.current
    val cardShape = RoundedCornerShape(if (porcelain) 16.dp else 12.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp),
    ) {
        // Section header
        if (porcelain) {
            PorcelainSettingsSectionHeader(title, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        } else {
            Text(
                text = title.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.5.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        // Section card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .clip(cardShape)
                .background(if (porcelain) palette.secondaryBg else MaterialTheme.colorScheme.surfaceContainerLow)
                .then(
                    if (porcelain) Modifier.border(0.5.dp, palette.inputBorder, cardShape)
                    else Modifier,
                ),
        ) {
            content()
        }

        // Section footer
        if (footer != null) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                lineHeight = 16.sp,
            )
        }
    }
}

/**
 * A single settings row item with colored icon, title, optional subtitle, and chevron.
 * Styled to match iOS settings rows with SF Symbol-like colored circle icons.
 */
@Composable
private fun SettingsItem(
    icon: ImageVector,
    iconColor: Color,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    showDivider: Boolean = true,
) {
    val porcelain = LocalPorcelainStyle.current
    val (tileBackground, tileInk) = porcelainSettingsIconColors(iconColor, LocalChatPalette.current.isDark)
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Porcelain uses a light rounded tile; default keeps the original solid circle.
            Box(
                modifier = Modifier
                    .size(if (porcelain) 29.dp else 30.dp)
                    .background(
                        color = if (porcelain) tileBackground else iconColor,
                        shape = if (porcelain) RoundedCornerShape(9.dp) else CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (porcelain) tileInk else Color.White,
                    modifier = Modifier.size(if (porcelain) 15.dp else 16.dp),
                )
            }

            Spacer(Modifier.width(14.dp))

            // Title + subtitle
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (porcelain) Spacer(Modifier.width(8.dp))

            // Chevron
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(20.dp),
            )
        }

        // Divider between items (inset to match icon alignment)
        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 58.dp, end = 14.dp)
                    .height(0.5.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            )
        }
    }
}

/**
 * [T-token-budget-warning] 一次 run 的 token 用量提醒阈值。
 *
 * 用几档预设而不是自由输入：这是个"大概到多少提醒一下"的粗粒度设置，
 * 输错一个零就会变成"永远不提醒"或"每个任务都弹"。
 */
@Composable
private fun TokenBudgetSetting() {
    val context = LocalContext.current
    var showDialog by remember { mutableStateOf(false) }
    val current = com.openminis.app.data.TokenBudgetPrefs.warnAt(context)

    SettingsItem(
        icon = Icons.Outlined.DataUsage,
        iconColor = Color(0xFF34C759),
        title = stringResource(R.string.settings_token_budget_title),
        subtitle = if (current <= 0) {
            stringResource(R.string.settings_token_budget_off)
        } else {
            stringResource(R.string.settings_token_budget_subtitle, current / 1000)
        },
        onClick = { showDialog = true },
        showDivider = false,
    )

    if (showDialog) {
        val options = listOf(0, 100_000, 200_000, 500_000, 1_000_000)
        var selected by remember { mutableStateOf(current) }
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(R.string.settings_token_budget_title)) },
            text = {
                Column {
                    for (option in options) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selected = option }
                                .padding(vertical = 2.dp),
                        ) {
                            RadioButton(
                                selected = selected == option,
                                onClick = { selected = option },
                            )
                            Text(
                                text = if (option == 0) {
                                    stringResource(R.string.settings_token_budget_off)
                                } else {
                                    stringResource(R.string.settings_token_budget_option, option / 1000)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.settings_token_budget_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    com.openminis.app.data.TokenBudgetPrefs.setWarnAt(context, selected)
                    // 关闭对话框会触发一次重组，current 在 composable 体内
                    // 重新读取，副标题自然更新——不需要额外的刷新信号。
                    showDialog = false
                }) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

/**
 * [feat/subagent-master-switch] The master on/off for the whole sub-agent
 * subsystem.
 *
 * A switch rather than a cap: lowering concurrency to 1 still allows serial
 * delegation, and hiding the roster editor still leaves the tool in the
 * schema. Off removes spawn_agent / join / wait_any / cancel / status /
 * steer / list_agents from the model's tool list and refuses a stale call at
 * dispatch. Runs already in flight finish normally — flipping a setting must
 * not destroy work the user already paid for.
 */
@Composable
private fun SubagentEnabledSetting() {
    val context = LocalContext.current
    var enabled by remember {
        mutableStateOf(com.openminis.app.data.SubagentFeaturePrefs.isEnabled())
    }
    SettingsSwitchRow(
        title = stringResource(R.string.settings_subagent_enabled),
        subtitle = stringResource(
            if (enabled) R.string.settings_subagent_enabled_subtitle
            else R.string.settings_subagent_disabled_subtitle,
        ),
        checked = enabled,
        onCheckedChange = { next ->
            enabled = next
            com.openminis.app.data.SubagentFeaturePrefs.setEnabled(context, next)
        },
        icon = Icons.Outlined.Psychology,
        iconColor = Color(0xFFAF52DE),
        showDivider = true,
    )
}

/**
 * [feat/desensitize-mode] 「脱敏模式」开关。
 *
 * 开启后 [com.openminis.app.data.DesensitizeModeStore.isEnabled] 为真，
 * ProviderExecutionGateway 在请求送进 :modelservice 之前套用
 * SensitiveDataRedactor，回答回来时把占位符还原。默认关。
 */
@Composable
private fun DesensitizeModeSetting() {
    val enabled by com.openminis.app.data.DesensitizeModeStore.enabled.collectAsState()
    SettingsSwitchRow(
        title = stringResource(R.string.settings_desensitize_title),
        subtitle = stringResource(R.string.settings_desensitize_subtitle),
        checked = enabled,
        onCheckedChange = { next ->
            com.openminis.app.data.DesensitizeModeStore.setEnabled(next)
        },
        icon = Icons.Outlined.Lock,
        iconColor = Color(0xFF34C759),
        showDivider = false,
    )
}

/**
 * [feat/subagent-roster-routing] P2-4 — the chat-global cap on concurrent
 * sub-agent runs.
 *
 * The value is read at app start (SubagentConcurrencyPrefs.prime) and sized
 * into the chat's scheduler at init, so a change takes effect on the next
 * process start — the dialog says so, exactly like the cross-session cap
 * next to it.
 */
@Composable
private fun SubagentConcurrencySetting() {
    val context = LocalContext.current
    var showDialog by remember { mutableStateOf(false) }

    SettingsItem(
        icon = Icons.Outlined.Psychology,
        iconColor = Color(0xFFAF52DE),
        title = stringResource(R.string.settings_subagent_max_concurrent),
        subtitle = stringResource(
            R.string.settings_subagent_max_concurrent_subtitle,
            com.openminis.app.data.SubagentConcurrencyPrefs.globalLimit(),
        ),
        onClick = { showDialog = true },
        showDivider = true,
    )

    if (showDialog) {
        var sliderValue by remember {
            mutableStateOf(
                com.openminis.app.data.SubagentConcurrencyPrefs.globalLimit().toFloat(),
            )
        }
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(R.string.settings_subagent_max_concurrent_dialog_title)) },
            text = {
                Column {
                    Text(
                        text = sliderValue.toInt().toString(),
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Slider(
                        value = sliderValue,
                        onValueChange = { sliderValue = it },
                        valueRange = com.openminis.app.data.SubagentConcurrencyPrefs.MIN.toFloat()..
                            com.openminis.app.data.SubagentConcurrencyPrefs.MAX.toFloat(),
                        steps = com.openminis.app.data.SubagentConcurrencyPrefs.MAX -
                            com.openminis.app.data.SubagentConcurrencyPrefs.MIN - 1,
                    )
                    Text(
                        text = stringResource(R.string.settings_max_concurrent_restart_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    com.openminis.app.data.SubagentConcurrencyPrefs.setGlobalLimit(
                        context,
                        sliderValue.toInt(),
                    )
                    showDialog = false
                }) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

/**
 * [feat/subagent-no-spawn-confirm] 派发子 agent 前要不要人工确认。
 *
 * 默认关闭。开着的时候恢复旧行为：每个 spawn 弹一次窗（展示模型、前台/
 * 后台、工具权限），5 分钟不答按拒绝处理，批量派发要逐个答。关着的时候
 * 派发直接过，不弹窗也不发通知。
 *
 * 和上面的「子智能体委派」总开关是两件事：那个关了连工具都从模型里删掉；
 * 这个只决定派发前问不问。
 */
@Composable
private fun SubagentSpawnConfirmationSetting() {
    val context = LocalContext.current
    var enabled by remember {
        mutableStateOf(com.openminis.app.data.SubagentSpawnConfirmationPrefs.isEnabled())
    }
    SettingsSwitchRow(
        title = stringResource(R.string.settings_subagent_confirm_spawn),
        subtitle = stringResource(
            if (enabled) R.string.settings_subagent_confirm_spawn_on_subtitle
            else R.string.settings_subagent_confirm_spawn_off_subtitle,
        ),
        checked = enabled,
        onCheckedChange = { next ->
            enabled = next
            com.openminis.app.data.SubagentSpawnConfirmationPrefs.setEnabled(context, next)
        },
        icon = Icons.Outlined.Shield,
        iconColor = Color(0xFFFF9500),
        showDivider = true,
    )
}

/**
 * [D-2] Cross-session concurrency cap setting: shows the configured cap plus
 * live slot occupancy (running / waiting) and lets the user pick 1–16 slots
 * (effectively uncapped). The cap is read once at app start
 * (ConcurrencyPrefs.prime) and sized into the three coordinated gates, so a
 * change takes effect on the next process start — the dialog surfaces that hint.
 */
@Composable
private fun ConcurrencySlotSetting() {
    val context = LocalContext.current
    var showDialog by remember { mutableStateOf(false) }

    // Poll live occupancy (~1s) so the user can watch running/waiting while
    // multi-session chat is active in another surface.
    val occupancy by produceState(
        initialValue = com.openminis.app.service.SessionConcurrencyManager.occupancy(),
    ) {
        while (true) {
            value = com.openminis.app.service.SessionConcurrencyManager.occupancy()
            kotlinx.coroutines.delay(1000L)
        }
    }

    SettingsItem(
        icon = Icons.Outlined.BarChart,
        iconColor = Color(0xFF5AC8FA),
        title = stringResource(R.string.settings_max_concurrent),
        subtitle = stringResource(
            R.string.settings_max_concurrent_subtitle,
            com.openminis.app.data.ConcurrencyPrefs.maxConcurrentSessions(),
            occupancy.active,
            occupancy.waiting,
        ),
        onClick = { showDialog = true },
        showDivider = false,
    )

    if (showDialog) {
        var sliderValue by remember {
            mutableStateOf(
                com.openminis.app.data.ConcurrencyPrefs.maxConcurrentSessions().toFloat(),
            )
        }
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(R.string.settings_max_concurrent_dialog_title)) },
            text = {
                Column {
                    Text(
                        text = sliderValue.toInt().toString(),
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Slider(
                        value = sliderValue,
                        onValueChange = { sliderValue = it },
                        valueRange = com.openminis.app.data.ConcurrencyPrefs.MIN.toFloat()..
                            com.openminis.app.data.ConcurrencyPrefs.MAX.toFloat(),
                        steps = com.openminis.app.data.ConcurrencyPrefs.MAX -
                            com.openminis.app.data.ConcurrencyPrefs.MIN - 1,
                    )
                    Text(
                        text = stringResource(R.string.settings_max_concurrent_restart_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    com.openminis.app.data.ConcurrencyPrefs.setMaxConcurrentSessions(
                        context,
                        sliderValue.toInt(),
                    )
                    showDialog = false
                }) {
                    Text(stringResource(R.string.common_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

