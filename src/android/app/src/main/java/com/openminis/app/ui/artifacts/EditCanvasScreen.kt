package com.openminis.app.ui.artifacts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openminis.app.R

/**
 * [P4-edit-canvas] 文本编辑画布。
 *
 * 三条设计取舍：
 *  1. **二进制/超 512KB 直接拒绝编辑**，只给预览。给一个能打开再覆盖原文件的
 *     空编辑器是最坏的选择。
 *  2. 草稿与正式文件分离：改到一半退出不会写盘，`base_sha256` 保证不会
 *     拿旧底稿盖掉别人刚写的内容。
 *  3. 保存按钮只在 dirty 时可用 —— 但"没有改动"也给明确提示，不是静默无事。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditCanvasScreen(
    viewModel: EditCanvasViewModel,
    onBack: () -> Unit,
    /**
     * [P4-edit-canvas-fix] 用户要对选中的这段文字做局部改写。
     *
     * 为什么把模型调用留给上层：这个 Screen 不该持有 provider 装配（那套
     * 在 ChatViewModel 里）。它只负责把"选中了什么"交出去，结果回到
     * `viewModel.proposeReplacement(...)`。
     */
    onRequestRewrite: (String) -> Unit = {},
) {
    val state by viewModel.state.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = state.artifact?.displayName ?: stringResource(R.string.artifacts_edit_title),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        state.artifact?.let {
                            Text(
                                text = it.relPath,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.common_back),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { viewModel.save() },
                        enabled = state.dirty && !state.saving,
                    ) {
                        Icon(Icons.Default.Save, contentDescription = stringResource(R.string.common_save))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                state.binary -> Message(
                    text = stringResource(R.string.artifacts_edit_binary),
                    modifier = Modifier.align(Alignment.Center),
                )
                state.artifact == null -> Message(
                    text = state.error ?: stringResource(R.string.artifacts_edit_unavailable),
                    modifier = Modifier.align(Alignment.Center),
                    isError = true,
                )
                else -> Column(modifier = Modifier.fillMaxSize()) {
                    (state.message ?: state.error)?.let { notice ->
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.error != null) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    // [P4-edit-canvas-fix] 用 TextFieldValue 才能拿到选区；
                    // 选区非空时"局部改写"才可用。
                    // 显式 .value，不用 by 委托：那要 getValue/setValue 的 import，
                    // 少一个就是编译错误（CI 抓过两次了）。
                    val fieldState = androidx.compose.runtime.remember(state.artifact?.id) {
                        androidx.compose.runtime.mutableStateOf(
                            androidx.compose.ui.text.input.TextFieldValue(state.text),
                        )
                    }
                    // 外部改正文（应用候选 / 重新加载）时同步回来。
                    androidx.compose.runtime.LaunchedEffect(state.text) {
                        if (fieldState.value.text != state.text) {
                            fieldState.value = androidx.compose.ui.text.input.TextFieldValue(state.text)
                        }
                    }
                    // [P4-edit-canvas-fix] 候选预览：模型改了什么，先看再接受。
                    state.proposal?.let { proposal ->
                        androidx.compose.material3.Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = stringResource(
                                        R.string.artifacts_edit_proposal_header,
                                        proposal.instruction,
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                Text(
                                    text = stringResource(R.string.artifacts_edit_proposal_before),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                Text(
                                    text = state.text.substring(
                                        proposal.range.first,
                                        proposal.range.last + 1,
                                    ),
                                    style = MaterialTheme.typography.bodySmall
                                        .copy(fontFamily = FontFamily.Monospace),
                                )
                                Text(
                                    text = stringResource(R.string.artifacts_edit_proposal_after),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = proposal.replacement,
                                    style = MaterialTheme.typography.bodySmall
                                        .copy(fontFamily = FontFamily.Monospace),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    androidx.compose.material3.TextButton(
                                        onClick = { viewModel.dismissProposal() },
                                    ) { Text(stringResource(R.string.common_cancel)) }
                                    androidx.compose.material3.TextButton(
                                        onClick = { viewModel.acceptProposal() },
                                    ) {
                                        Text(stringResource(R.string.artifacts_edit_proposal_accept))
                                    }
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = fieldState.value,
                        onValueChange = { v ->
                            fieldState.value = v
                            viewModel.updateText(v.text)
                            viewModel.updateSelection(v.selection.start, v.selection.end)
                        },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        label = { Text(stringResource(R.string.artifacts_edit_label)) },
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (state.dirty) {
                                stringResource(R.string.artifacts_edit_dirty)
                            } else {
                                stringResource(R.string.artifacts_edit_clean)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        // [P4-edit-canvas-fix] 选中一段就能请模型改这一段。
                        // state 是委托属性，`state.selection` 不能被智能转换成
                        // 非空 —— 先取局部 val（CI 抓到的就是这条）。
                        val selection = state.selection
                        if (selection != null && state.proposal == null) {
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    // 交给上层去调模型；这里只把"要改哪一段"
                                    // 传出去，VM 不碰 provider（保持可测）。
                                    onRequestRewrite(
                                        state.text.substring(selection.first, selection.last + 1),
                                    )
                                },
                            ) {
                                Text(stringResource(R.string.artifacts_edit_rewrite_selection))
                            }
                        }
                        Button(
                            onClick = { viewModel.save() },
                            enabled = state.dirty && !state.saving,
                        ) {
                            if (state.saving) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Save, contentDescription = null)
                                androidx.compose.foundation.layout.Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.common_save))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String, modifier: Modifier = Modifier, isError: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = modifier.padding(32.dp),
    )
}