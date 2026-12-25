package com.openminis.app.ui.project

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.openminis.app.R
import com.openminis.app.data.model.ModelEntry
import com.openminis.app.data.model.ModelGroup
import com.openminis.app.data.model.ProviderConfig
import com.openminis.app.project.ProjectDefaults
import com.openminis.app.ui.components.providerDotColor

/**
 * [P-project-defaults] 新建/编辑项目时选"默认模型"的对话框。
 *
 * 存的是和 `sessions.model_binding` 同格式的 JSON（分组或条目），
 * ChatViewModel.restoreFromBinding 直接认得，不需要第二套格式。
 *
 * 只列**启用中**的 provider 的**可见**条目 —— 隐藏的/停用的模型选进去
 * 也解析不出来，等于给用户一个必坏的默认值。
 */
@Composable
internal fun ProjectModelPickerDialog(
    config: ProviderConfig,
    selected: ProjectDefaults.Binding?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val groups = config.modelGroups
    val enabledInstances = config.instances.filter { it.isEnabled }
    val entriesByInstance = enabledInstances.mapNotNull { instance ->
        val entries = config.modelEntries.filter {
            it.providerInstanceId == instance.id && !it.isHidden
        }
        if (entries.isEmpty()) null else instance to entries
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .padding(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.projects_model_picker_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(8.dp),
                )
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    item(key = "none") {
                        PickRow(
                            title = stringResource(R.string.projects_model_none),
                            subtitle = null,
                            selected = selected == null,
                            dotColor = null,
                            onClick = { onPick(null) },
                        )
                    }
                    if (groups.isNotEmpty()) {
                        item(key = "groups_header") {
                            SectionLabel(stringResource(R.string.projects_model_section_groups))
                        }
                        items(groups, key = { "group_${it.id}" }) { group ->
                            PickRow(
                                title = group.name,
                                subtitle = groupSubtitle(group, config.modelEntries),
                                selected = (selected as? ProjectDefaults.Binding.Group)?.groupId == group.id,
                                dotColor = null,
                                onClick = { onPick(ProjectDefaults.groupBinding(group.id)) },
                            )
                        }
                    }
                    if (entriesByInstance.isNotEmpty()) {
                        item(key = "models_header") {
                            SectionLabel(stringResource(R.string.projects_model_section_models))
                        }
                        entriesByInstance.forEach { (instance, entries) ->
                            item(key = "instance_${instance.id}") {
                                SectionLabel(
                                    instance.label.ifEmpty { instance.providerType.displayName },
                                )
                            }
                            items(entries, key = { "entry_${it.id}" }) { entry ->
                                PickRow(
                                    title = entry.model.displayName,
                                    subtitle = entry.model.id,
                                    selected = (selected as? ProjectDefaults.Binding.Entry)?.entryId == entry.id,
                                    dotColor = providerDotColor(instance.providerType),
                                    onClick = { onPick(ProjectDefaults.entryBinding(entry.id)) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun PickRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    dotColor: androidx.compose.ui.graphics.Color?,
    onClick: () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("project-model-option-$title")
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) palette.primary else palette.onSurfaceVariant.copy(alpha = 0.3f),
            modifier = Modifier.size(20.dp),
        )
        if (dotColor != null) {
            Spacer(Modifier.width(8.dp))
            Box(modifier = Modifier.size(6.dp).background(dotColor, CircleShape))
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.onSurfaceVariant.copy(alpha = 0.6f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun groupSubtitle(group: ModelGroup, entries: List<ModelEntry>): String? {
    val names = group.memberEntryIds.mapNotNull { id ->
        entries.find { it.id == id }?.model?.displayName
    }
    if (names.isEmpty()) return null
    return names.joinToString(" / ")
}
