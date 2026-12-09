package com.openminis.app.artifacts

import android.content.Context
import com.openminis.app.data.db.ArtifactChangeEntity
import com.openminis.app.data.db.ArtifactChangeSetEntity
import com.openminis.app.data.db.ArtifactDao
import com.openminis.app.data.db.ArtifactEntity
import com.openminis.app.data.db.ArtifactVersionEntity
import java.io.File
import java.util.UUID

/**
 * [P1-artifact-center] 成果中心的数据门面（Android 侧）。
 *
 * 职责只有三件，刻意不做更多：
 *  1. 列成果：按会话读 DB；**不**在列表里扫文件树（一次打开 UI 就扫几万
 *     文件是自找卡顿）。
 *  2. 展示版本：读版本链，明确告诉 UI 哪些版本内容真的可取。
 *  3. 补登记：把 shell/终端/后台 job 写出来的文件补成 C 级成果。
 *
 * 所有路径一律经 `ArtifactPathPolicy.resolveWithin` 复核，不信任 DB 里存的
 * rel_path —— 数据库可能被旧版本写过，或者用户手动改过 workspace 结构。
 */
class ArtifactCenter(
    private val context: Context,
    private val dao: ArtifactDao,
    private val blobs: ArtifactBlobStore,
) {

    data class ScanReport(
        val changeSet: ArtifactChangeSetEntity,
        val added: Int,
        val modified: Int,
        val deleted: Int,
        val completeness: ArtifactCompleteness,
        val notes: List<String>,
    ) {
        val total: Int get() = added + modified + deleted
    }

    fun workspaceRoot(sessionId: String): File =
        ArtifactRecorder.sessionWorkspaceRoot(context, sessionId)

    suspend fun list(sessionId: String): List<ArtifactEntity> = dao.listArtifacts(sessionId)

    suspend fun versions(artifactId: String): List<ArtifactVersionEntity> = dao.versionsDesc(artifactId)

    /** 版本内容可读才展示"可回滚"；EXPIRED/无 blob 一律标不可用。 */
    fun isVersionContentAvailable(version: ArtifactVersionEntity): Boolean {
        if (version.blobRef == null) return false
        if (ArtifactState.fromWire(version.state) == ArtifactState.EXPIRED) return false
        return blobs.has(version.sha256)
    }

    /** 预览内容：读 blob，不回退读原文件（原文件可能已经被改）。 */
    fun readVersionContent(version: ArtifactVersionEntity): ByteArray? =
        blobs.read(version.sha256)

    /**
     * 用「成果库当前哈希」当基线、文件树当前内容当目标，做一次诚实 diff。
     *
     * 这不是"上一步运行前"的完整快照 —— 那需要 run 钩子保存清单（P2 的
     * 运行引擎才有）。它回答的是"现在的磁盘与库里记录相比变了什么"，
     * 对 shell 写文件这个场景已经够用：文件工具写过的路径基线是对的，
     * 纯 shell 写的路径此前不存在，会以 ADD 出现。
     *
     * [P0-artifacts-fix] **PARTIAL 扫描不许产出 DELETE。**
     * 扫描被预算/权限/深度截断时，"本次清单里没有"只能说明"没扫到"，
     * 不能说明"文件被删了"。原来照样产出 DELETE 并 `markDeleted`，
     * 一次大 workspace 扫描就能把几千条成果标成已删除，UI 还显示
     * "N deleted" —— 这正是本模块自己写在文档里禁止的事。
     * 现在 PARTIAL 时把这类路径记为"未知"（不进变更集、不动 artifact 行）。
     */
    suspend fun scanNow(
        sessionId: String,
        runId: String? = null,
        now: Long = System.currentTimeMillis(),
    ): ScanReport? {
        val root = workspaceRoot(sessionId)
        if (!root.isDirectory) return null
        val snapshot = ArtifactTreeScan.scan(root)
        val known = dao.listArtifacts(sessionId).associateBy { it.relPath }
        // [P0-artifacts-fix] 只有完整扫描才敢把"没扫到"判成删除。
        val complete = ArtifactTreeScan.missingMeansDeleted(snapshot.completeness)

        data class Found(
            val relPath: String,
            val before: String?,
            val after: String?,
            val size: Long,
        )

        val found = ArrayList<Found>()
        for ((path, entry) in snapshot.entries) {
            val existing = known[path]
            when {
                existing == null -> found += Found(path, null, entry.sha256, entry.size)
                !existing.sha256.equals(entry.sha256, ignoreCase = true) ->
                    found += Found(path, existing.sha256, entry.sha256, entry.size)
                else -> Unit
            }
        }
        // 只有**完整**扫描才敢说"这些路径真的不在了"。
        var unknown = 0
        for ((path, entity) in known) {
            if (path !in snapshot.entries) {
                if (complete) {
                    found += Found(path, entity.sha256, null, 0L)
                } else {
                    // 没扫到 ≠ 被删除。宁可少报一条变化，也不能误标删除。
                    unknown += 1
                }
            }
        }

        val completeness = when (snapshot.completeness) {
            ArtifactTreeScan.Completeness.COMPLETE -> ArtifactCompleteness.COMPLETE
            ArtifactTreeScan.Completeness.PARTIAL -> ArtifactCompleteness.PARTIAL
        }
        val changeSet = ArtifactChangeSetEntity(
            id = UUID.randomUUID().toString(),
            projectId = null,
            sessionId = sessionId,
            runId = runId,
            source = ArtifactSource.SCAN_DIFF.wire,
            observedFrom = now,
            observedTo = now,
            completeness = completeness.wire,
            createdAt = now,
        )
        dao.insertChangeSet(changeSet)

        val repo = ArtifactRepository(dao, blobs)
        var added = 0
        var modified = 0
        var deleted = 0
        for (item in found.sortedBy { it.relPath }) {
            val kind = when {
                item.before == null -> ArtifactChangeKind.ADD
                item.after == null -> ArtifactChangeKind.DELETE
                else -> ArtifactChangeKind.MODIFY
            }
            when (kind) {
                ArtifactChangeKind.ADD -> added += 1
                ArtifactChangeKind.DELETE -> deleted += 1
                else -> modified += 1
            }
            if (kind != ArtifactChangeKind.DELETE) {
                // 内容入库；失败就跳过该条，绝不让扫描整体失败。
                val file = ArtifactPathPolicy.resolveWithin(root, item.relPath) ?: continue
                runCatching {
                    repo.recordScannedPath(
                        sessionId = sessionId,
                        relPath = item.relPath,
                        file = file,
                        sha256 = item.after!!,
                        size = item.size,
                        runId = runId,
                        now = now,
                    )
                }
            } else {
                known[item.relPath]?.let { dao.markDeleted(it.id, now, now) }
            }
            dao.upsertChange(
                ArtifactChangeEntity(
                    changeSetId = changeSet.id,
                    relPath = item.relPath,
                    changeKind = kind.wire,
                    beforeSha = item.before,
                    afterSha = item.after,
                    beforeAbsent = item.before == null,
                    afterAbsent = item.after == null,
                ),
            )
        }
        return ScanReport(
            changeSet = changeSet,
            added = added,
            modified = modified,
            deleted = deleted,
            completeness = completeness,
            notes = snapshot.notes + if (unknown > 0) {
                listOf("$unknown known path(s) were not reached by this partial scan; not treated as deleted")
            } else {
                emptyList()
            },
        )
    }
}
