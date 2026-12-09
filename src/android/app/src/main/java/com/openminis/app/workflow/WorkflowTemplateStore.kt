package com.openminis.app.workflow

import android.content.Context
import com.openminis.app.data.db.AcceptanceCheckEntity
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.WorkflowDao
import com.openminis.app.data.db.WorkflowTemplateEntity
import com.openminis.app.data.db.WorkflowTemplateVersionEntity
import java.util.UUID

/**
 * [P3-workflow] 模板仓库（Android 侧）：版本化保存 + 读取。
 *
 * 三条不变式：
 *  1. **编辑模板 = 新建版本**。老版本行永不改动，在途 run 继续引用它；
 *  2. **版本内容哈希**存下来，用来判断"这份定义和那一版是不是同一个东西"；
 *  3. **权限指纹**随版本保存。权限变了 → [WorkflowModel.canAutoRun] 返回
 *     false，UI 必须让用户重新确认，不许静默自动跑。
 */
class WorkflowTemplateStore(
    private val context: Context,
    private val dao: WorkflowDao,
) {

    sealed interface Result<out T> {
        data class Ok<T>(val value: T) : Result<T>
        data class Rejected(val reason: String) : Result<Nothing>
    }

    suspend fun list(): List<WorkflowTemplateEntity> = dao.listTemplates()

    suspend fun get(id: String): WorkflowTemplateEntity? = dao.getTemplate(id)

    /** 读取某版本的**已解码**定义；解码失败返回 null（损坏不猜）。 */
    suspend fun definition(templateId: String, version: Int): WorkflowModel.Definition? {
        val row = dao.getVersion(templateId, version) ?: return null
        return WorkflowCodec.decode(row.definitionJson)
    }

    suspend fun versions(templateId: String): List<WorkflowTemplateVersionEntity> = dao.versions(templateId)

    suspend fun create(
        name: String,
        description: String?,
        definition: WorkflowModel.Definition,
        createdBy: String? = null,
        permissionFingerprint: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Result<WorkflowTemplateEntity> {
        val problems = definition.validate()
        if (problems.isNotEmpty()) {
            return Result.Rejected("模板不合法：" + problems.joinToString("; "))
        }
        if (name.isBlank()) return Result.Rejected("模板名不能为空")
        val templateId = UUID.randomUUID().toString()
        val versionId = UUID.randomUUID().toString()
        val encoded = WorkflowCodec.encode(definition)
        return try {
            // 先写版本再写模板：反过来的话，写完模板崩溃会留下一个指向
            // 不存在版本的 current_version。
            dao.insertVersion(
                WorkflowTemplateVersionEntity(
                    id = versionId,
                    templateId = templateId,
                    version = 1,
                    definitionJson = encoded,
                    contentSha256 = WorkflowModel.definitionSha256(definition),
                    createdAt = now,
                    createdBy = createdBy,
                    permissionFingerprint = permissionFingerprint,
                ),
            )
            val entity = WorkflowTemplateEntity(
                id = templateId,
                name = name.trim(),
                description = description?.trim()?.takeIf { it.isNotEmpty() },
                currentVersion = 1,
                createdAt = now,
                updatedAt = now,
            )
            dao.insertTemplate(entity)
            storeChecks(templateId, 1, definition, now)
            Result.Ok(entity)
        } catch (e: Exception) {
            Result.Rejected(e.message ?: "保存模板失败")
        }
    }

    /**
     * 保存**新版本**。在途 run 引用的旧版本行一个字节都不动。
     * 内容与当前版本一样时不产生新版本（避免点几次"保存"就长出一堆同版）。
     */
    suspend fun saveNewVersion(
        templateId: String,
        definition: WorkflowModel.Definition,
        name: String? = null,
        description: String? = null,
        createdBy: String? = null,
        permissionFingerprint: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Result<WorkflowTemplateEntity> {
        val existing = dao.getTemplate(templateId)
            ?: return Result.Rejected("模板不存在：$templateId")
        val problems = definition.validate()
        if (problems.isNotEmpty()) {
            return Result.Rejected("模板不合法：" + problems.joinToString("; "))
        }
        val sha = WorkflowModel.definitionSha256(definition)
        val latest = dao.latestVersion(templateId)
        if (latest != null && latest.contentSha256 == sha) {
            // 内容没变：只更新名字/说明，不新增版本。
            dao.updateTemplate(
                id = templateId,
                name = name?.trim()?.takeIf { it.isNotEmpty() } ?: existing.name,
                description = description?.trim() ?: existing.description,
                currentVersion = existing.currentVersion,
                updatedAt = now,
            )
            return Result.Ok(
                existing.copy(
                    name = name?.trim()?.takeIf { it.isNotEmpty() } ?: existing.name,
                    description = description?.trim() ?: existing.description,
                    updatedAt = now,
                ),
            )
        }
        val next = (latest?.version ?: existing.currentVersion) + 1
        return try {
            dao.insertVersion(
                WorkflowTemplateVersionEntity(
                    id = UUID.randomUUID().toString(),
                    templateId = templateId,
                    version = next,
                    definitionJson = WorkflowCodec.encode(definition),
                    contentSha256 = sha,
                    createdAt = now,
                    createdBy = createdBy,
                    permissionFingerprint = permissionFingerprint,
                ),
            )
            storeChecks(templateId, next, definition, now)
            dao.updateTemplate(
                id = templateId,
                name = name?.trim()?.takeIf { it.isNotEmpty() } ?: existing.name,
                description = description?.trim() ?: existing.description,
                currentVersion = next,
                updatedAt = now,
            )
            Result.Ok(
                existing.copy(
                    name = name?.trim()?.takeIf { it.isNotEmpty() } ?: existing.name,
                    description = description?.trim() ?: existing.description,
                    currentVersion = next,
                    updatedAt = now,
                ),
            )
        } catch (e: Exception) {
            Result.Rejected(e.message ?: "保存新版本失败")
        }
    }

    /**
     * [P3-workflow] 删除模板。
     *
     * 判定（能不能删、在途 run 挡不挡）在 [WorkflowTemplateDeletion] 里，
     * 是纯函数；这里只按它给出的顺序逐条清表。
     */
    suspend fun delete(templateId: String): Result<Int> {
        val existing = dao.getTemplate(templateId)
        val activeRuns = if (existing == null) 0 else dao.countActiveRunsOfTemplate(templateId)
        val totalRuns = if (existing == null) 0 else dao.countRunsOfTemplate(templateId)
        when (val d = WorkflowTemplateDeletion.decide(existing != null, activeRuns, totalRuns)) {
            is WorkflowTemplateDeletion.Decision.Refuse -> return Result.Rejected(d.reason)
            is WorkflowTemplateDeletion.Decision.Proceed -> {
                return try {
                    // 顺序由 DELETE_STEPS 定义：子表先、父表后。
                    dao.deleteResultsOfTemplate(templateId)
                    dao.deleteAttemptsOfTemplate(templateId)
                    dao.deleteRunsOfTemplate(templateId)
                    dao.deleteChecksOfTemplate(templateId)
                    dao.deleteVersionsOfTemplate(templateId)
                    dao.deleteTemplate(templateId)
                    Result.Ok(d.finishedRuns)
                } catch (e: Exception) {
                    Result.Rejected(e.message ?: "删除模板失败")
                }
            }
        }
    }

    /**
     * 模板定义里的检查落到 `acceptance_checks`。为什么还要存一份：运行时要
     * 按 `template_version` 取检查清单，从 definition_json 每次解码既慢又
     * 容易和数据行对不上；这里是投影，definition 仍是唯一真值。
     */
    private suspend fun storeChecks(
        templateId: String,
        version: Int,
        definition: WorkflowModel.Definition,
        now: Long,
    ) {
        // template_version 列存的是"模板版本号"，不是模板 id；查的时候用版本号。
        // 为了让不同模板的同号版本不互相污染，check id 里带上模板前缀。
        for (step in definition.steps) {
            for (check in step.checks) {
                dao.insertCheck(
                    AcceptanceCheckEntity(
                        id = UUID.randomUUID().toString(),
                        templateVersion = version,
                        checkId = "$templateId/${step.id}/${check.checkId}",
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