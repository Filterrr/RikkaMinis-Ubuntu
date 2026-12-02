package com.openminis.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.openminis.app.R
import com.openminis.app.data.model.ModelGroup
import com.openminis.app.data.model.SubAgentDefinition
import com.openminis.app.data.model.SubAgentLimits
import com.openminis.app.data.model.SubAgentRoster
import com.openminis.app.data.model.ThinkingLevel
import com.openminis.app.tools.SubagentRoleDiagnostics

/**
 * [feat/subagent-roster-routing] P0-A — the editor for the CONFIGURED
 * sub-agent roster.
 *
 * The roster had a complete data model, storage, CRUD and backup merge from
 * the start — and NO WAY TO EDIT IT. `SubAgentRoster.resolve` had zero call
 * sites and the `subagent_task` tool was never registered, so the roster was
 * a data structure no user could reach and no runtime consumed.
 *
 * This screen is the missing half: it makes the roster reachable, and the
 * runtime (SubagentDelegation) makes it meaningful.
 *
 * The three fields map to the three questions a delegation needs answered:
 *  - NAME: what the parent emits to pick this agent (the wire identifier;
 *    deliberately not localized);
 *  - DESCRIPTION: WHEN to delegate here (the only free text that reaches
 *    the parent's context, so it is bounded);
 *  - INSTRUCTIONS: WHAT this agent must do (child-session only, so it can
 *    be longer).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubAgentManagementScreen(
    definitions: List<SubAgentDefinition>,
    onUpsert: (SubAgentDefinition) -> Unit,
    onDelete: (String) -> Unit,
    onBack: () -> Unit,
    /**
     * [feat/subagent-roster-routing] The model groups the user can pin
     * this agent to.
     *
     * The roster entry's `modelGroupId` existed in the data model from the
     * start and was never reachable — and, until this branch, never read
     * by the runtime either. It is now both settable AND enforced.
     */
    modelGroups: List<ModelGroup> = emptyList(),
    /**
     * The reasoning levels the user can pin. Same story as the group: a
     * stored-but-unreachable field, now settable and honoured.
     */
    thinkingLevels: List<ThinkingLevel> = ThinkingLevel.entries,
    /**
     * [batch3-role-diagnostics] Installed sub-agent skill names, looked up
     * lazily on "Test this role" (the settings route runs outside a chat,
     * so there is no session-bound roster to pass). Empty = the preview
     * cannot tell an installed skill from a custom role and says so.
     */
    availableSkillNames: () -> Set<String> = { emptySet() },
) {
    var editing by remember { mutableStateOf<SubAgentDefinition?>(null) }
    var creating by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                text = stringResource(R.string.sub_agent_roster_header),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        item {
            Text(
                text = stringResource(R.string.sub_agent_roster_explainer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        items(definitions, key = { it.id }) { def ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = def.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = def.description.ifBlank {
                                    stringResource(R.string.sub_agent_roster_no_description)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                // [T-subagent-description-editable] An empty
                                // description is not a cosmetic gap: it is a
                                // delegate the parent can never justify
                                // picking, and the row still eats one of the
                                // ten roster slots. Same wording as before,
                                // now in the error colour so it reads as
                                // "fix this" instead of as a subtitle.
                                color = if (def.description.isBlank()) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        IconButton(onClick = { editing = def }) {
                            Icon(Icons.Outlined.Edit, contentDescription = stringResource(R.string.common_edit))
                        }
                        if (def.id != SubAgentDefinition.BUILT_IN_ID) {
                            IconButton(onClick = { onDelete(def.id) }) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = stringResource(R.string.common_delete),
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Button(
                onClick = { creating = true },
                enabled = definitions.size < SubAgentLimits.MAX_COUNT,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null)
                Text(
                    text = stringResource(R.string.sub_agent_roster_add),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }

        if (definitions.size >= SubAgentLimits.MAX_COUNT) {
            item {
                Text(
                    text = stringResource(R.string.sub_agent_roster_limit, SubAgentLimits.MAX_COUNT),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (creating || editing != null) {
        SubAgentEditorDialog(
            initial = editing,
            definitions = definitions,
            modelGroups = modelGroups,
            availableSkillNames = availableSkillNames,
            thinkingLevels = thinkingLevels,
            onDismiss = { creating = false; editing = null },
            onSave = { def ->
                onUpsert(def)
                creating = false
                editing = null
            },
        )
    }
}

/**
 * The add/edit dialog. Validates the name and description against the same
 * [SubAgentLimits] the storage and the prompt injection use, so the editor
 * cannot create a definition the runtime would later clamp.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SubAgentEditorDialog(
    initial: SubAgentDefinition?,
    definitions: List<SubAgentDefinition>,
    modelGroups: List<ModelGroup>,
    thinkingLevels: List<ThinkingLevel>,
    availableSkillNames: () -> Set<String>,
    onDismiss: () -> Unit,
    onSave: (SubAgentDefinition) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var description by remember { mutableStateOf(initial?.description.orEmpty()) }
    var instructions by remember { mutableStateOf(initial?.instructions.orEmpty()) }
    var modelGroupId by remember { mutableStateOf(initial?.modelGroupId) }
    var thinkingLevel by remember { mutableStateOf(initial?.thinkingLevelOverride) }
    var groupExpanded by remember { mutableStateOf(false) }
    var thinkingExpanded by remember { mutableStateOf(false) }
    // [batch3-role-diagnostics] Pre-spawn explanation of what this role
    // actually resolves to (runtime, instructions source, group, thinking).
    var showDiagnostics by remember { mutableStateOf(false) }

    // [T-subagent-description-editable] The built-in agent's name and
    // description are canonical English constants: the name IS the
    // `subagent_task.agent` enum value the model has to emit, and the
    // description IS the roster line it reads. [SubAgentRoster.normalize]
    // restores both on every load, so letting the user edit them produced a
    // save that looked successful and silently reverted. Lock the two fields
    // instead of pretending they are writable — instructions, model group
    // and thinking level stay editable, which is everything that actually
    // varies per user.
    val locked = initial?.isBuiltIn == true

    // [T-subagent-description-editable] `locked` short-circuits the name rules
    // as well as the fields: the built-in's name is "General Sub Agent", which
    // deliberately contains a space and would fail [name-invalid] — leaving
    // Save disabled forever on a row the user can legitimately edit (its
    // instructions, model group and thinking level).
    val nameError = if (locked) {
        null
    } else {
        when {
            name.isBlank() -> stringResource(R.string.sub_agent_roster_name_required)
            !name.matches(Regex("^[A-Za-z][A-Za-z0-9_-]*$")) ->
                stringResource(R.string.sub_agent_roster_name_invalid)
            // [batch2] Duplicate names used to save "successfully" and then
            // vanish: SubAgentRoster.normalize silently drops the later
            // entry. Refuse at the editor, same rule as minis-config's
            // SubAgentsCollection.add, sharing nameKey folding.
            SubAgentRoster.nameConflict(name, definitions, excludingId = initial?.id) ->
                stringResource(R.string.sub_agent_roster_name_duplicate)
            else -> null
        }
    }
    // [T-subagent-description-editable] `SubAgentsCollection.add` already
    // refused an empty description ("it is what the assistant reads to decide
    // when to use this sub agent"), so `minis-config add` and this dialog
    // disagreed about what a valid record is. Align on the stricter rule: the
    // description is the only field the parent model sees, and an empty one
    // makes the entry unreachable by construction.
    val descriptionError = if (description.isBlank()) {
        stringResource(R.string.sub_agent_roster_description_required)
    } else {
        null
    }
    val canSave = nameError == null && name.isNotBlank() && (locked || descriptionError == null)

    // [T-subagent-description-editable] Typed explicitly: `supportingText`
    // takes a `@Composable (() -> Unit)?`, and a bare `when` returning
    // nested lambdas has no annotation for the compiler to infer one from.
    val nameSupport: (@Composable () -> Unit)? = when {
        locked -> ({ Text(stringResource(R.string.sub_agent_roster_builtin_locked)) })
        nameError != null -> ({ Text(nameError) })
        else -> null
    }
    val descriptionSupport: @Composable () -> Unit = {
        Text(
            when {
                locked -> stringResource(R.string.sub_agent_roster_builtin_locked)
                descriptionError != null -> descriptionError
                else -> stringResource(R.string.sub_agent_roster_description_count, description.length)
            },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (initial == null) R.string.sub_agent_roster_add
                    else R.string.sub_agent_roster_edit,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= SubAgentLimits.NAME_MAX_LENGTH) name = it },
                    label = { Text(stringResource(R.string.sub_agent_roster_name)) },
                    singleLine = true,
                    readOnly = locked,
                    isError = !locked && nameError != null,
                    supportingText = nameSupport,
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = {
                        if (it.length <= SubAgentLimits.DESCRIPTION_MAX_LENGTH) description = it
                    },
                    label = { Text(stringResource(R.string.sub_agent_roster_description)) },
                    readOnly = locked,
                    isError = !locked && descriptionError != null,
                    supportingText = descriptionSupport,
                )
                OutlinedTextField(
                    value = instructions,
                    onValueChange = {
                        if (it.length <= SubAgentLimits.INSTRUCTIONS_MAX_LENGTH) instructions = it
                    },
                    label = { Text(stringResource(R.string.sub_agent_roster_instructions)) },
                    minLines = 3,
                )
                // [feat/subagent-roster-routing] The model group and the
                // reasoning level. Both were stored in the data model and
                // unreachable from the UI — and unread by the runtime.
                // [batch2] ALWAYS render the group control. Hiding it when
                // modelGroups was empty made a dangling modelGroupId (group
                // deleted elsewhere) invisible AND unfixable — the row kept
                // routing to a dead group with no way to clear it.
                run {
                    val selectedGroup = modelGroups.firstOrNull { it.id == modelGroupId }
                    // null id → Auto; known id → its name; unknown id → the
                    // group is GONE (removeGroup does not clean subagent
                    // references). Show that honestly instead of pretending
                    // it is Auto while the runtime still resolves the dead id.
                    val groupMissing = modelGroupId != null && selectedGroup == null
                    ExposedDropdownMenuBox(
                        expanded = groupExpanded,
                        onExpandedChange = { groupExpanded = it },
                    ) {
                        OutlinedTextField(
                            value = when {
                                groupMissing -> stringResource(R.string.sub_agent_roster_group_missing)
                                else -> selectedGroup?.name
                                    ?: stringResource(R.string.sub_agent_roster_any_model)
                            },
                            onValueChange = {},
                            readOnly = true,
                            isError = groupMissing,
                            label = { Text(stringResource(R.string.sub_agent_roster_model_group)) },
                            trailingIcon = {
                                ExposedDropdownMenuDefaults.TrailingIcon(expanded = groupExpanded)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(),
                        )
                        ExposedDropdownMenu(
                            expanded = groupExpanded,
                            onDismissRequest = { groupExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.sub_agent_roster_any_model)) },
                                onClick = {
                                    modelGroupId = null
                                    groupExpanded = false
                                },
                            )
                            modelGroups.forEach { group ->
                                DropdownMenuItem(
                                    text = { Text(group.name) },
                                    onClick = {
                                        modelGroupId = group.id
                                        groupExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }
                if (thinkingLevels.isNotEmpty()) {
                    ExposedDropdownMenuBox(
                        expanded = thinkingExpanded,
                        onExpandedChange = { thinkingExpanded = it },
                    ) {
                        OutlinedTextField(
                            value = thinkingLevel?.displayName
                                ?: stringResource(R.string.sub_agent_roster_inherit_thinking),
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(stringResource(R.string.sub_agent_roster_thinking)) },
                            trailingIcon = {
                                ExposedDropdownMenuDefaults.TrailingIcon(expanded = thinkingExpanded)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .menuAnchor(),
                        )
                        ExposedDropdownMenu(
                            expanded = thinkingExpanded,
                            onDismissRequest = { thinkingExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.sub_agent_roster_inherit_thinking)) },
                                onClick = {
                                    thinkingLevel = null
                                    thinkingExpanded = false
                                },
                            )
                            thinkingLevels.forEach { level ->
                                DropdownMenuItem(
                                    text = { Text(level.displayName) },
                                    onClick = {
                                        thinkingLevel = level
                                        thinkingExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }
                // [batch3-role-diagnostics] The roster is a multi-layer
                // composition; this preview states what will ACTUALLY run
                // before the model commits to a delegation.
                TextButton(onClick = { showDiagnostics = true }) {
                    Text(stringResource(R.string.sub_agent_roster_test_role))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val base = initial ?: SubAgentDefinition(
                        name = name.trim(),
                        description = description.trim(),
                    )
                    onSave(
                        base.copy(
                            name = name.trim(),
                            description = description.trim(),
                            instructions = instructions,
                            modelGroupId = modelGroupId,
                            thinkingLevelOverride = thinkingLevel,
                        ),
                    )
                },
                enabled = canSave,
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )

    // [batch3-role-diagnostics] The "Test this role" report. Rendered as a
    // SECOND dialog so opening it does not discard the editor's unsaved
    // field values.
    if (showDiagnostics) {
        val report = SubagentRoleDiagnostics.diagnose(
            SubagentRoleDiagnostics.Input(
                name = name.trim(),
                description = description.trim(),
                instructions = instructions,
                modelGroupId = modelGroupId,
                thinkingLabel = thinkingLevel?.displayName,
                isBuiltIn = initial?.isBuiltIn == true,
                conflictName = definitions.firstOrNull {
                    it.id != initial?.id &&
                        SubAgentRoster.nameKey(it.name) == SubAgentRoster.nameKey(name.trim())
                }?.name,
                installedSkillNames = availableSkillNames(),
                modelGroupNames = modelGroups.associate { it.id to it.name },
                artifactsDirTemplate = com.openminis.app.tools.SubagentSkill.ARTIFACTS_DIR,
            ),
        )
        AlertDialog(
            onDismissRequest = { showDiagnostics = false },
            title = { Text(stringResource(R.string.sub_agent_roster_diagnostics)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    report.lines.forEach { line ->
                        Text(
                            text = "${line.label}: ${line.value}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (report.warnings.isEmpty()) {
                        Text(
                            text = stringResource(R.string.sub_agent_roster_diagnostics_ok),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        report.warnings.forEach { warning ->
                            Text(
                                text = "⚠ ${warning.text}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDiagnostics = false }) {
                    Text(stringResource(R.string.common_close))
                }
            },
        )
    }
}
