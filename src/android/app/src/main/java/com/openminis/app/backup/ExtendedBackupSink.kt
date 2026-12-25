package com.openminis.app.backup

import android.content.Context
import com.openminis.app.data.ScheduledTask
import com.openminis.app.data.ScheduledTaskScheduler
import com.openminis.app.data.ScheduledTaskStore
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ProjectEntity
import com.openminis.app.data.db.WorkflowTemplateEntity
import com.openminis.app.data.db.WorkflowTemplateVersionEntity
import com.openminis.app.data.repository.ProviderRepository
import com.openminis.app.logging.AppLogger
import com.openminis.app.project.ProjectPolicy
import com.openminis.app.scheduled.ScheduledTaskFormat
import com.openminis.app.workflow.WorkflowCodec
import org.json.JSONObject

/**
 * [feat/extended-backup] Applies the four fork-owned sections of a light
 * config document.
 *
 * Mirrors the package importer's rules EXACTLY — merge, never mirror; same-id
 * rows follow the newer-`updatedAt` rule; local-only data is never deleted;
 * scheduled-task run results are dropped and expired tasks are handled by
 * [BackupExtendedSections.scheduledTaskFromRecord]. Keeping the two in step
 * matters because a user can restore the same data through either path and
 * must not get different results.
 *
 * Counting goes into [skipped] rather than [ConfigBackup.ImportResult]'s
 * counters: those fields are the classic sections' contract, and widening that
 * data class would change a public shape for four optional sections. A refusal
 * is reported by name, which is what the user needs to act on.
 */
class AppExtendedBackupSink(
    private val context: Context,
    private val db: AppDatabase,
    private val providerRepository: ProviderRepository,
) : ExtendedBackupSink {

    private val tag = "ExtendedRestore"

    override suspend fun restore(root: JSONObject, skipped: MutableList<String>) {
        restoreProjects(root, skipped)
        restoreWorkflows(root, skipped)
        restoreSubAgents(root, skipped)
        restoreScheduledTasks(root, skipped)
    }

    private suspend fun restoreProjects(root: JSONObject, skipped: MutableList<String>) {
        val arr = root.optJSONArray("projects") ?: return
        val dao = db.projectDao()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val label = obj.optString("name").ifEmpty { "project #${i + 1}" }
            try {
                // Read the local row with explicit statements, not `?.let { }`:
                // `let` is inline but its lambda is still not a suspend context
                // for an INTERFACE method like ProjectDao.get(), which is the
                // same compile error the package importer hit with listAll().
                val id = obj.optString("id").takeIf { it.isNotBlank() }
                val localRow = if (id == null) null else dao.get(id)
                val existing = localRow?.let { p ->
                    BackupExtendedSections.ProjectRow(
                        id = p.id,
                        name = p.name,
                        description = p.description,
                        workspaceSubdir = p.workspaceSubdir,
                        defaultModelBinding = p.defaultModelBinding,
                        memoryEnabled = p.memoryOn,
                        skillsAllowJson = p.skillsAllowJson,
                        createdAt = p.createdAt,
                        updatedAt = p.updatedAt,
                        archivedAt = p.archivedAt,
                        defaultThinkingLevel = p.defaultThinkingLevel,
                    )
                }
                when (val d = BackupExtendedSections.projectFromRecord(obj.toKotlinJson(), existing)) {
                    is BackupExtendedSections.Merge.Unreadable ->
                        skipped.add("project \"$label\": no id")
                    is BackupExtendedSections.Merge.Stale ->
                        skipped.add("project \"$label\": local copy is newer")
                    is BackupExtendedSections.Merge.Apply -> {
                        val row = d.value
                        if (d.isNew) {
                            dao.insert(
                                ProjectEntity(
                                    id = row.id,
                                    name = row.name,
                                    description = row.description,
                                    workspaceSubdir = row.workspaceSubdir,
                                    defaultModelBinding = row.defaultModelBinding,
                                    memoryEnabled = if (row.memoryEnabled) 1 else 0,
                                    skillsAllowJson = row.skillsAllowJson,
                                    createdAt = row.createdAt,
                                    updatedAt = row.updatedAt,
                                    archivedAt = row.archivedAt,
                                    defaultThinkingLevel = row.defaultThinkingLevel,
                                ),
                            )
                        } else {
                            dao.update(
                                id = row.id,
                                name = row.name,
                                description = row.description,
                                modelBinding = row.defaultModelBinding,
                                thinkingLevel = row.defaultThinkingLevel,
                                memoryEnabled = if (row.memoryEnabled) 1 else 0,
                                skillsAllowJson = row.skillsAllowJson,
                                updatedAt = row.updatedAt,
                            )
                            if (row.archivedAt != existing?.archivedAt) {
                                dao.setArchived(row.id, row.archivedAt, row.updatedAt)
                            }
                        }
                        ProjectPolicy.ensureProjectRoot(context.filesDir, row.id)
                    }
                }
            } catch (t: Throwable) {
                skipped.add("project \"$label\": ${t.message ?: "restore failed"}")
            }
        }
    }

    private suspend fun restoreWorkflows(root: JSONObject, skipped: MutableList<String>) {
        val templates = root.optJSONArray("workflowTemplates") ?: return
        val versionsArr = root.optJSONArray("workflowVersions")
        val dao = db.workflowDao()

        // Group versions by template, the same way the package importer does.
        val byTemplate = LinkedHashMap<String, MutableList<BackupExtendedSections.WorkflowVersionRow>>()
        if (versionsArr != null) {
            for (i in 0 until versionsArr.length()) {
                val v = versionsArr.optJSONObject(i)?.toKotlinJson() ?: continue
                val row = BackupExtendedSections.workflowVersionFromRecord(v) ?: continue
                byTemplate.getOrPut(row.templateId) { mutableListOf() }.add(row)
            }
        }

        for (i in 0 until templates.length()) {
            val obj = templates.optJSONObject(i) ?: continue
            val label = obj.optString("name").ifEmpty { "workflow #${i + 1}" }
            try {
                // Same rule as the project read above: suspend DAO call first,
                // pure mapping afterwards.
                val id = obj.optString("id").takeIf { it.isNotBlank() }
                val localRow = if (id == null) null else dao.getTemplate(id)
                val existing = localRow?.let { t ->
                    BackupExtendedSections.WorkflowTemplateRow(
                        id = t.id, name = t.name, description = t.description,
                        currentVersion = t.currentVersion,
                        createdAt = t.createdAt, updatedAt = t.updatedAt,
                    )
                }
                when (val d = BackupExtendedSections.workflowTemplateFromRecord(
                    obj.toKotlinJson(), existing,
                )) {
                    is BackupExtendedSections.Merge.Unreadable ->
                        skipped.add("workflow \"$label\": no id or name")
                    is BackupExtendedSections.Merge.Stale ->
                        skipped.add("workflow \"$label\": local copy is newer")
                    is BackupExtendedSections.Merge.Apply -> {
                        val row = d.value
                        val versions = byTemplate[row.id].orEmpty().sortedBy { it.version }
                        val currentVersion = BackupExtendedSections.reconcileCurrentVersion(
                            declared = row.currentVersion,
                            incomingVersions = versions.map { it.version },
                            existing = existing?.currentVersion,
                        )
                        // Versions are immutable: an existing (template, version)
                        // is never replaced, or an in-flight run's definition
                        // would change underneath it.
                        for (v in versions) {
                            if (dao.getVersion(row.id, v.version) == null) {
                                dao.insertVersion(
                                    WorkflowTemplateVersionEntity(
                                        id = v.id,
                                        templateId = v.templateId,
                                        version = v.version,
                                        definitionJson = v.definitionJson,
                                        contentSha256 = v.contentSha256,
                                        createdAt = v.createdAt,
                                        createdBy = v.createdBy,
                                        permissionFingerprint = v.permissionFingerprint,
                                    ),
                                )
                            }
                        }
                        if (existing == null) {
                            dao.insertTemplate(
                                WorkflowTemplateEntity(
                                    id = row.id,
                                    name = row.name,
                                    description = row.description,
                                    currentVersion = currentVersion,
                                    createdAt = row.createdAt,
                                    updatedAt = row.updatedAt,
                                ),
                            )
                        } else {
                            dao.updateTemplate(
                                id = row.id,
                                name = row.name,
                                description = row.description,
                                currentVersion = currentVersion,
                                updatedAt = row.updatedAt,
                            )
                        }
                        // Acceptance checks are a projection of definition_json,
                        // and the table is keyed by version NUMBER — rebuilding
                        // per template is the only way two templates sharing
                        // version 1 do not collide.
                        for (v in versions) {
                            val decoded = WorkflowCodec.decode(v.definitionJson) ?: continue
                            for (step in decoded.steps) {
                                for (check in step.checks) {
                                    runCatching {
                                        dao.insertCheck(
                                            com.openminis.app.data.db.AcceptanceCheckEntity(
                                                id = "${row.id}/${step.id}/${check.checkId}/v${v.version}",
                                                templateVersion = v.version,
                                                checkId = "${row.id}/${step.id}/${check.checkId}",
                                                kind = check.kind.wire,
                                                specJson = buildString {
                                                    append(check.spec)
                                                    if (check.relPath != null) {
                                                        append('\u0001').append(check.relPath)
                                                    }
                                                },
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                skipped.add("workflow \"$label\": ${t.message ?: "restore failed"}")
            }
        }
    }

    private suspend fun restoreSubAgents(root: JSONObject, skipped: MutableList<String>) {
        val arr = root.optJSONArray("subAgents") ?: return
        val incoming = mutableListOf<com.openminis.app.data.model.SubAgentDefinition>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val record = runCatching {
                BackupFormat.json.decodeFromJsonElement(
                    BackupSubAgentRecord.serializer(), obj.toKotlinJson(),
                )
            }.getOrNull()
            if (record == null) {
                skipped.add("sub agent #${i + 1}: unreadable")
                continue
            }
            val def = BackupSubAgentMapping.fromRecord(record)
            if (def == null) {
                skipped.add("sub agent \"${record.name}\": not restorable")
            } else {
                incoming += def
            }
        }
        if (incoming.isEmpty()) return
        val (written, notWritten) = providerRepository.restoreBackupSubAgents(incoming)
        AppLogger.info(tag, "[Restore] config document sub agents: $written applied, $notWritten kept local")
    }

    private suspend fun restoreScheduledTasks(root: JSONObject, skipped: MutableList<String>) {
        val arr = root.optJSONArray("scheduledTasks") ?: return
        val now = System.currentTimeMillis()
        var local: List<ScheduledTask> = ScheduledTaskStore.load(context)
        var added = 0
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val task = BackupExtendedSections.scheduledTaskFromRecord(
                obj.toKotlinJson(), now,
                nextDailyAt = { h, m, at -> ScheduledTaskFormat.nextDailyAt(h, m, at) },
            )
            if (task == null) {
                // Expired one-shot: resurrecting it would either fire an old
                // reminder now or sit in the list never firing.
                skipped.add("scheduled task \"${obj.optString("label")}\": expired")
                continue
            }
            val merged = BackupExtendedSections.mergeScheduledTask(local, task)
            if (merged == null) {
                skipped.add("scheduled task \"${task.label}\": local copy kept")
            } else {
                local = merged
                added += 1
            }
        }
        if (added > 0) {
            ScheduledTaskStore.save(context, local)
            // Alarms are not persisted: without this the restored tasks are
            // visible in the list and never fire.
            runCatching { ScheduledTaskScheduler.rescheduleAll(context) }
            AppLogger.info(tag, "[Restore] config document scheduled tasks: $added added")
        }
    }
}

/**
 * `org.json` -> the kotlinx JSON tree the pure merge rules take.
 *
 * A round-trip through text rather than a hand-written converter: the record
 * builders and the merge parsers already agree on one wire shape, and a second
 * mapping here would be a second place to forget a field.
 */
internal fun JSONObject.toKotlinJson(): kotlinx.serialization.json.JsonObject =
    kotlinx.serialization.json.Json.parseToJsonElement(toString())
        as kotlinx.serialization.json.JsonObject
