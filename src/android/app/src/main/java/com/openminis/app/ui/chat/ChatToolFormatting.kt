package com.openminis.app.ui.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.AltRoute
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Inventory
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Web
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.openminis.app.ui.theme.ChatColors
import com.openminis.app.ui.theme.ToolAccents
import com.openminis.app.ui.theme.ToolAccentsDark

// [T-android-split-chat] Pure tool-label / duration / timestamp formatting
// helpers have been moved to ChatFormattingUtils.kt for JVM testability.
// This file retains only the Compose-dependent helpers.

// Helper: tool accent color (single source: ToolAccents / ToolAccentsDark).
//
// [ui-polish-A] Theme-aware. Every call site was already inside a composable,
// so reading ChatColors.isDark here makes all seven of them correct without
// touching a single caller. Light mode previously reused the iOS *system*
// colours verbatim; those are tuned for dark backgrounds and small accents on
// white lost their hue — shell green measured 2.22:1 and fileEdit orange
// 2.20:1 against white, both under the 3:1 non-text threshold, so a 14dp icon
// or a 3dp rail in those colours did not resolve. ToolAccentsDark keeps the
// original iOS values (they were already >=4.5:1 on the dark card).
@Composable
@ReadOnlyComposable
internal fun toolAccentColor(toolName: String): Color {
    // [ui-polish-A] The two accent sets are separate objects, so the branches
    // below select the member from each rather than picking an object first:
    // `if (dark) A else B` would unify to Any and lose every property. Each
    // `if` therefore reads the palette itself.
    val dark = ChatColors.isDark
    return when (toolName) {
        "shell_execute" -> if (dark) ToolAccentsDark.shell else ToolAccents.shell
        "file_read" -> if (dark) ToolAccentsDark.fileRead else ToolAccents.fileRead
        "file_write" -> if (dark) ToolAccentsDark.fileWrite else ToolAccents.fileWrite
        "file_edit" -> if (dark) ToolAccentsDark.fileEdit else ToolAccents.fileEdit
        "browser_use" -> if (dark) ToolAccentsDark.browser else ToolAccents.browser
        "read_image" -> if (dark) ToolAccentsDark.image else ToolAccents.image
        "image_generate" -> if (dark) ToolAccentsDark.image else ToolAccents.image
        // [T-agent-file-tools] / [T-agent-http-tools] reuse the read/search hues
        "file_glob", "grep_search" -> if (dark) ToolAccentsDark.search else ToolAccents.search
        "pdf_extract", "ocr" -> if (dark) ToolAccentsDark.fileRead else ToolAccents.fileRead
        "http_request", "web_fetch" -> if (dark) ToolAccentsDark.browser else ToolAccents.browser
        // [T-agent-data-tools]
        "session_search", "artifact_list", "skill_list", "skill_read",
        "project_list", "project_bind", "model_list", "usage_summary", "workflow_list" ->
            if (dark) ToolAccentsDark.memory else ToolAccents.memory
        "share_text", "read_aloud" -> if (dark) ToolAccentsDark.fallback else ToolAccents.fallback
        "memory_write", "memory_get" ->
            if (dark) ToolAccentsDark.memory else ToolAccents.memory
        "web_search" -> if (dark) ToolAccentsDark.search else ToolAccents.search
        // [T-subagent-ui] Sub-agent runs get a distinct violet accent so they
        // read as "another agent", not another tool. Orchestration tools share
        // the family accent. Both halves of the pair clear 3:1 on their own
        // background, so they stay literal rather than going through the table.
        "spawn_agent", "join_subagents", "wait_any" ->
            if (dark) Color(0xFF7C5CFF) else Color(0xFF6D4AE0)
        "cancel_subagents" ->
            if (dark) Color(0xFFE5484D) else Color(0xFFC4202B)
        else -> if (dark) ToolAccentsDark.fallback else ToolAccents.fallback
    }
}

// Helper: tool icon (iOS: distinct SF Symbols per tool type)
internal fun toolIconFor(toolName: String) = when (toolName) {
    "shell_execute" -> Icons.Default.Terminal
    "file_read" -> Icons.Default.Description         // iOS: doc.text
    "file_write" -> Icons.AutoMirrored.Filled.NoteAdd   // iOS: doc.text.fill (filled variant)
    "file_edit" -> Icons.Default.EditNote             // iOS: square.and.pencil
    "browser_use" -> Icons.Default.Language            // iOS: globe
    "read_image" -> Icons.Default.Image                // iOS: photo
    "image_generate" -> Icons.Default.Image            // generated image preview
    "file_glob" -> Icons.Default.Folder
    "grep_search" -> Icons.Default.Search
    "pdf_extract" -> Icons.Default.PictureAsPdf
    "ocr" -> Icons.Default.TextFields
    "http_request" -> Icons.Default.Web
    "web_fetch" -> Icons.Default.Public
    "session_search" -> Icons.Default.History
    "artifact_list" -> Icons.Default.Inventory
    "skill_list", "skill_read" -> Icons.Default.Extension
    "project_list", "project_bind" -> Icons.Default.AccountTree
    "model_list" -> Icons.Default.Hub
    "usage_summary" -> Icons.Default.DataUsage
    "workflow_list" -> Icons.Default.AltRoute
    "share_text" -> Icons.Default.Share
    "read_aloud" -> Icons.Default.VolumeUp
    "memory_write", "memory_get" -> Icons.Default.Psychology // iOS: brain.head.profile
    "web_search" -> Icons.Default.Search               // iOS: magnifyingglass
    "spawn_agent", "join_subagents", "wait_any" -> Icons.Default.Radar  // [T-subagent-ui] / [T-subagent-orchestration]
    "cancel_subagents" -> Icons.Default.Error
    else -> Icons.Default.Build
}