package com.openminis.app.backup

import com.openminis.app.data.ScheduledTask
import com.openminis.app.data.ScheduledTaskStore
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.repository.ProviderRepository
import kotlinx.serialization.json.JsonElement

/**
 * [feat/extended-backup] Where [ConfigBackup] gets the four fork-owned
 * sections from.
 *
 * Why an interface instead of handing [ConfigBackup] an [AppDatabase]:
 * `ConfigBackup` is a pure-ish object whose whole test suite runs on the JVM
 * against a registry stub, and pulling Room into its signature would drag the
 * Android test infrastructure into every one of those tests. This keeps the
 * document builder ignorant of where the rows live, and lets a test feed it a
 * literal list.
 *
 * All four are nullable on purpose: a platform without projects (or a caller
 * that only wants the classic sections) simply returns empty lists, and the
 * section is then absent from the payload rather than present-and-empty.
 */
interface ExtendedBackupSource {

    /** Full project rows. The light document carries NO file tree — see [ConfigBackup.BackupScope.PROJECTS]. */
    suspend fun projects(): List<BackupExtendedSections.ProjectRow>

    suspend fun workflowTemplates(): List<BackupExtendedSections.WorkflowTemplateRow>

    /** Every version of every template, in no particular order. */
    suspend fun workflowVersions(): List<BackupExtendedSections.WorkflowVersionRow>

    /** Custom (non-built-in) sub agents. */
    suspend fun subAgents(): List<BackupSubAgentRecord>

    /** Scheduled task CONFIGURATION; the caller is responsible for having stripped run results. */
    suspend fun scheduledTasks(): List<ScheduledTask>
}

/**
 * [feat/extended-backup] Where [ConfigBackup] writes the four fork-owned
 * sections back to.
 *
 * `skipped` is the same list the classic stages report into, so a refusal
 * ("project X: local copy is newer") appears in the one place the user already
 * reads restore problems. An interface for the same reason as
 * [ExtendedBackupSource]: the config document's import must stay testable
 * without Room.
 */
interface ExtendedBackupSink {
    suspend fun restore(root: org.json.JSONObject, skipped: MutableList<String>)
}

/**
 * The app-side implementation: Room for projects and workflows, the provider
 * repository for the roster, and `schedules.json` for the tasks.
 *
 * Everything here is read-only. Nothing in this class writes, schedules or
 * reorders anything — export must never mutate the state it is describing.
 */
class AppExtendedBackupSource(
    private val db: AppDatabase,
    private val providerRepository: ProviderRepository,
    private val scheduledTaskStore: () -> List<ScheduledTask>,
) : ExtendedBackupSource {

    override suspend fun projects(): List<BackupExtendedSections.ProjectRow> =
        runCatching {
            db.projectDao().listAll().map { p ->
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
        }.getOrDefault(emptyList())

    override suspend fun workflowTemplates(): List<BackupExtendedSections.WorkflowTemplateRow> =
        runCatching {
            db.workflowDao().listTemplates().map { t ->
                BackupExtendedSections.WorkflowTemplateRow(
                    id = t.id,
                    name = t.name,
                    description = t.description,
                    currentVersion = t.currentVersion,
                    createdAt = t.createdAt,
                    updatedAt = t.updatedAt,
                )
            }
        }.getOrDefault(emptyList())

    override suspend fun workflowVersions(): List<BackupExtendedSections.WorkflowVersionRow> {
        val dao = db.workflowDao()
        val templates = runCatching { dao.listTemplates() }.getOrDefault(emptyList())
        val out = mutableListOf<BackupExtendedSections.WorkflowVersionRow>()
        for (t in templates) {
            runCatching { dao.versions(t.id) }.getOrDefault(emptyList()).forEach { v ->
                out += BackupExtendedSections.WorkflowVersionRow(
                    id = v.id,
                    templateId = v.templateId,
                    version = v.version,
                    definitionJson = v.definitionJson,
                    contentSha256 = v.contentSha256,
                    createdAt = v.createdAt,
                    createdBy = v.createdBy,
                    permissionFingerprint = v.permissionFingerprint,
                )
            }
        }
        return out
    }

    override suspend fun subAgents(): List<BackupSubAgentRecord> =
        BackupSubAgentMapping.exportable(providerRepository.config.value.subAgents)
            .map(BackupSubAgentMapping::toRecord)

    override suspend fun scheduledTasks(): List<ScheduledTask> =
        runCatching { scheduledTaskStore() }.getOrDefault(emptyList())
}

/**
 * Turn one of the pure row types into the `org.json` object [ConfigBackup]
 * writes. The record builders already produce a kotlinx [JsonElement] whose
 * keys are the wire contract, so re-parsing that text is the one conversion
 * that cannot drift from the package format — a hand-written second mapping
 * would be a second place to forget a field.
 */
internal fun JsonElement.toJsonObject(): org.json.JSONObject = org.json.JSONObject(toString())
