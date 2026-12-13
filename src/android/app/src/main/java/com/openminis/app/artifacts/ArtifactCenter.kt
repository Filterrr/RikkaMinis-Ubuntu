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

    /** [P2-project-space-fix] 全局项目根目录。 */
    fun projectsRoot(): File = ArtifactRecorder.globalProjectsRoot(context)

    /**
     * 某个会话**可见的**受管根：会话 workspace + 它所属项目的目录。
     *
     * 项目根是全局的，同一项目的所有会话共享同一个物理目录 —— 这正是
     * "项目固定绑定工作目录"要的效果。
     */
    fun rootsFor(sessionId: String, projectId: String?): List<Pair<ArtifactRootKind, File>> {
        val out = ArrayList<Pair<ArtifactRootKind, File>>(2)
        workspaceRoot(sessionId).takeIf { it.isDirectory }?.let {
            out += ArtifactRootKind.SESSION_WORKSPACE to it
        }
        projectId?.let { id ->
            com.openminis.app.project.ProjectPolicy
                .resolveProjectRoot(context.filesDir, id)
                ?.let { out += ArtifactRootKind.PROJECT_ROOT to it }
        }
        return out
    }

    /** Root for a stored artifact path, shared by editing, rollback and export. */
    fun rootFor(sessionId: String, artifact: ArtifactEntity): File? {
        if (artifact.sessionId != sessionId) return null
        return ArtifactFileResolver.rootFor(
            workspaceRoot(sessionId), projectsRoot(), artifact.managedRoot, artifact.relPath,
        )
    }

    fun resolveFile(sessionId: String, artifact: ArtifactEntity): File? {
        val root = rootFor(sessionId, artifact) ?: return null
        return ArtifactPathPolicy.resolveWithin(root, artifact.relPath)
    }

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
        projectId: String? = null,
        now: Long = System.currentTimeMillis(),
    ): ScanReport? {
        val root = workspaceRoot(sessionId)
        val projectRoot = projectId?.let {
            com.openminis.app.project.ProjectPolicy.resolveProjectRoot(context.filesDir, it)
        }
        if (!root.isDirectory && projectRoot == null) return null
        // [P2-artifact-rebind] 按 (根, 相对路径) 索引。原来只按 relPath，
        // 会话从项目 A 改绑 B 后，扫描 B 会把 A 的记录当成"B 里缺失"而标删除，
        // 用户的成果列表直接空掉（A 的文件其实还在）。
        val known = dao.listArtifacts(sessionId).associateBy {
            ArtifactRootKind.fromWire(it.managedRoot) to it.relPath
        }
        data class Found(
            val relPath: String,
            val before: String?,
            val after: String?,
            val size: Long,
            val rootKind: ArtifactRootKind,
            val root: File,
        )

        // [P2-project-space-fix] 两个根分别扫：会话 workspace 和项目根。
        // 项目根是全局目录，相对路径以项目 id 开头，和会话根不会撞。
        val scans = ArrayList<ArtifactTreeScan.Snapshot>(2)
        val found = ArrayList<Found>()
        var unknown = 0
        val rootList = ArrayList<Pair<ArtifactRootKind, File>>(2)
        if (root.isDirectory) rootList += ArtifactRootKind.SESSION_WORKSPACE to root
        if (projectRoot != null) rootList += ArtifactRootKind.PROJECT_ROOT to projectRoot

        for ((rootKind, scanRoot) in rootList) {
            val snapshot = ArtifactTreeScan.scan(scanRoot)
            scans += snapshot
            // 只有**完整**扫描才敢把"没扫到"判成删除。
            val complete = ArtifactTreeScan.missingMeansDeleted(snapshot.completeness)
            val knownInRoot = known.filter { (key, artifact) ->
                val kind = key.first
                kind == rootKind &&
                    // 项目根只对**当前项目**的记录推断删除；别的项目根没扫过。
                    (kind != ArtifactRootKind.PROJECT_ROOT ||
                        projectId == null || artifact.projectId == projectId)
            }.mapKeys { it.key.second }
            val prefix = if (rootKind == ArtifactRootKind.PROJECT_ROOT) {
                // 项目根的相对路径是 `<projectId>/<rest>`，扫描是相对项目目录的，
                // 所以要补回 id 这一段。
                val id = projectId ?: ""
                if (id.isBlank()) "" else "$id/"
            } else {
                ""
            }
            for ((path, entry) in snapshot.entries) {
                val full = prefix + path
                val existing = knownInRoot[full]
                when {
                    existing == null -> found += Found(full, null, entry.sha256, entry.size, rootKind, scanRoot)
                    !existing.sha256.equals(entry.sha256, ignoreCase = true) ->
                        found += Found(full, existing.sha256, entry.sha256, entry.size, rootKind, scanRoot)
                    else -> Unit
                }
            }
            for ((path, entity) in knownInRoot) {
                val short = if (prefix.isEmpty()) path else path.removePrefix(prefix)
                if (short !in snapshot.entries) {
                    if (complete) {
                        found += Found(path, entity.sha256, null, 0L, rootKind, scanRoot)
                    } else {
                        // 没扫到 ≠ 被删除。宁可少报一条变化，也不能误标删除。
                        unknown += 1
                    }
                }
            }
        }

        // 多个根只要有一个没扫全，整份报告就是 PARTIAL。
        val allComplete = scans.all {
            it.completeness == ArtifactTreeScan.Completeness.COMPLETE
        }
        val completeness = if (allComplete) {
            ArtifactCompleteness.COMPLETE
        } else {
            ArtifactCompleteness.PARTIAL
        }
        val changeSet = ArtifactChangeSetEntity(
            id = UUID.randomUUID().toString(),
            projectId = projectId,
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
                // 项目根的相对路径带 `<projectId>/` 前缀，解析时要先剥掉。
                val short = if (item.rootKind == ArtifactRootKind.PROJECT_ROOT) {
                    item.relPath.removePrefix("${projectId.orEmpty()}/")
                } else {
                    item.relPath
                }
                val file = ArtifactPathPolicy.resolveWithin(item.root, short) ?: continue
                runCatching {
                    repo.recordScannedPath(
                        sessionId = sessionId,
                        relPath = item.relPath,
                        file = file,
                        sha256 = item.after!!,
                        size = item.size,
                        runId = runId,
                        now = now,
                        projectId = projectId,
                        rootKind = item.rootKind,
                    )
                }
            } else {
                known[item.rootKind to item.relPath]?.let { dao.markDeleted(it.id, now, now) }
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
            notes = scans.flatMap { it.notes } + if (unknown > 0) {
                listOf("$unknown known path(s) were not reached by this partial scan; not treated as deleted")
            } else {
                emptyList()
            },
        )
    }
}
