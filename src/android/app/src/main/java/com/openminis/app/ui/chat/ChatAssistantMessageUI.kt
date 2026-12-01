package com.openminis.app.ui.chat

// [T-android-split-chat] Assistant-message + tool-pill + thinking rendering
// extracted verbatim from ChatScreen.kt: AssistantHeader, AssistantMessageView,
// BoundsTrackedBlock, InlineErrorBanner, ToolStopButton,
// formatToolDetailsForClipboard, ToolCallPill, ThinkingBlock.
// Full import block copied (unused=warnings); externally-called ones internal.

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.automirrored.filled.Article
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AppShortcut
import androidx.compose.material.icons.filled.ArrowCircleUp
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.openminis.app.BuildConfig
import com.openminis.app.R
import com.openminis.app.data.FileMentionIndex
import com.openminis.app.logging.AppLogger
import com.openminis.app.ui.components.MinisAlertDialog
import com.openminis.app.ui.settings.autoExpandThinkingEnabled
import com.openminis.app.ui.settings.KEY_AUTO_EXPAND_THINKING
import com.openminis.app.ui.settings.getAppearancePrefs
import com.openminis.app.ui.components.MinisMenu
import com.openminis.app.ui.components.MinisMenuDivider
import com.openminis.app.ui.util.expandToggleClickable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.ArrowCircleDown
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.openminis.app.offload.OffloadPermissionManager
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import com.openminis.app.data.model.LLMModel
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ModelGroup
import com.openminis.app.data.model.ProviderConfig
import com.openminis.app.data.model.ProviderType
import com.openminis.app.data.model.RoutingStrategy
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.data.repository.ChatRepository
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.ui.browser.BrowserSheet
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.components.DecorativeSpinner
import com.openminis.app.ui.components.rememberDecorativeTick
import com.openminis.app.ui.components.decorativePhase
import androidx.compose.ui.draw.drawWithCache

/**
 * [T-message-actions] Per-message actions surfaced from the assistant header.
 *
 * Why the header and not a long-press on the body: the answer text lives inside
 * a SelectionContainer, and a parent-level `combinedClickable` swallows the
 * long-press-drag that starts a text selection — trading one gesture for
 * another. A tiny "…" button on the header row costs no gesture at all.
 *
 * Every callback is optional so the legacy call sites (and the flat renderer)
 * can keep rendering a bare header by passing null.
 */
internal data class AssistantMessageActions(
    val onCopyAll: () -> Unit = {},
    /** Regenerate this answer (rerun the user turn that produced it). */
    val onRegenerate: (() -> Unit)? = null,
    /** Branch the conversation from this message. */
    val onForkFromHere: (() -> Unit)? = null,
    /** Read this answer aloud through TTS. */
    val onReadAloud: (() -> Unit)? = null,
)

@Composable
internal fun AssistantHeader(actions: AssistantMessageActions? = null) {
    // [T-soul-md] Identity header = locked ✨ sparkle gradient icon +
    // SOUL.md-driven `name`. The emoji-customization field was removed,
    // so we no longer branch on `SoulMetadata.emoji`; the icon stays the
    // canonical sparkle (iOS: sparkles SF Symbol + gradient). Only the
    // `name` field is user-customizable — defaults to the app name
    // ("RikkaMinis", see SoulMetadata.DEFAULT.name) when
    // SOUL.md is missing the field or set to the default value.
    val soulMeta by com.openminis.app.agent.SoulStore.cachedMetadata.collectAsState()
    val displayName = soulMeta.name.ifBlank { com.openminis.app.agent.SoulMetadata.DEFAULT.name }
    var menuOpen by remember { mutableStateOf(false) }
    Box {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            // [T-android-user-assistant-spacing-16] top=10 so the
            // User→Assistant boundary reads ~16dp: user-bubble bottom(4) +
            // LazyColumn spacedBy(2) + this top(10) = 16. The header→body gap
            // inside the turn is unaffected (that's this row's bottom=2).
            .padding(top = 10.dp, bottom = 2.dp),
    ) {
        val sparkleGradient = Brush.linearGradient(
            colors = listOf(SparkleColor1, SparkleColor2),
        )
        // 18.dp, matching the previous Icon exactly: the row height feeds a
        // measured-height estimate in the message list, so the icon stays
        // square and same-sized whichever branch renders.
        com.openminis.app.ui.settings.SoulIconGlyph(
            icon = soulMeta.icon,
            sizeDp = 18.dp,
            emojiSp = 15.sp,
            sparkleTint = sparkleGradient,
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = displayName,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (actions != null) {
            IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier
                    .size(22.dp)
                    .padding(start = 2.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = stringResource(R.string.message_actions_open),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
    if (actions != null) {
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.message_action_copy_all)) },
                onClick = {
                    menuOpen = false
                    actions.onCopyAll()
                },
                leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
            )
            if (actions.onRegenerate != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.message_action_regenerate)) },
                    onClick = {
                        menuOpen = false
                        actions.onRegenerate.invoke()
                    },
                    leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                )
            }
            if (actions.onForkFromHere != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.message_action_fork_from_here)) },
                    onClick = {
                        menuOpen = false
                        actions.onForkFromHere.invoke()
                    },
                    leadingIcon = { Icon(Icons.Default.AccountTree, contentDescription = null) },
                )
            }
            if (actions.onReadAloud != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.message_action_read_aloud)) },
                    onClick = {
                        menuOpen = false
                        actions.onReadAloud.invoke()
                    },
                    leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                )
            }
        }
    }
    }
}

/**
 * Stage D aggregate-path per-tool-call pill actions.
 *
 * [AssistantMessageView] renders a whole assistant message in one item; each
 * inner tool_use is drawn as a single [ToolCallPill] (all tools of one turn
 * collapse into ONE LazyColumn row rather than a separate flat item each).
 * The caller supplies per-block actions ─ stop / detail / rerun-from-here /
 * copy / open-terminal ─ mirroring the flat [FlatChatItem.AssistantToolUse]
 * and [FlatChatItem.AssistantToolRunGroup] branches in ChatScreen.kt, but
 * scoped to the current tool_use block.
 *
 * A `null` return from the provider falls back to the pill's defaults (the
 * legacy call site passes null everywhere → no-op actions, exactly as before
 * this class existed).
 */
internal data class ToolPillActions(
    val onRetry: (() -> Unit)? = null,
    val onStop: (() -> Unit)? = null,
    val onOpenTerminalWithCommand: (String) -> Unit = {},
    val onOpenDetail: (String) -> Unit = {},
    val onRerunFromHere: (() -> Unit)? = null,
    val onCopyDetails: (() -> Unit)? = null,
)

/**
 * [T-fold-consecutive-tools] 折叠态的那一行："执行了 N 个工具"。
 *
 * 失败数单独标出来：折起来之后如果只写"3 个工具"，用户会以为全成功了。
 */
@Composable
private fun FoldedToolRunRow(
    toolCount: Int,
    failedCount: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { onToggle() }
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Icon(
            imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = null,
            tint = ChatColors.tertiaryText,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = stringResource(R.string.fold_tools_summary, toolCount),
            fontSize = 12.sp,
            color = ChatColors.tertiaryText,
        )
        if (failedCount > 0) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.fold_tools_failed, failedCount),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/**
 * [T-android-usage-capsule-time] Token usage for a finished assistant turn,
 * plus the wall-clock time it finished — "ctx:57k in:2 out:408 cache:57k 22:30".
 *
 * Port of iOS `usageCapsule` / `usageSummary` (ChatMessageViews.swift:688,718):
 * same field order, same k-abbreviation, same rule that ctx / cache /
 * +cache appear only when non-zero. The time is the Android-side addition and
 * is appended last, in the same monospaced style, so the line reads as one
 * unit rather than a separate badge.
 *
 * Renders nothing without usage, which also covers a still-streaming turn and
 * any user message.
 */
/**
 * [UI-261025-11] The time under a reply: 24-hour HH:mm today, with the date in
 * front on any other day - the month and day this year, the year too before
 * that (users asked which day a reply in a long chat came from). The date
 * follows [locale]'s order and month names; the time stays 24-hour with
 * Latin digits in every locale (a locale-formatted time could render 12-hour
 * with AM/PM). Both are the device's time zone.
 */
internal fun formatReplyClock(
    epochMs: Long,
    nowMs: Long,
    locale: java.util.Locale,
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
): String {
    val at = java.time.Instant.ofEpochMilli(epochMs).atZone(zone)
    val now = java.time.Instant.ofEpochMilli(nowMs).atZone(zone)
    val time = java.time.format.DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.US).format(at)
    if (at.toLocalDate() == now.toLocalDate()) return time
    val skeleton = if (at.year == now.year) "MMMd" else "yMMMd"
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton)
    return java.time.format.DateTimeFormatter.ofPattern(pattern, locale).format(at) + " " + time
}

@Composable
internal fun AssistantMessageView(
    message: ChatMessage,
    onRetry: (() -> Unit)? = null,
    // Stage D: per-tool_use-block actions for the pill (stop/detail/rerun/
    // copy/open-terminal). Null → legacy no-op pill (all defaults).
    toolPillActions: (AssistantBlock) -> ToolPillActions? = { null },
    // Stage D: "Revert Compact" action for an info block whose toolName is
    // "compact" — mirrors the flat AssistantInfo branch in ChatScreen.kt.
    onRevert: (() -> Unit)? = null,
    // [T-message-actions] Header "…" menu (copy all / regenerate / fork /
    // read aloud). Null keeps the header bare — the legacy flat path relies
    // on that default.
    messageActions: AssistantMessageActions? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
    ) {
        AssistantHeader(messageActions)

        // Render blocks in original order — text, thinking, and tool calls interleaved
        // exactly as they arrived in the stream (each assistant turn may contain multiple
        // text ↔ tool_use transitions, which must be preserved for coherent reading).
        val toolPillBlocks = message.toolBlocks.filter { it.kind == "tool_use" }
        val lastThinkingId = message.toolBlocks.lastOrNull { it.kind == "thinking" }?.id
        // [T-android-thinking-auto-collapse] Mirror the FlatChatItem path's
        // `isLastBlockOverall` so the legacy renderer's ThinkingBlock also
        // flips !isStreaming when a sibling block arrives (id of the last
        // block of ANY kind in the message). See ChatFlatItems builder.
        val lastBlockIdOverall = message.toolBlocks.lastOrNull()?.id
        // Backward compat: if there are no text blocks but message.content is non-empty
        // (e.g. legacy sessions saved before the text-block migration), fall back to
        // rendering message.content after all tool blocks.
        val hasAnyTextBlock = message.toolBlocks.any { it.kind == "text" }
        val lastTextBlockIndex = message.toolBlocks.indexOfLast { it.kind == "text" }
        // [T-fold-consecutive-tools] 折叠判定放在这里，因为实际渲染走的是
        // 聚合路径（AGGREGATE_MESSAGE_ITEMS=true）——扁平路径里那套
        // AssistantToolRunGroup 在当前配置下根本不执行。
        // 开关本身就是 remember 的 key：Compose 的重组不等于 remember 重算，
        // key 不含开关时，改了开关也只会拿到那份缓存的空列表——功能看着像
        // 没生效。读 enabled 同时完成订阅。
        val foldEnabled = ToolFoldSettings.enabled
        val foldGroups = remember(message.id, message.isStreaming, foldEnabled) {
            if (message.isStreaming || !ToolFoldSettings.enabled) {
                emptyList()
            } else {
                val inputs = message.toolBlocks.map { foldInput(it) }
                val withNotes = ToolFoldPlanner.markingNotes(inputs) { idx ->
                    ToolFoldPlanner.isSingleLine(message.toolBlocks[idx].content)
                }
                ToolFoldPlanner.plan(withNotes, enabled = true)
            }
        }
        var foldExpanded by remember(message.id) { mutableStateOf(false) }

        message.toolBlocks.forEachIndexed { index, block ->
            val foldedRun = foldGroups.firstOrNull { index in it.range }
            if (foldedRun != null && index == foldedRun.range.first) {
                FoldedToolRunRow(
                    toolCount = foldedRun.toolCount,
                    failedCount = foldedRun.failedCount,
                    expanded = foldExpanded,
                    onToggle = { foldExpanded = !foldExpanded },
                )
            }
            // 收起时把整段成员（工具 + 夹在中间的 thinking）都跳过。
            if (foldedRun != null && !foldExpanded) return@forEachIndexed

            when (block.kind) {
                "thinking" -> {
                    // T300: same per-message thinking-level gate as the
                    // FlatChatItem path. AssistantMessageView is currently
                    // unreferenced (legacy pre-FlatChatItem code) but the
                    // gate stays here so any future re-introduction
                    // doesn't silently bring back the always-render bug.
                    val effectiveLevel = message.thinkingLevel
                        ?: com.openminis.app.data.model.ThinkingLevel.MEDIUM
                    if (effectiveLevel.isEnabled) {
                        // [T-android-thinking-auto-collapse] Stream signal
                        // requires THIS block to be the trailing block of
                        // any kind, not just the last thinking — see
                        // FlatChatItem path + iOS ThinkingBlockView parity.
                        val isTrailingThinking = block.id == lastBlockIdOverall
                        ThinkingBlock(
                            block,
                            isStreaming = isTrailingThinking && message.isStreaming,
                            isLast = block.id == lastThinkingId,
                        )
                    }
                }
                "info" -> {
                    FallbackInfoBlock(block, onRevert = onRevert)
                }
                "text" -> {
                    if (block.content.isNotEmpty()) {
                        val isLastTextBlock = index == lastTextBlockIndex
                        val streaming = message.isStreaming && isLastTextBlock
                        // T-android-gc-storm-issue17: defensive guard on the legacy
                        // pre-FlatChatItem path too.
                        LargeContentGuard(
                            content = block.content,
                            isStreaming = streaming,
                            stableKey = "legacy-text:${message.id}:${block.id}",
                        ) {
                            StreamingMarkdownText(
                                content = block.content,
                                // Only the trailing text block is "still streaming"; earlier
                                // text blocks (before a tool call) are frozen.
                                isStreaming = streaming,
                                // Stage G: register a stable TextShard so MinisTextKit can
                                // hit-test and select this text (long-press + copy).
                                // `block.id` is the stable pre-stream-rebuild block key —
                                // do NOT use index (streaming inserts shift indices).
                                shardId = TextShardId(
                                    messageId = message.id,
                                    shardId = block.id,
                                ),
                            )
                        }
                    }
                }
                else -> {
                    // tool_use — Stage D aggregate path wires pill actions
                    // (stop/detail/rerun/copy/open-terminal) through
                    // [toolPillActions]; legacy/no-provider retains the
                    // default no-op pill.
                    val actions = toolPillActions(block)
                    if (actions != null) {
                        ToolCallPill(
                            block = block,
                            allToolBlocks = toolPillBlocks,
                            onRetry = actions.onRetry,
                            onStop = actions.onStop,
                            onOpenTerminalWithCommand = actions.onOpenTerminalWithCommand,
                            onOpenDetail = actions.onOpenDetail,
                            onRerunFromHere = actions.onRerunFromHere,
                            onCopyDetails = actions.onCopyDetails,
                        )
                    } else {
                        ToolCallPill(block, allToolBlocks = toolPillBlocks)
                    }
                }
            }
        }

        // Typing indicator when streaming with no content yet (info-only blocks don't count)
        val hasRealBlocks = message.toolBlocks.any { it.kind != "info" }
        if (message.isStreaming && message.content.isEmpty() && !hasRealBlocks) {
            TypingIndicator()
        }

        // Legacy fallback: render message.content when no text blocks exist (old sessions).
        if (!hasAnyTextBlock && message.content.isNotEmpty()) {
            LargeContentGuard(
                content = message.content,
                isStreaming = message.isStreaming,
                stableKey = "legacy-fallback:${message.id}",
            ) {
                StreamingMarkdownText(
                    content = message.content,
                    isStreaming = message.isStreaming,
                    // Stage G: same shard registration for the legacy fallback path
                    // (fixes select/copy on pre-text-block sessions).
                    shardId = TextShardId(
                        messageId = message.id,
                        shardId = "legacy-text",
                    ),
                )
            }
        }

        // Inline error banner (iOS: red exclamation + error text + Retry button)
        // [T-error-no-permanent-scars] Neutral style + collapsible technical
        // details — see InlineErrorBanner.
        if (message.error != null) {
            InlineErrorBanner(error = message.error, errorDetail = message.errorDetail, onRetry = onRetry)
        }

        // [T-android-usage-capsule-time] Last line of the turn, after the error
        // banner: the usage belongs to the run as a whole, including a run that
        // ended badly.
        // Same !isStreaming gate the flat path applies, so both renderers
        // reveal the capsule at the same moment.
        //
        // [T-android-usage-capsule-style] Revealed only while the user has
        // toggled this message on. The tap that sets it lives in the flat
        // renderer, which is the path that actually runs; this legacy view
        // honours the same state so a future revival cannot regress to the
        // always-visible footer.
        AnimatedVisibility(
            visible = !message.isStreaming && revealed,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            UsageCapsule(message.tokenUsage, message.completedAt)
        }
    }
}

/**
 * Wraps a per-message LazyColumn item, registering its bounds (in window
 * coordinates) into [LocalMessageBoundsRegistry] so the selection toolbar
 * can look up which message a selection rect belongs to. The slot key
 * disambiguates multiple items belonging to the same message id (e.g. a
 * message with several text blocks).
 */
@Composable
internal fun BoundsTrackedBlock(
    messageId: String,
    slotKey: String,
    markdown: String,
    content: @Composable () -> Unit,
) {
    val registry = LocalMessageBoundsRegistry.current
    Box(
        modifier = Modifier.onGloballyPositioned { coords ->
            registry?.put(messageId, slotKey, coords.boundsInWindow(), markdown)
        },
    ) {
        content()
    }
    androidx.compose.runtime.DisposableEffect(messageId, slotKey) {
        onDispose { registry?.remove(messageId, slotKey) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun InlineErrorBanner(error: String, errorDetail: String? = null, onRetry: (() -> Unit)? = null) {
    val clipboard = LocalClipboardManager.current
    // [T-error-no-permanent-scars] Neutral presentation: the banner is a quiet
    // notice (warning palette, small text), NOT a red alarm. The raw technical
    // detail (per-model trail, original error codes) is collapsed behind a
    // "Technical details" disclosure and only expanded on tap — it no longer
    // dominates the chat record.
    var showDetail by remember { mutableStateOf(false) }
    val bg = ChatColors.warningBg
    val fg = ChatColors.warningText
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .combinedClickable(
                onClick = {},
                onLongClick = {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(error))
                },
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.Error,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = error,
                color = fg,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (onRetry != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(fg.copy(alpha = 0.15f))
                        .clickable(onClick = onRetry)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        tint = fg,
                        modifier = Modifier.size(10.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.chat_longpress_retry), color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        // [T-error-no-permanent-scars] Technical detail disclosure: collapsed by
        // default so the raw error codes never sit in the chat record; expanded
        // on tap for the user who actually wants to debug. Only present while
        // the failure is in memory (errorDetail is never persisted), so a
        // reloaded session shows just the clean summary line.
        if (!errorDetail.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { showDetail = !showDetail }
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (showDetail) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight,
                    contentDescription = null,
                    tint = fg.copy(alpha = 0.7f),
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = stringResource(R.string.error_tech_detail),
                    color = fg.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            AnimatedVisibility(visible = showDetail) {
                Text(
                    text = errorDetail,
                    color = ChatColors.secondaryText,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = {},
                            onLongClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(errorDetail)) },
                        ),
                )
            }
        }
    }
}

/**
 * T14: per-card stop affordance shown on running/streaming tool blocks.
 * Mirrors iOS `ToolCapsuleView`'s small red square that appears trailing
 * the tool title when `block.toolStatus == .running`. Tapping it routes to
 * the same global `cancelStream()` callback iOS uses for `onStop?()` —
 * iOS also has no per-tool cancellation API; the per-card button is purely
 * an affordance-discoverability win. Resume banner (T13) makes the global
 * cancel UX recoverable.
 *
 * Visual: 14×14 red rounded square (Color 0xFFFF3B30 = iOS systemRed).
 */
@Composable
private fun ToolStopButton(
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.stop_tool)
    // Outer Box keeps the *layout* footprint at 18×18 (unchanged capsule width).
    // The inner clickable Box is 24×24 and overflows the outer bounds equally on
    // all sides (requiredSize ignores the parent's 18dp constraint), enlarging the
    // touch target to 24 while the visual 10×10 red square stays identical.
    Box(
        modifier = modifier.size(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .requiredSize(24.dp)
                .clip(RoundedCornerShape(6.dp))
                .clickable(
                    onClickLabel = label,
                    onClick = onStop,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(ChatColors.error),
            )
        }
    }
}

// ─── Tool Call Capsule (iOS: Capsule(), inline, tool-colored icon + title + duration) ─

/**
 * [T-android-tool-bubble-longpress-menu] Render a tool_use block as a
 * human-readable, paste-back-friendly clipboard string: the tool call
 * (name + id + pretty-printed input JSON) followed by the tool result
 * (char count + status + the result text). Input JSON is pretty-printed
 * when it parses as a JSON object/array; otherwise it's emitted verbatim
 * so a malformed / partial args string still copies usefully.
 */
internal fun formatToolDetailsForClipboard(block: AssistantBlock): String {
    val prettyInput = run {
        val raw = block.toolArgs
        if (raw.isBlank()) return@run "(none)"
        try {
            when (raw.trimStart().firstOrNull()) {
                '{' -> org.json.JSONObject(raw).toString(2)
                '[' -> org.json.JSONArray(raw).toString(2)
                else -> raw
            }
        } catch (_: Exception) {
            raw
        }
    }
    val statusLabel = when (block.toolStatus) {
        ToolBlockStatus.SUCCESS -> "success"
        ToolBlockStatus.FAILED -> "error"
        ToolBlockStatus.TIMEOUT -> "timeout"
        ToolBlockStatus.CANCELLED -> "cancelled"
        // [T-dedup-neutral-status] Copied-out details show the true reason.
        ToolBlockStatus.DEDUPLICATED -> "deduplicated (skipped identical call)"
        ToolBlockStatus.RUNNING, ToolBlockStatus.STREAMING, ToolBlockStatus.PENDING -> "running"
        null -> "unknown"
    }
    val resultText = block.content
    return buildString {
        append("## Tool Call\n")
        append("name: ").append(block.toolName).append('\n')
        append("id: ").append(block.id).append('\n')
        append("input:\n").append(prettyInput).append('\n')
        append('\n')
        append("## Tool Result\n")
        append("(").append(resultText.length).append(" chars, ").append(statusLabel).append(")\n")
        if (resultText.isNotEmpty()) append(resultText)
    }
}
/**
 * [T-android-decorative-anim-perf] One full left-to-right shimmer sweep.
 * Stepping happens on the shared decorative clock (~30 fps); see
 * DecorativeAnimation.kt for why a 2.8 s decorative sweep does not earn the
 * panel's full refresh rate.
 */
private const val SHIMMER_PERIOD_MS = 2800


@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolCallPill(
    block: AssistantBlock,
    allToolBlocks: List<AssistantBlock> = listOf(block),
    onRetry: (() -> Unit)? = null,
    onStop: (() -> Unit)? = null,
    onOpenTerminalWithCommand: (String) -> Unit = {},
    // T261: detail open routes through ChatViewModel so the sheet survives
    // LazyColumn item disposal. Default no-op for the legacy
    // AssistantMessageView call site (currently dead code).
    onOpenDetail: (String) -> Unit = {},
    // [T-android-tool-bubble-longpress-menu] Long-press actions. Null
    // disables the corresponding menu item (e.g. re-run is null while
    // streaming or when there's no preceding user turn to re-run from).
    onRerunFromHere: (() -> Unit)? = null,
    onCopyDetails: (() -> Unit)? = null,
    // [T-in-chat-search] Opens Search in Chat (iOS: the tool capsule menu).
    onSearchInChat: (() -> Unit)? = null,
) {
    // T-android-jank-profile: this log was firing on every ToolCallPill
    // recomposition (every streaming token while a tool call is live),
    // showing up as 1.6% main thread time in profiles. Logs at composable
    // top level multiply with the number of pills × recompose rate. Gate
    // behind BuildConfig.DEBUG so production builds skip the string-build
    // entirely, and the rest of release builds don't pay for it.
    if (com.openminis.app.BuildConfig.DEBUG && false) {
        android.util.Log.d("ToolChain[UI]", "ToolCallPill render: id=${block.id} name=${block.toolName} title=${block.toolTitle} status=${block.toolStatus} contentLen=${block.content.length} argsLen=${block.toolArgs.length}")
    }

    // PENDING shares RUNNING's spinner affordance — tool JSON is received but
    // execution hasn't flipped the block to RUNNING yet (brief gap). TIMEOUT
    // shares FAILED's error styling but the icon mapping distinguishes them.
    val isRunning = block.toolStatus == ToolBlockStatus.RUNNING ||
        block.toolStatus == ToolBlockStatus.STREAMING ||
        block.toolStatus == ToolBlockStatus.PENDING
    val isDone = block.toolStatus == ToolBlockStatus.SUCCESS
    val isFailed = block.toolStatus == ToolBlockStatus.FAILED ||
        block.toolStatus == ToolBlockStatus.TIMEOUT
    // [T-dedup-neutral-status] DEDUPLICATED joins the cancelled bucket: neutral
    // grey styling, NO error color — the drop was intentional, not a failure.
    val isCancelled = block.toolStatus == ToolBlockStatus.CANCELLED ||
        block.toolStatus == ToolBlockStatus.DEDUPLICATED

    val toolAccent = toolAccentColor(block.toolName)
    // [T-android-subagent-control-capsule] A status / steer / cancel / resume
    // call is the model operating on its own sub agents — a tool call like any
    // other, so it renders in this shared capsule rather than a bespoke row.
    //
    // Android's first cut (ported from iOS's) was a centred grey line: it read
    // as a section divider rather than an action, said nothing about WHAT was
    // sent, could not be opened, and its own padding made it taller than the
    // capsules around it. The shared capsule fixes all four at once — the same
    // 36dp metrics as every other tool, a tappable detail sheet, and the sub
    // agent accent (toolAccentColor already maps subagent_task to the violet)
    // so it still reads as agent work.
    val controlSummary = helperControlSummary(block).takeIf {
        com.openminis.app.agent.jobs.HelperRunner.isSubAgentToolName(block.toolName)
    }
    val toolIcon = if (controlSummary != null) Icons.Default.Tune else toolIconFor(block.toolName)

    // Icon color: tool color when running/done, error/cancel colors on failure
    val iconTint = when {
        isFailed -> ToolErrorColor
        isCancelled -> ToolCancelColor
        isDone -> ToolCheckColor
        else -> toolAccent
    }

    // iOS: always shows tool-type icon, only changes color based on status
    val displayIcon = toolIcon

    // Duration text (iOS: "0.4s" format)
    val durationText = if (block.durationMs > 0 && !isRunning) {
        val seconds = block.durationMs / 1000.0
        if (seconds < 10) String.format("%.1fs", seconds)
        else String.format("%.0fs", seconds)
    } else null

    // T125: drop the spinner that used to replace the tool icon while
    // running. iOS only animates a left→right shimmer sweep across the
    // pill background and keeps the typed icon visible — the spinner
    // both fought the icon for attention and looked stylistically off
    // next to the iOS counterpart. The bottom FloatingToolStatusBar
    // still shows a CircularProgressIndicator (that is the running-tool
    // status surface, where a spinner reads correctly).
    // [T-android-decorative-anim-perf] The running shimmer is driven by the
    // shared ~30 fps decorative clock and drawn as a SIBLING layer over the
    // pill (see the overlay after the pill Row below), not as a draw modifier
    // wrapping it. Wrapping meant every tick re-recorded the pill's icon and
    // title text just to slide a translucent band; a sibling layer moves only
    // itself. The clock is held only while the tool is RUNNING.
    val shimmerTick = if (isRunning) rememberDecorativeTick() else null

    // [T-android-tool-bubble-longpress-menu] Long-press menu state, scoped
    // to this pill. The DropdownMenu is anchored to the pill via the Box
    // wrapper below so it opens beneath the tapped bubble.
    var showToolMenu by remember { mutableStateOf(false) }

    // Pill stretches up to the full row width so long titles can ellipsize
    // without pushing the duration out of view. Title takes the remaining
    // space via weight(1f), duration stays fixed-width (softWrap=false).
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).animateContentSize()) {
      Box(modifier = Modifier.weight(1f, fill = false)) {
        Row(
            modifier = Modifier
                // [ui-polish-A] Was a flat grey capsule: every tool rendered
                // the same #F2F2F7 pill and the only identity cue was a 14dp
                // tinted glyph. Measured, 4 of the 8 ToolAccents sit under the
                // 3:1 non-text threshold against white (shell #34C759 = 2.22,
                // fileRead/search #32ADE6 = 2.54, fileEdit #FF9500 = 2.20), so
                // at 14dp the accent frequently did not resolve at all and a
                // run of tool calls read as one undifferentiated grey block.
                // The identity cues now are the icon on a tinted 22dp chip
                // and an explicit status dot at the trailing edge, so success /
                // failure is visible without expanding the detail sheet.
                // (An earlier iteration also ran a 3dp accent rail down the
                // leading edge; dropped as visually noisy next to the chip —
                // the chip's plate already carries the same accent.)
                .background(
                    ChatColors.toolCapsuleBg,
                    RoundedCornerShape(12.dp),
                )
                .border(0.5.dp, ChatColors.toolBorder, RoundedCornerShape(12.dp))
                .clip(RoundedCornerShape(12.dp))
                .then(
                    if (shimmerTranslate != null) {
                        Modifier.drawWithContent {
                            drawContent()
                            val w = size.width
                            val band = w * 0.6f
                            val x = shimmerTranslate.value * w
                            drawRect(
                                brush = Brush.linearGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0f),
                                        Color.White.copy(alpha = 0.18f),
                                        Color.White.copy(alpha = 0f),
                                    ),
                                    start = Offset(x, 0f),
                                    end = Offset(x + band, 0f),
                                ),
                            )
                        }
                    } else Modifier,
                )
                .combinedClickable(
                    onClick = { onOpenDetail(block.id) },
                    onLongClick = if (onRerunFromHere != null || onCopyDetails != null || onSearchInChat != null) {
                        { showToolMenu = true }
                    } else null,
                )
                // Symmetric 12dp: the original v1 pill's padding, restored now
                // that the leading rail (and its asymmetric compensation) is
                // gone — icon chip and trailing dot sit equidistant from the
                // pill's edges again.
                .padding(horizontal = 12.dp)
                .height(36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Status icon — always the typed tool icon. Color shifts to
            // reflect terminal status (success / failed / cancelled); while
            // running it stays in the tool's accent color so the user can
            // still recognize the tool at a glance.
            // [ui-polish-A] Sits on a 22dp tinted chip: the chip's plate
            // gives the icon a contrasting ground, so the glyph stays legible
            // even for the accents that are too light to read on plain white,
            // and the chip is now the pill's ONLY accent carrier after the
            // leading rail was dropped.
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .background(
                        toolAccent.copy(alpha = 0.12f),
                        RoundedCornerShape(6.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    displayIcon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(14.dp),
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            // [T-step-timestamp v2 aa8b1128] Inline HH:mm:ss prefix removed
            // — user found it visually noisy on every tool pill. Start
            // time + elapsed duration now live in the tool detail bottom
            // sheet header instead (ToolDetailSheet, this file ~line
            // 5209). formatStepTimestamp() is still defined further down
            // because the detail sheet calls it.

            // Tool title + streaming dots after title (iOS: Text + bouncing "...").
            // weight(1f) lets the title absorb leftover width, ellipsis trims overflow.
            Row(
                modifier = Modifier.weight(1f, fill = false),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    // [T-android-subagent-control-capsule] Prefer the
                    // operation description for a control call. `tool_title`
                    // names the RUN it acted on, so using it would label a
                    // status check, a steer and a resume on the same sub agent
                    // identically.
                    // [T-in-chat-search] matches painted in place
                    text = com.openminis.app.ui.chat.search.rememberChatSearchHighlighted(controlSummary ?: displayToolTitle(block), com.openminis.app.ui.chat.search.ChatSearchUnits.BODY),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isRunning) {
                    // iOS streaming: "..." bouncing dots after title text
                    StreamingDotsText()
                }
            }

            // Duration badge (iOS: monospaced gray text after title) — fixed width,
            // never compressed by the title. The HH:mm:ss start time is
            // surfaced inside the tool detail bottom sheet's bottom bar
            // instead of here — the inline pill list stays clean.
            if (durationText != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = durationText,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    // [ui-contrast] Was onSurfaceVariant@0.6 — #878D8D on the
                    // toolCapsuleBg pill, 3.02:1, well under the 4.5:1 an 11sp
                    // readout needs. 0.8 measures 4.90 (light) / 6.10 (dark)
                    // on the same backgrounds, from one expression that tracks
                    // both palettes.
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    softWrap = false,
                    maxLines = 1,
                )
            }
            // T168: restore per-tool stop button (reverts T117). Renders only
            // for running/streaming/pending blocks so completed pills stay
            // clean. Routes to the same global cancelStream() — there is no
            // per-tool cancellation API on either platform.
            if (isRunning && onStop != null) {
                Spacer(modifier = Modifier.width(8.dp))
                ToolStopButton(onStop = onStop)
            }

            // [ui-polish-A] Terminal-state dot. Success / failure used to be
            // readable only by opening the detail sheet or by noticing that the
            // 14dp glyph had changed colour — and the success colour is the
            // same green used for shell_execute, so "done" and "is a shell
            // tool" were indistinguishable at a glance. One explicit dot at
            // the trailing edge makes the outcome part of the collapsed row.
            // Running keeps no dot (its affordance is the stop button + the
            // shimmer); cancelled reuses the neutral cancel colour rather than
            // an error red, matching the DEDUPLICATED-CANCELLED bucket.
            if (!isRunning) {
                val statusDotColor: Color? = when {
                    isFailed -> ToolErrorColor
                    isCancelled -> ToolCancelColor
                    isDone -> ToolCheckColor
                    else -> null
                }
                if (statusDotColor != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(statusDotColor, CircleShape),
                    )
                }
            }

            // [ui-polish-A] Trailing inset — the pill's symmetric 12dp padding
            // covers the trailing edge; the spacers here only space between
            // the dot and the elements before it.
        }
        // [T-android-decorative-anim-perf] Shimmer overlay: its own layer, so
        // the per-tick translation invalidates nothing but this band. The outer
        // clip pins the sweep to the pill's capsule; the gradient is built once
        // per size in drawWithCache — the frame path writes one float.
        if (shimmerTick != null) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(CircleShape)
                    .graphicsLayer {
                        val phase = decorativePhase(shimmerTick.value, SHIMMER_PERIOD_MS)
                        // Same -1f..2f sweep, in pill widths, the old tween produced.
                        translationX = (-1f + phase * 3f) * size.width
                    }
                    .drawWithCache {
                        val band = size.width * 0.6f
                        val brush = Brush.linearGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0f),
                                Color.White.copy(alpha = 0.18f),
                                Color.White.copy(alpha = 0f),
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(band, 0f),
                        )
                        onDrawBehind {
                            drawRect(brush = brush, size = androidx.compose.ui.geometry.Size(band, size.height))
                        }
                    },
            )
        }
        // [T-android-tool-bubble-longpress-menu] Long-press menu anchored to
        // the pill. Items mirror the user-bubble menu's style (MinisMenu +
        // DropdownMenuItem + leading icon). Each item no-ops gracefully if
        // its callback is null (re-run is gated while streaming / when no
        // preceding user turn exists).
        // [T-android-tool-menu-minwidth] Minimum width = min(220dp, screen
        // width) — the menu wants to be 220dp wide, but must never exceed the
        // device width on a narrow screen. screenWidthDp is the usable width in
        // dp; cap max to the same value so the widthIn(min,max) range is always
        // valid (min <= max) even on a sub-220dp display.
        val toolMenuWidthDp = minOf(220, LocalConfiguration.current.screenWidthDp).dp
        MinisMenu(
            expanded = showToolMenu,
            onDismissRequest = { showToolMenu = false },
            offset = androidx.compose.ui.unit.DpOffset(0.dp, 6.dp),
            modifier = Modifier.widthIn(max = toolMenuWidthDp),
            minWidth = toolMenuWidthDp,
        ) {
            if (onRerunFromHere != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.tool_longpress_rerun_from_here)) },
                    onClick = { showToolMenu = false; onRerunFromHere() },
                    leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp)) },
                )
            }
            if (onCopyDetails != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.tool_longpress_copy_details)) },
                    onClick = { showToolMenu = false; onCopyDetails() },
                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                )
            }
            if (onSearchInChat != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.chat_search_in_chat)) },
                    onClick = { showToolMenu = false; onSearchInChat() },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                )
            }
        }
      }
        // T251: removed inline Retry affordance next to cancelled/failed pills —
        // the pill's own status icon (yellow on FAILED, gray on CANCELLED) is
        // already the unified failure tip. The button was visually noisy and
        // redundant. ToolCallPill keeps the `onRetry` parameter so upstream
        // callers don't need to change; the lambda just isn't surfaced inline
        // any more. retryLast() / retryFromMessage() remain reachable from
        // other entry points (long-press menu, etc.).
        // iOS: Spacer(minLength: 0) — pill stays content-width, not full-row-width
    }
}

// ─── Tool Run Group (iOS-style collapsible "agent turn" card) ──────────────
// [T-android-tool-run-collapse] One assistant message with >= 2 tool_use
// blocks renders as a single foldable row. [fix/tool-group-auto-collapse] It
// opens while running and STAYS open afterwards - the old "collapses to a
// one-line summary when it finishes" behaviour yanked the card shut while the
// user was reading it. History entries still start collapsed (otherwise long
// chats turn into walls of tool cards); a manual toggle is respected from then
// on.

/**
 * Header-only summary for a collapsed/expanded tool run group.
 *
 * The card is collapsed by default and NEVER auto-expands: the one-line
 * header (spinner + "Running N tools" / "Thinking…" while live) is the
 * always-visible status; the user taps to reveal thinking + tools.
 */
@Composable
internal fun ToolCallRunGroup(
    group: FlatChatItem.AssistantToolRunGroup,
    onRetry: (() -> Unit)? = null,
    onStop: (() -> Unit)? = null,
    onOpenTerminalWithCommand: (String) -> Unit = {},
    onOpenDetail: (String) -> Unit = {},
    onRerunFromHere: (() -> Unit)? = null,
    onCopyDetails: (() -> Unit)? = null,
    // [T-message-fork] Branch the conversation from this assistant turn.
    // Null while streaming — forking mid-turn would copy partial state.
    onFork: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val isRunning = group.isRunning
    // No tools → nothing to render (thinking no longer lives in this card;
    // it's a separate AssistantThinking row upstream).
    if (group.tools.isEmpty()) return
    // [T-message-fork] Long-press menu state for the header branch action.
    var showGroupMenu by remember { mutableStateOf(false) }
    // [fix/tool-group-auto-collapse] 之前初始值写死 false：一个 turn 里出现
    // 第二个工具时，这一组立刻变成一行摘要——用户明明在看工具输出，它自己
    // 收起来了。
    //
    // 现在的规则：
    //  - 正在跑的组**展开**（进度就该看得见）；
    //  - 跑完了**保持原状**，不会自动收；
    //  - 用户手动点过之后（userTouched）不再自动展开，交给用户；
    //  - 翻历史消息（组早已结束）默认还是折叠的，否则长对话会被工具卡片刷屏。
    // [T-fold-consecutive-tools] 满足折叠条件的 run 默认收起（一行摘要），
    // 其余沿用"运行中展开"的规则。
    var expanded by remember(group.messageId) {
        mutableStateOf(if (group.foldedByDefault) false else isRunning)
    }
    var userTouched by remember(group.messageId) { mutableStateOf(false) }
    LaunchedEffect(group.isRunning) {
        if (group.isRunning && !userTouched) expanded = true
    }
    val effectiveExpanded = expanded

    val groupAccent = toolAccentColor("shell_execute")
    val totalDurationText = when {
        group.totalDurationMs > 0 -> {
            val seconds = group.totalDurationMs / 1000.0
            if (seconds < 10) String.format("%.1fs", seconds)
            else String.format("%.0fs", seconds)
        }
        else -> null
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
    ) {
        // Header — always visible; the collapsing unit is the content below.
        // [T-android-run-group-thinking] Two-line header: row 1 = icon +
        // title (tool count / thinking state) + duration + chevron; row 2
        // (completed cards with tools only) = the last tool's title as a
        // one-line summary, so a collapsed run card still says what it
        // ended on. Zero new strings — the tool title is the summary.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(ChatColors.toolCapsuleBg, RoundedCornerShape(14.dp))
                .border(0.5.dp, ChatColors.toolBorder, RoundedCornerShape(14.dp))
                // [T-message-fork] Long-press the header → branch menu. Tap
                // still toggles expansion; detectTapGestures lets both live
                // on the same header without eating each other's events.
                .pointerInput(onFork) {
                    if (onFork == null) return@pointerInput
                    detectTapGestures(
                        onLongPress = { showGroupMenu = true },
                    )
                }
                .clickable {
                    userTouched = true
                    expanded = !expanded
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        color = groupAccent,
                        strokeWidth = 1.5.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                } else {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = groupAccent,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                // With tools the header keeps the familiar tool count; a
                // thinking-only turn reads as "Thinking…" / "Deep Thinking".
                Text(
                    text = when {
                        group.tools.isNotEmpty() && isRunning -> "Running ${group.count} tools"
                        group.tools.isNotEmpty() -> "${group.count} tools"
                        isRunning -> "Thinking…"
                        else -> "Deep Thinking"
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (totalDurationText != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = totalDurationText,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        // [ui-contrast] Was @0.6 (3.02:1 on the group card) —
                        // same fix as the per-pill duration above: 0.8 clears
                        // 4.5:1 in both themes.
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        softWrap = false,
                        maxLines = 1,
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Icon(
                    imageVector = if (effectiveExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (effectiveExpanded) "Collapse tools" else "Expand tools",
                    // [ui-contrast] Was @0.7 — a chevron is a tappable
                    // affordance (the whole header toggles expansion), so it
                    // clears the 3:1 non-text bar with margin at 0.8.
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    modifier = Modifier.size(16.dp),
                )
            }
            // Last-step summary — only on the completed card with tools.
            // 22.dp start pad ≈ icon (14dp) + spacer (8dp): aligns the
            // summary under the row-1 title.
            if (!isRunning && group.tools.isNotEmpty()) {
                val lastTool = group.tools.lastOrNull()
                val summary = if (lastTool != null) lastTool.toolTitle.ifEmpty { lastTool.toolName } else ""
                if (summary.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = summary,
                        fontSize = 11.sp,
                        // [ui-contrast] Was @0.7 — this is a *sentence*
                        // (the last tool's title), not decoration; 0.8 puts it
                        // at 4.90 / 6.10 on the group card.
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 22.dp),
                    )
                }
            }

            // [T-message-fork] Header long-press menu: branch the conversation
            // from this assistant turn into a new session. Mirrors the pill
            // menu style (MinisMenu + DropdownMenuItem + leading icon).
            if (showGroupMenu && onFork != null) {
                MinisMenu(
                    expanded = true,
                    onDismissRequest = { showGroupMenu = false },
                    offset = androidx.compose.ui.unit.DpOffset(0.dp, 6.dp),
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_longpress_fork)) },
                        onClick = { showGroupMenu = false; onFork() },
                        leadingIcon = { Icon(Icons.Default.CallSplit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    )
                }
            }
        }

        // Pill list — only shown when expanded. AnimatedVisibility gives the
        // collapse/expand a smooth height + fade transition.
        AnimatedVisibility(
            visible = effectiveExpanded,
            enter = expandVertically(
                animationSpec = tween(durationMillis = 260),
            ) + fadeIn(animationSpec = tween(durationMillis = 200)),
            exit = shrinkVertically(
                animationSpec = tween(durationMillis = 200),
            ) + fadeOut(animationSpec = tween(durationMillis = 160)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                group.tools.forEach { block ->
                    ToolCallPill(
                        block = block,
                        allToolBlocks = group.tools,
                        onRetry = if (group.isLastCancelled && block.id == group.tools.lastOrNull()?.id) onRetry else null,
                        onStop = onStop,
                        onOpenTerminalWithCommand = onOpenTerminalWithCommand,
                        onOpenDetail = onOpenDetail,
                        onRerunFromHere = onRerunFromHere,
                        onCopyDetails = onCopyDetails,
                    )
                }
            }
        }
    }
}

// iOS-style bouncing dots (3 dots, easeInOut, staggered delay)
// [T-android-split-chat] BouncingDots / StreamingDotsText / TypingIndicator
// moved verbatim to ChatIndicators.kt (same package, now `internal`).

// ─── Thinking Block (iOS: collapsible "Deep Thinking" section, blue tint) ────

/**
 * [T-android-thinking-collapse-latch] Should a thinking block collapse itself
 * now that streaming has ended?
 *
 * Extracted from [ThinkingBlock] so the rule is testable: the composable needs
 * a live composition, but this is the whole user-visible behaviour — "it folds
 * itself away when the model stops thinking, unless you deliberately held it
 * open."
 *
 * @param isStreaming whether THIS block is still the streaming trailing block.
 * @param userIntent the user's last explicit toggle on this block: true =
 *   they expanded it, false = they collapsed it, null = never touched.
 */
internal fun shouldAutoCollapseThinking(isStreaming: Boolean, userIntent: Boolean?): Boolean {
    if (isStreaming) return false
    // An explicit collapse is already collapsed; re-collapsing is a no-op, but
    // returning false keeps the intent explicit. Everything else — untouched,
    // or expanded-while-streaming — folds away at stream end.
    return userIntent != false
}

@Composable
internal fun ThinkingBlock(block: AssistantBlock, isStreaming: Boolean, isLast: Boolean = true) {
    // Per-block expand state, keyed by block.id so the user's manual toggle on
    // an earlier (finished) thinking block survives recomposition while a
    // later block is still streaming. The previous LaunchedEffect snapped
    // every non-last block back to collapsed on each `isLast` flip, which
    // fought the user's tap and produced a flicker that read as "tapping the
    // earlier block shows the streaming block's content."
    // [T-thinking-auto-expand-toggle] The initial auto-expand of a new
    // streaming block is gated on the Appearance setting (default ON =
    // historical behavior). When the user turned it off, a new streaming block
    // starts collapsed; a manual header tap still expands it (recording the
    // user's intent below, so nothing fights them). Read once at mount —
    // mirrors iOS ThinkingBlockView,
    // where the same UserDefaults gate sits at the one-shot auto-expand site.
    val context = LocalContext.current
    val autoExpandThinking = remember { autoExpandThinkingEnabled(context) }
    var expanded by remember(block.id) { mutableStateOf(autoExpandThinking && isLast && isStreaming) }
    // [T-android-thinking-collapse-latch] What the user last chose, or null if
    // they have not touched THIS block. Deliberately tri-state rather than the
    // old `userTouched: Boolean`.
    //
    // The bug that flag caused: the block auto-expands while streaming, the
    // user taps once to collapse it and again to re-open and keep reading —
    // and `userTouched` is now latched true forever, so the stream-end
    // auto-collapse below never fires and the block stays open for the rest of
    // the conversation. Reported as "thinking blocks don't collapse again once
    // you've expanded them".
    //
    // "Never fight the user" is still the rule; the flag simply could not tell
    // WHICH way the user had pushed. A user who collapsed a block means "keep
    // it shut" and auto-collapse must not reopen it (it never would) — but a
    // user who EXPANDED it was asking to read it *while it streamed*, which is
    // the same thing the auto-expand does, and there is nothing to defend once
    // the stream ends. So only an explicit collapse suppresses the auto-
    // collapse; an explicit expand lets it run.
    var userIntent by remember(block.id) { mutableStateOf<Boolean?>(null) }
    // [T-thinking-autoexpand-toggle-longpress] Long-press the header for an
    // "Expand Thinking While Streaming" toggle (port of iOS b556ea8f8).
    var showThinkingMenu by remember { mutableStateOf(false) }
    LaunchedEffect(block.id, isStreaming) {
        // One-shot auto-collapse when streaming for this block ends.
        if (shouldAutoCollapseThinking(isStreaming, userIntent)) expanded = false
    }
    val thinkingBlue = ChatColors.thinking
    val charCount = block.content.length
    val charLabel = when {
        charCount >= 1000 -> "${charCount / 1000}K"
        else -> "$charCount"
    }
    // [T-thinking-render-perf-android] Compose `Text` measures/lays out the
    // ENTIRE string even when only ~300dp is visible, so a 200k-char thinking
    // block froze the UI (and a per-token recomposition re-measured all 200k
    // each tick). Two tiers guard this:
    //  • > HARD_CAP: the inline scroller can't render it at all — show a
    //    "View full content" entry that opens the chunked full-thinking
    //    viewer ([#467] ThinkingFullDialog; it replaced a TextView dialog).
    //  • otherwise: render only the last WINDOW chars (tail) — capping layout
    //    cost to O(WINDOW) regardless of total length.
    val thinkingWindowSize = 8000
    val thinkingHardCap = 100_000
    val overHardCap = charCount > thinkingHardCap
    // [#467] The full-thinking viewer opens only once the block has stopped
    // streaming: while tokens arrive the text keeps changing and chunking it
    // on every one would cost what the tail window saves.
    val canOpenFull = !isStreaming
    var showFullContent by remember(block.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Box {
            DropdownMenu(expanded = showThinkingMenu, onDismissRequest = { showThinkingMenu = false }) {
                val on = autoExpandThinkingEnabled(context)
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.appearance_auto_expand_thinking_title)) },
                    trailingIcon = { if (on) Icon(Icons.Default.Check, contentDescription = null) },
                    onClick = {
                        showThinkingMenu = false
                        getAppearancePrefs(context).edit().putBoolean(KEY_AUTO_EXPAND_THINKING, !on).apply()
                        // Applied to the block that is streaming right now so
                        // the change is visible; a block the user already
                        // opened or closed by hand is left as it is, the rule
                        // the auto-expand / auto-collapse follow. Finished
                        // blocks are untouched.
                        if (isStreaming && isLast && userIntent == null && !overHardCap) expanded = !on
                    },
                )
            }
        }
        // Header row — only the header reacts to taps. Mirrors iOS, where
        // .onTapGesture is on the header HStack, not the whole VStack. With
        // clickable on the outer Column, a release after dragging in the
        // inner scroller registered as a tap and toggled `expanded`.
        // [ISS-017] No ripple on this expand header; see expandToggleClickable.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .expandToggleClickable(onLongClick = { showThinkingMenu = true }) {
                    // [T-android-thinking-collapse-latch] Record the direction,
                    // not merely that a tap happened. `overHardCap` opens the
                    // native viewer instead of toggling, so it expresses no
                    // expand/collapse intent and must not touch this.
                    if (!overHardCap) userIntent = !expanded
                    // [T-thinking-render-perf-android] Over the hard cap the
                    // inline scroller is bypassed entirely; tapping the header
                    // opens the native full-content viewer instead of toggling
                    // the (never-shown) inline expansion.
                    if (overHardCap) showFullContent = true
                    else {
                        userTouched = true
                        expanded = !expanded
                    }
                },
        ) {
            if (isStreaming && block.toolStatus != ToolBlockStatus.SUCCESS) {
                // iOS: ProgressView().controlSize(.mini) while streaming
                // [T-android-decorative-anim-perf] See DecorativeAnimation.kt.
                DecorativeSpinner(
                    color = thinkingBlue,
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.5.dp,
                )
                Spacer(modifier = Modifier.width(6.dp))
            } else {
                Icon(
                    imageVector = Icons.Default.Psychology,
                    contentDescription = null,
                    tint = thinkingBlue,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = stringResource(R.string.chat_deep_thinking),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = thinkingBlue,
            )
            Spacer(modifier = Modifier.weight(1f))
            if (charCount > 0) {
                Text(
                    text = charLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace,
                    color = thinkingBlue.copy(alpha = 0.6f),
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            if (overHardCap) {
                // [T-thinking-render-perf-android] No expand/collapse chevron —
                // the content is too large for the inline Compose scroller.
                // Offer the full-content viewer instead, once streaming ends.
                if (canOpenFull) Text(
                    text = stringResource(R.string.thinking_view_full),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = thinkingBlue,
                )
            } else {
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    tint = thinkingBlue.copy(alpha = 0.5f),
                    modifier = Modifier.size(14.dp),
                )
            }
        }

        // Expanded content. Mirrors iOS ThinkingBlockView (AssistantBlockView.swift:648):
        // an inner scroller capped at 300dp, auto-follow to the bottom while the
        // block is streaming, manual drag at any time, and pause-on-user-scroll
        // so a user reading earlier reasoning isn't yanked back to the tail by
        // the next token.
        AnimatedVisibility(
            visible = expanded && !overHardCap,
            // Smooth height + fade on collapse/expand: without the animation
            // the block's height snaps to zero the instant streaming ends,
            // yanking the viewport (the "content suddenly jumps" feel).
            enter = expandVertically(
                animationSpec = tween(durationMillis = 220),
            ) + fadeIn(animationSpec = tween(durationMillis = 160)),
            exit = shrinkVertically(
                animationSpec = tween(durationMillis = 220),
            ) + fadeOut(animationSpec = tween(durationMillis = 160)),
        ) {
            val scrollState = rememberScrollState()
            // [T-thinking-render-perf-android] Render only the tail window so
            // Compose lays out at most `thinkingWindowSize` chars. `remember`
            // keyed on the length recomputes the substring on each token, but
            // the cost is O(window) not O(total). Snap the cut to the next
            // newline (within 200 chars) so we don't start mid-line.
            val isTruncated = charCount > thinkingWindowSize
            val displayContent = remember(charCount) {
                if (isTruncated) {
                    val full = block.content
                    val start = charCount - thinkingWindowSize
                    val nl = full.indexOf('\n', start)
                    if (nl in start until start + 200) full.substring(nl + 1)
                    else full.substring(start)
                } else {
                    block.content
                }
            }
            // [T-android-thinking-inner-scroll] Pause auto-follow once the user
            // scrolls away from the bottom; resume it when they return. iOS
            // pulls the user back unconditionally — but that fights every
            // touch on Compose's smaller pause-threshold scroller, so we
            // honor the user's drag the way the outer chat list does.
            var userScrolledAway by remember(block.id) { mutableStateOf(false) }
            // [FIX-261025-02] A finger drag only: `isScrollInProgress` is also
            // true during the auto-follow's own scrollTo, which could read as
            // "the user took control" in the frame before the new bottom lands.
            val userDragging by scrollState.interactionSource.collectIsDraggedAsState()
            LaunchedEffect(scrollState, block.id) {
                snapshotFlow {
                    Triple(
                        scrollState.value,
                        scrollState.maxValue,
                        userDragging,
                    )
                }.collect { (v, max, dragging) ->
                    // A nonzero gap from the bottom while the user is actively
                    // dragging counts as "they took control". We don't flip
                    // back until the gap closes — gives them room to scroll
                    // up briefly without ping-ponging.
                    val gap = (max - v).coerceAtLeast(0)
                    when {
                        dragging && gap > 4 -> userScrolledAway = true
                        gap <= 4 -> userScrolledAway = false
                    }
                }
            }
            // Auto-follow: whenever the laid-out content grows, scroll to the
            // new bottom.
            // [FIX-261025-02] This used to watch `block.content.length`, but
            // the effect keeps the `block` it captured at launch (its keys do
            // not change per token) and AssistantBlock is immutable, so the
            // flow emitted once and the scroller stayed at the top once the
            // block hit its 300dp cap (reported as "thinking does not scroll
            // to the latest"). It also scrolled to the PREVIOUS maxValue,
            // before the new text was laid out. `maxValue` changes after
            // layout, so following it fixes both.
            LaunchedEffect(scrollState, block.id, isStreaming) {
                if (!isStreaming) return@LaunchedEffect
                snapshotFlow { scrollState.maxValue }
                    .collect { max ->
                        if (userScrolledAway) return@collect
                        // scrollTo (not animateScrollTo) — animating fights
                        // back-to-back token ticks; iOS uses a 0.15s linear
                        // animation, but Compose's animateScrollTo cancels
                        // any in-flight scroll, so streaming bursts get
                        // jankier than a direct snap.
                        scrollState.scrollTo(max)
                    }
            }
            Column(
                modifier = Modifier
                    .padding(top = 6.dp)
                    // Expanded content keeps the tinted container (moved here
                    // from the outer Column, which is now a plain one-line
                    // header when collapsed — the lightweight form).
                    .background(thinkingBlue.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
                    .border(0.5.dp, thinkingBlue.copy(alpha = 0.15f), RoundedCornerShape(12.dp))
                    .clip(RoundedCornerShape(12.dp))
                    .heightIn(max = 300.dp)
                    .verticalScroll(scrollState),
            ) {
                if (isTruncated) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(
                                R.string.thinking_truncated_hint,
                                displayContent.length / 1000,
                                charCount / 1000,
                            ),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                            // [T-thinking-hint-align] Vertical padding only. The iOS
                            // original insets BOTH the hint and the thinking text by
                            // 12pt; here the text below has no horizontal inset, so a
                            // 12dp one on the hint alone left it indented past the
                            // text's left edge.
                            modifier = Modifier.padding(vertical = 4.dp).weight(1f, fill = false),
                        )
                        // [#467] The cut-off start is otherwise out of reach.
                        if (canOpenFull) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.thinking_show_full),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = thinkingBlue,
                                modifier = Modifier
                                    .clickable { showFullContent = true }
                                    .padding(vertical = 4.dp),
                            )
                        }
                    }
                }
                Text(
                    text = displayContent,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                    lineHeight = 19.sp,
                )
            }
        }

        // [#467] Full-thinking viewer, from the hint row or (over the hard
        // cap) the header. Only reachable once streaming has ended.
        if (showFullContent && canOpenFull) {
            ThinkingFullDialog(
                content = block.content,
                onDismiss = { showFullContent = false },
            )
        }
    }
}

/**
 * [T-thinking-render-perf-android] Full-screen viewer for thinking content
 * that exceeds the inline hard cap. Wraps a native Android [android.widget.TextView]
 * (inside a scroller) — it lays out very large strings far more cheaply than
 * Compose `Text`, and stays selectable.
 */
@Composable
private fun ThinkingFullContentDialog(content: String, onDismiss: () -> Unit) {
    val textColor = MaterialTheme.colorScheme.onSurface
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chat_deep_thinking),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ChatColors.link,
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    MinisTextButton(onClick = onDismiss) {
                        Text(text = stringResource(android.R.string.ok))
                    }
                }
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { ctx ->
                        android.widget.ScrollView(ctx).apply {
                            addView(
                                android.widget.TextView(ctx).apply {
                                    textSize = 13f
                                    setTextColor(textColor.toArgb())
                                    setTextIsSelectable(true)
                                    setPadding(36, 24, 36, 48)
                                    text = content
                                }
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
        }
    }
}
