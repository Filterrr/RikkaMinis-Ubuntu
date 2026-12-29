package com.openminis.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Context
import com.openminis.app.R
import com.openminis.app.data.repository.MemoryRepository
import com.openminis.app.ui.settings.SettingsSection
import com.openminis.app.ui.settings.SettingsValueRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import com.openminis.app.conversation.TurnScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.openminis.app.ui.components.MinisTextButton
import com.openminis.app.ui.components.MemoryFileEditorContent

/**
 * Bottom sheet showing memory state for the current session.
 *
 * Three modes share the [StandardChatSheet] shell:
 *   - List: the default — Section 1 auto-injected + Section 2 op-log
 *   - Detail.AutoFile: read-only / editable view of GLOBAL.md or a daily log
 *   - Detail.Write: per-entry view of a memory_write op-log row, with
 *                   Edit / Save / Revoke
 *   - Detail.Get:   per-entry view of a memory_get op-log row
 *
 * The sheet header swaps its leading slot to a back-arrow when in any detail
 * mode; the trailing close X always dismisses the entire sheet, mirroring iOS
 * `NavigationStack` push behavior inside `SessionMemoryView`.
 */
@Composable
internal fun ScopedMemorySheet(vm: ChatViewModel, records: List<MemoryToolRecord>) {
    val context = LocalContext.current
    var snapshot by remember(vm) { mutableStateOf<SheetMemory?>(null) }
    LaunchedEffect(vm) {
        val data = vm.memorySheetSnapshot()
        if (data == null) {
            android.widget.Toast.makeText(context, R.string.memory_scope_unavailable, android.widget.Toast.LENGTH_SHORT).show()
            vm.dismissMemorySheet()
        } else snapshot = data
    }
    snapshot?.let { data ->
        androidx.compose.runtime.key(vm, data.scope) {
            SessionMemorySheet(vm, data, records.filter { it.scope == data.scope }, vm::dismissMemorySheet)
        }
    }
}

internal data class SheetMemory(val scope: TurnScope, val items: List<AutoItem>)

@Composable
private fun SessionMemorySheet(
    vm: ChatViewModel,
    snapshot: SheetMemory,
    toolRecords: List<MemoryToolRecord>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    fun mutate(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch { try { work() } finally { busy = false } }
    }
    var mode by remember { mutableStateOf<MemorySheetMode>(MemorySheetMode.List) }
    var autoItems by remember(snapshot) { mutableStateOf(snapshot.items) }

    // Editing state for the active detail screen. Lives at the sheet level so
    // a single Save button in the header can read the latest buffer without
    // threading callbacks through the body composable.
    var isEditing by remember(mode) { mutableStateOf(false) }
    var editedContent by remember(mode) { mutableStateOf("") }
    var savedToastVisible by remember { mutableStateOf(false) }

    // Per-mode dialog state for revoke flow.
    var showRevokeConfirm by remember { mutableStateOf(false) }
    var mutationResult by remember { mutableStateOf<MemoryRepository.EntryMutationResult?>(null) }

    // Auto-dismiss the "Saved" pill after 1.5s (matches iOS).
    LaunchedEffect(savedToastVisible) {
        if (savedToastVisible) {
            delay(1500)
            savedToastVisible = false
        }
    }

    // Reset editing buffer when entering a new detail view.
    LaunchedEffect(mode, isEditing) {
        if (isEditing) {
            editedContent = when (val m = mode) {
                is MemorySheetMode.AutoFile -> m.content
                is MemorySheetMode.Write -> m.record.writtenContent ?: ""
                else -> ""
            }
        }
    }

    val title = when (val m = mode) {
        MemorySheetMode.List -> stringResource(R.string.session_memory_title)
        MemorySheetMode.Lifecycle -> stringResource(R.string.memory_lifecycle_title)
        is MemorySheetMode.AutoFile -> m.name
        is MemorySheetMode.Write -> m.record.title
        is MemorySheetMode.Get -> m.record.title
    }

    StandardChatSheet(
        title = title,
        onDismiss = onDismiss,
        leadingAction = if (mode != MemorySheetMode.List) {
            {
                IconButton(onClick = {
                    if (isEditing) {
                        // Cancel edit, stay on detail.
                        isEditing = false
                    } else {
                        mode = MemorySheetMode.List
                    }
                }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.memory_action_back),
                    )
                }
            }
        } else null,
    ) {
        when (val m = mode) {
            MemorySheetMode.List -> Column {
                MinisTextButton(onClick = { mode = MemorySheetMode.Lifecycle }, enabled = !busy) {
                    Text(stringResource(R.string.memory_lifecycle_title))
                }
                ListBody(
                project = snapshot.scope.projectId != null,
                autoItems = autoItems,
                toolRecords = toolRecords,
                onAutoItemClick = { item ->
                    mode = MemorySheetMode.AutoFile(
                        name = item.fileName,
                        content = item.content,
                        editable = true,
                    )
                },
                onWriteClick = { rec -> mode = MemorySheetMode.Write(rec) },
                onGetClick = { rec -> mode = MemorySheetMode.Get(rec) },
                )
            }
            MemorySheetMode.Lifecycle -> Column(
                modifier = Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()),
            ) { MemoryLifecyclePanel(vm, snapshot) }

            is MemorySheetMode.AutoFile -> Column(modifier = Modifier.fillMaxSize()) {
                DetailToolbar(
                    showEdit = m.editable && !isEditing,
                    showSave = m.editable && isEditing,
                    showRevoke = false,
                    onEdit = { isEditing = true; editedContent = m.content },
                    onSave = {
                        val next = editedContent
                        mutate {
                            val saved = vm.saveMemoryFile(snapshot, m.name, m.content, next)
                            if (!saved) {
                                android.widget.Toast.makeText(context, R.string.reply_expired, android.widget.Toast.LENGTH_SHORT).show()
                                return@mutate
                            }
                            if (m.name == "SOUL.md") com.openminis.app.agent.SoulStore.refreshCache(context)
                            autoItems = autoItems.map { if (it.fileName == m.name) it.copy(content = next) else it }
                            if (mode == m) {
                                mode = m.copy(content = next)
                                isEditing = false
                                savedToastVisible = true
                            }
                        }
                    },
                    onRevoke = {},
                )
                // [P3-shared-editor] Editing mode uses shared monospace
                // editor (same as MemoryFileEditScreen in Settings).
                // Read-only mode keeps MemoryFileViewerBody for its
                // SelectionContainer + verticalScroll behaviour.
                if (isEditing) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        MemoryFileEditorContent(
                            value = editedContent,
                            onValueChange = { editedContent = it },
                            errorMessage = null,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (savedToastVisible) {
                            SavedToast(
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                } else {
                    MemoryFileViewerBody(
                        initialContent = m.content,
                        isEditing = false,
                        editedContent = "",
                        onEditedContentChange = {},
                        showSavedToast = savedToastVisible,
                    )
                }
            }

            is MemorySheetMode.Write -> Column(modifier = Modifier.fillMaxSize()) {
                val canEditOrRevoke = m.record.writtenContent != null
                DetailToolbar(
                    showEdit = canEditOrRevoke && !isEditing,
                    showSave = canEditOrRevoke && isEditing,
                    showRevoke = canEditOrRevoke && !isEditing,
                    onEdit = {
                        isEditing = true
                        editedContent = m.record.writtenContent ?: ""
                    },
                    onSave = {
                        val next = editedContent
                        mutate {
                            val result = vm.changeMemoryRecord(m.record, next)
                            if (mode != m) return@mutate
                            if (result is MemoryRepository.EntryMutationResult.Success) {
                                mode = MemorySheetMode.Write(m.record.edited(next))
                                isEditing = false
                                savedToastVisible = true
                            } else mutationResult = result
                        }
                    },
                    onRevoke = { showRevokeConfirm = true },
                )
                MemoryWriteDetailBody(
                    record = m.record,
                    isEditing = isEditing,
                    editedContent = editedContent,
                    onEditedContentChange = { editedContent = it },
                    showSavedToast = savedToastVisible,
                )
            }

            is MemorySheetMode.Get -> MemoryGetDetailBody(record = m.record)
        }
    }

    if (showRevokeConfirm && mode is MemorySheetMode.Write) {
        val writeMode = mode as MemorySheetMode.Write
        RevokeConfirmDialog(
            onConfirm = {
                showRevokeConfirm = false
                mutate {
                    val result = vm.changeMemoryRecord(writeMode.record)
                    mutationResult = result
                    if (result is MemoryRepository.EntryMutationResult.Success && mode == writeMode) mode = MemorySheetMode.List
                }
            },
            onDismiss = { showRevokeConfirm = false },
        )
    }

    val resultSnapshot = mutationResult
    if (resultSnapshot != null) {
        MutationResultDialog(
            result = resultSnapshot,
            onDismiss = { mutationResult = null },
        )
    }
}

/**
 * Compact toolbar rendered inside the body (above the main content) for
 * detail screens. Sits inside the body slot so it doesn't compete with the
 * sheet's standard header — keeps the header visually identical across all
 * modes (back-arrow / title / close X).
 */
@Composable
private fun DetailToolbar(
    showEdit: Boolean,
    showSave: Boolean,
    showRevoke: Boolean,
    onEdit: () -> Unit,
    onSave: () -> Unit,
    onRevoke: () -> Unit,
) {
    if (!showEdit && !showSave && !showRevoke) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showEdit) {
            IconButton(onClick = onEdit) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = stringResource(R.string.memory_action_edit),
                )
            }
        }
        if (showSave) {
            MinisTextButton(onClick = onSave) {
                Text(stringResource(R.string.memory_action_save))
            }
        }
        if (showRevoke) {
            IconButton(onClick = onRevoke) {
                Icon(
                    Icons.AutoMirrored.Filled.Undo,
                    contentDescription = stringResource(R.string.memory_action_revoke),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun ListBody(
    project: Boolean,
    autoItems: List<AutoItem>,
    toolRecords: List<MemoryToolRecord>,
    onAutoItemClick: (AutoItem) -> Unit,
    onWriteClick: (MemoryToolRecord) -> Unit,
    onGetClick: (MemoryToolRecord) -> Unit,
) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        // ── Section 1: Auto-injected ──
        item {
            SettingsSection(
                header = stringResource(R.string.memory_section_auto_injected),
                footer = stringResource(if (project) R.string.memory_project_footer else R.string.memory_section_auto_injected_footer),
            ) {
                autoItems.forEachIndexed { index, item ->
                    SettingsValueRow(
                        title = item.name,
                        value = item.detail,
                        onClick = { onAutoItemClick(item) },
                        showDivider = index < autoItems.size - 1,
                    )
                }
            }
        }

        // ── Section 2: Tool Activity (only if non-empty) ──
        if (toolRecords.isNotEmpty()) {
            item {
                SettingsSection(
                    header = stringResource(R.string.memory_section_tool_activity),
                    footer = stringResource(R.string.memory_section_tool_activity_footer),
                ) {
                    toolRecords.forEachIndexed { index, record ->
                        MemoryToolRow(
                            record = record,
                            onClick = {
                                if (record.isWrite) onWriteClick(record) else onGetClick(record)
                            },
                            showDivider = index < toolRecords.size - 1,
                        )
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(24.dp)) }
    }

}

/**
 * Row for a single memory tool call. Distinct from [SettingsValueRow] because
 * the body needs three lines: title, op-type pill, and a monospace preview of
 * the keywords / content the tool wrote or read.
 */
@Composable
private fun MemoryToolRow(
    record: MemoryToolRecord,
    onClick: () -> Unit,
    showDivider: Boolean,
) {
    val opLabel = if (record.isWrite) "memory_write" else "memory_get"
    val opColor = MaterialTheme.colorScheme.primary

    Column(modifier = Modifier.clickable(onClick = onClick)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    record.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .background(
                            color = opColor.copy(alpha = 0.15f),
                            shape = RoundedCornerShape(4.dp),
                        )
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        opLabel,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                        color = opColor,
                    )
                }
                if (record.preview.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        record.preview,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp)
                    .height(0.5.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            )
        }
    }
}

/**
 * Record of a memory tool call in the current session.
 */
internal data class MemoryToolRecord(
    val scope: TurnScope,
    val toolId: String?,
    val recordId: String = java.util.UUID.randomUUID().toString(),
    val title: String,
    val isWrite: Boolean,
    val preview: String,
    val output: String,
    val writtenContent: String? = null,
    val keywords: String? = null,
) {
    fun edited(value: String) = copy(writtenContent = value.trim(),
        preview = value.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(100))
}

/**
 * Sheet navigation state. Held by [SessionMemorySheet] so a back arrow in the
 * standard sheet header can pop without unmounting the bottom sheet host.
 */
private sealed class MemorySheetMode {
    data object List : MemorySheetMode()
    data object Lifecycle : MemorySheetMode()
    data class AutoFile(val name: String, val content: String, val editable: Boolean) : MemorySheetMode()
    data class Write(val record: MemoryToolRecord) : MemorySheetMode()
    data class Get(val record: MemoryToolRecord) : MemorySheetMode()
}

internal data class AutoItem(
    val name: String,
    val detail: String,
    /** On-disk filename (e.g. "GLOBAL.md" or "2026-04-26.md") used to load full content. */
    val fileName: String,
    /** Cached full content, snapshot at sheet open — keeps tap responsiveness fast. */
    val content: String,
)

internal fun buildAutoInjectedItems(context: Context, memoryRepository: MemoryRepository): List<AutoItem> {
    val items = mutableListOf<AutoItem>()

    // SOUL.md — persona / identity. Lives in the same memory dir as
    // GLOBAL.md and is auto-injected into the system prompt by
    // SystemPromptBuilder.identitySection(). Surfaced here so the user
    // can see + edit the same file the model sees, mirroring GLOBAL.md.
    val soulContent = memoryRepository.readFile("SOUL.md")
    if (soulContent.isNotBlank()) {
        val lineCount = soulContent.lines().size
        items.add(AutoItem(
            name = "SOUL.md",
            detail = "$lineCount lines (full)",
            fileName = "SOUL.md",
            content = soulContent,
        ))
    } else {
        items.add(AutoItem(
            name = "SOUL.md",
            detail = context.getString(R.string.memory_file_empty),
            fileName = "SOUL.md",
            content = "",
        ))
    }

    // GLOBAL.md
    val globalContent = memoryRepository.loadGlobalMd()
    if (globalContent.isNotBlank()) {
        val lineCount = globalContent.lines().size
        items.add(AutoItem(
            name = "GLOBAL.md",
            detail = "$lineCount lines (full)",
            fileName = "GLOBAL.md",
            content = globalContent,
        ))
    } else {
        items.add(AutoItem(
            name = "GLOBAL.md",
            detail = context.getString(R.string.memory_file_empty),
            fileName = "GLOBAL.md",
            content = "",
        ))
    }

    // Today + yesterday
    val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val today = dateFmt.format(Date())
    val yesterday = dateFmt.format(Date(Date().time - 86400_000L))

    for (dateStr in listOf(today, yesterday)) {
        val fileName = "$dateStr.md"
        val label = if (dateStr == today) context.getString(R.string.time_today) else context.getString(R.string.time_yesterday)
        val content = memoryRepository.readFile(fileName)
        if (content.isNotBlank()) {
            val lineCount = content.lines().size
            val injected = minOf(lineCount, 200)
            val detail = if (lineCount > 200) "$injected/$lineCount lines injected" else "$lineCount lines (full)"
            items.add(AutoItem(
                name = "$label — $fileName",
                detail = detail,
                fileName = fileName,
                content = content,
            ))
        }
    }

    return items
}
