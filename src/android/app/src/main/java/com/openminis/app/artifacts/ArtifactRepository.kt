package com.openminis.app.artifacts

import com.openminis.app.data.db.ArtifactChangeEntity
import com.openminis.app.data.db.ArtifactChangeSetEntity
import com.openminis.app.data.db.ArtifactDao
import com.openminis.app.data.db.ArtifactEntity
import com.openminis.app.data.db.ArtifactVersionEntity
import java.io.File
import java.util.UUID

/**
 * [P0-artifacts] 成果库的唯一写入口。
 *
 * 为什么要一个"仓库"层而不是让调用方直接摸 DAO：三个来源（工具写、子代理
 * 登记、扫描 diff）都必须走同一条"先算哈希、再存 blob、再追加版本、最后
 * 更新 head"的路径。少一步就是一条不可信版本；在 UI 上它会伪装成和历史
 * 版本一模一样的东西。
 *
 * 事务边界：单条路径的写入在一个 `withTransaction` 里由调用方包住
 * （Room 的 DAO 方法本身是串行化执行的）；这里只保证**顺序**正确。
 */
class ArtifactRepository(
    private val dao: ArtifactDao,
    private val blobs: ArtifactBlobStore,
) {

    data class RecordResult(
        val artifact: ArtifactEntity,
        val version: ArtifactVersionEntity,
        /** true = 内容没变，复用了 head，没有新版本。 */
        val reused: Boolean,
        /** 内容没能入库时的诚实标记；null = 正常。 */
        val degradedState: ArtifactState?,
    )

    /**
     * A 级：文件工具写入成功后登记。`before`/`after` 是**本次事务真实的
     * 字节内容**，不是事后回读——事后回读会被并发写污染。
     */
    suspend fun recordToolWrite(
        sessionId: String,
        projectId: String?,
        rootKind: ArtifactRootKind,
        relPath: String,
        before: ByteArray?,
        after: ByteArray,
        runId: String?,
        now: Long = System.currentTimeMillis(),
        /**
         * [P0-artifacts-fix] 这条版本是谁写的。
         *
         * 原来这里硬编码 TOOL_WRITE，于是用户在编辑画布里改的、用户点回滚
         * 恢复的，全都被标成"agent 工具写的"。来源可信度是本模块的核心承诺，
         * 标错等于承诺失效。
         */
        source: ArtifactSource = ArtifactSource.TOOL_WRITE,
    ): RecordResult = blobs.withPublicationLock {
        val normalized = ArtifactPathPolicy.normalizeRelative(relPath)
            ?: throw IllegalArgumentException("unsafe artifact path: $relPath")
        val sha = blobs.sha256(after)
        val artifact = ensureArtifact(
            sessionId = sessionId,
            projectId = projectId,
            rootKind = rootKind,
            relPath = normalized,
            sha = sha,
            size = after.size.toLong(),
            runId = runId,
            now = now,
        )
        val head = dao.headVersion(artifact.id)
        val plan = ArtifactVersionPlanner.plan(
            head = head?.let { ArtifactVersionPlanner.Head(it.id, it.seq, it.sha256) },
            parentVersionId = head?.id,
            newSha256 = sha,
        )
        when (plan) {
            is ArtifactVersionPlanner.Decision.Reuse -> RecordResult(artifact, head!!, reused = true, degradedState = null)
            is ArtifactVersionPlanner.Decision.Conflict ->
                throw IllegalStateException("version conflict: ${plan.reason}")
            is ArtifactVersionPlanner.Decision.Append -> {
                val outcome = blobs.store(after)
                val state = when (outcome) {
                    is ArtifactBlobStore.Outcome.Stored,
                    is ArtifactBlobStore.Outcome.Duplicate,
                    -> ArtifactState.VERIFIED
                    is ArtifactBlobStore.Outcome.TooLarge -> ArtifactState.EXPIRED
                }
                val version = ArtifactVersionEntity(
                    id = UUID.randomUUID().toString(),
                    artifactId = artifact.id,
                    seq = plan.seq,
                    parentVersionId = plan.parentId,
                    sha256 = sha,
                    size = after.size.toLong(),
                    blobRef = if (state == ArtifactState.VERIFIED) blobs.refFor(sha) else null,
                    capturedBy = source.wire,
                    capturedAt = now,
                    state = state.wire,
                )
                dao.insertVersion(version)
                dao.updateArtifactHead(artifact.id, sha, after.size.toLong(), now, runId)
                RecordResult(artifact, version, reused = false, degradedState = if (state == ArtifactState.VERIFIED) null else state)
            }
        }
    }

    /**
     * C 级：扫描发现的一条路径。与 [recordRegisteredPath] 的区别是调用方
     * 已经算好哈希（扫描时算过一次，不重复读），并把"新增/修改"统一当
     * 一次内容快照登记。状态仍是 UNVERIFIED —— 我们没看到写入动作本身。
     */
    suspend fun recordScannedPath(
        sessionId: String,
        relPath: String,
        file: File,
        sha256: String,
        size: Long,
        runId: String?,
        now: Long = System.currentTimeMillis(),
        /** [P2-project-space-fix] 项目根下的产物要带 projectId，否则按项目筛不到。 */
        projectId: String? = null,
        rootKind: ArtifactRootKind = ArtifactRootKind.SESSION_WORKSPACE,
    ): RecordResult = blobs.withPublicationLock {
        val normalized = ArtifactPathPolicy.normalizeRelative(relPath)
            ?: throw IllegalArgumentException("unsafe artifact path: $relPath")
        val artifact = ensureArtifact(
            sessionId, projectId, rootKind, normalized, sha256, size, runId, now,
        )
        // [P2-artifact-aba] 只有"当前头就是这个内容"才算复用。
        // 原来命中任意旧版本就提前返回：磁盘 A→B→A 之后 head 仍停在 B，
        // 元数据撒谎、每次扫描继续报 modified，且历史里没有恢复那一步。
        val head = dao.headVersion(artifact.id)
        if (head != null && head.sha256.equals(sha256, ignoreCase = true)) {
            return@withPublicationLock RecordResult(artifact, head, reused = true, degradedState = null)
        }
        val outcome = runCatching { blobs.storeFile(file) }.getOrNull()
        val stored = outcome is ArtifactBlobStore.Outcome.Stored || outcome is ArtifactBlobStore.Outcome.Duplicate
        val version = ArtifactVersionEntity(
            id = UUID.randomUUID().toString(),
            artifactId = artifact.id,
            seq = (head?.seq ?: 0) + 1,
            parentVersionId = head?.id,
            sha256 = sha256,
            size = size,
            blobRef = if (stored) blobs.refFor(sha256) else null,
            capturedBy = ArtifactSource.SCAN_DIFF.wire,
            capturedAt = now,
            state = if (stored) ArtifactState.UNVERIFIED.wire else ArtifactState.EXPIRED.wire,
        )
        dao.insertVersion(version)
        dao.updateArtifactHead(artifact.id, sha256, size, now, runId)
        RecordResult(artifact, version, reused = false, degradedState = if (stored) null else ArtifactState.EXPIRED)
    }

    /**
     * B 级：子代理登记的路径。只确认"文件存在 + 内容哈希"，**不**声称
     * 是本次运行产生的；captured_by 明确写 SUBAGENT_REGISTER。
     */
    suspend fun recordRegisteredPath(
        sessionId: String,
        projectId: String?,
        rootKind: ArtifactRootKind,
        relPath: String,
        file: File,
        runId: String?,
        now: Long = System.currentTimeMillis(),
    ): RecordResult = blobs.withPublicationLock {
        val normalized = ArtifactPathPolicy.normalizeRelative(relPath)
            ?: throw IllegalArgumentException("unsafe artifact path: $relPath")
        val sha = blobs.sha256(file)
        val size = file.length()
        val artifact = ensureArtifact(
            sessionId, projectId, rootKind, normalized, sha, size, runId, now,
        )
        // [P2-artifact-aba] 同上：历史版本不等于当前内容，恢复旧内容必须
        // 追加一个新节点并推进 head，否则界面显示的"当前版本"是旧的。
        val head = dao.headVersion(artifact.id)
        if (head != null && head.sha256.equals(sha, ignoreCase = true)) {
            return@withPublicationLock RecordResult(artifact, head, reused = true, degradedState = null)
        }
        val seq = (head?.seq ?: 0) + 1
        val outcome = blobs.storeFile(file)
        val state = when (outcome) {
            is ArtifactBlobStore.Outcome.Stored,
            is ArtifactBlobStore.Outcome.Duplicate,
            -> ArtifactState.UNVERIFIED
            is ArtifactBlobStore.Outcome.TooLarge -> ArtifactState.EXPIRED
        }
        val version = ArtifactVersionEntity(
            id = UUID.randomUUID().toString(),
            artifactId = artifact.id,
            seq = seq,
            parentVersionId = head?.id,
            sha256 = sha,
            size = size,
            blobRef = if (state != ArtifactState.EXPIRED) blobs.refFor(sha) else null,
            capturedBy = ArtifactSource.SUBAGENT_REGISTER.wire,
            capturedAt = now,
            state = state.wire,
        )
        dao.insertVersion(version)
        dao.updateArtifactHead(artifact.id, sha, size, now, runId)
        RecordResult(artifact, version, reused = false, degradedState = null)
    }

    /**
     * C 级：运行前后扫描 diff 的结果入库。每个变化路径一条版本记录，
     * 变更集记录完整度。`completeness=PARTIAL` 时仍然写，但**绝不**声称
     * "没有其它变化"。
     */
    suspend fun recordScanDiff(
        sessionId: String,
        projectId: String?,
        rootKind: ArtifactRootKind,
        root: File,
        diff: ArtifactTreeScan.Diff,
        runId: String?,
        observedFrom: Long,
        observedTo: Long,
        now: Long = System.currentTimeMillis(),
    ): ArtifactChangeSetEntity {
        val changeSet = ArtifactChangeSetEntity(
            id = UUID.randomUUID().toString(),
            projectId = projectId,
            sessionId = sessionId,
            runId = runId,
            source = ArtifactSource.SCAN_DIFF.wire,
            observedFrom = observedFrom,
            observedTo = observedTo,
            completeness = when (diff.completeness) {
                ArtifactTreeScan.Completeness.COMPLETE -> ArtifactCompleteness.COMPLETE.wire
                ArtifactTreeScan.Completeness.PARTIAL -> ArtifactCompleteness.PARTIAL.wire
            },
            createdAt = now,
        )
        dao.insertChangeSet(changeSet)

        for (entry in diff.added) {
            val file = ArtifactPathPolicy.resolveWithin(root, entry.relPath) ?: continue
            recordScanVersion(sessionId, projectId, rootKind, entry, file, runId, now)
            dao.upsertChange(
                ArtifactChangeEntity(
                    changeSetId = changeSet.id,
                    relPath = entry.relPath,
                    changeKind = ArtifactChangeKind.ADD.wire,
                    beforeSha = null,
                    afterSha = entry.sha256,
                    beforeAbsent = true,
                    afterAbsent = false,
                ),
            )
        }
        for ((beforeEntry, afterEntry) in diff.modified) {
            // [P1-artifacts-fix] 修改也要登记版本。原来这里只写变更行，
            // 于是 shell 改过的文件在版本链里没有新版本 —— 用户看到
            // "已修改"，点进去却回滚不到那一版。
            val file = ArtifactPathPolicy.resolveWithin(root, afterEntry.relPath)
            if (file != null) {
                recordScanVersion(sessionId, projectId, rootKind, afterEntry, file, runId, now)
            }
            dao.upsertChange(
                ArtifactChangeEntity(
                    changeSetId = changeSet.id,
                    relPath = afterEntry.relPath,
                    changeKind = ArtifactChangeKind.MODIFY.wire,
                    beforeSha = beforeEntry.sha256,
                    afterSha = afterEntry.sha256,
                    beforeAbsent = false,
                    afterAbsent = false,
                ),
            )
        }
        for (entry in diff.deleted) {
            val artifact = dao.findArtifact(sessionId, entry.relPath)
            if (artifact != null) {
                dao.markDeleted(artifact.id, now, now)
            }
            dao.upsertChange(
                ArtifactChangeEntity(
                    changeSetId = changeSet.id,
                    relPath = entry.relPath,
                    changeKind = ArtifactChangeKind.DELETE.wire,
                    beforeSha = entry.sha256,
                    afterSha = null,
                    beforeAbsent = false,
                    afterAbsent = true,
                ),
            )
        }
        return changeSet
    }

    private suspend fun recordScanVersion(
        sessionId: String,
        projectId: String?,
        rootKind: ArtifactRootKind,
        entry: ArtifactTreeScan.Entry,
        file: File,
        runId: String?,
        now: Long,
    ) = blobs.withPublicationLock {
        val artifact = ensureArtifact(
            sessionId, projectId, rootKind, entry.relPath, entry.sha256, entry.size, runId, now,
        )
        // 扫描 diff 只是"看见了"这个内容，不一定真的落过 blob。内容已在库里
        // 才谈得上可回滚；否则状态是 PARTIAL，UI 不许显示"可回滚"。
        val stored = blobs.has(entry.sha256) || runCatching { blobs.storeFile(file) }.getOrNull()
            .let { it is ArtifactBlobStore.Outcome.Stored || it is ArtifactBlobStore.Outcome.Duplicate }
        val existing = dao.findVersionBySha(artifact.id, entry.sha256)
        if (existing == null) {
            val head = dao.headVersion(artifact.id)
            val version = ArtifactVersionEntity(
                id = UUID.randomUUID().toString(),
                artifactId = artifact.id,
                seq = (head?.seq ?: 0) + 1,
                parentVersionId = head?.id,
                sha256 = entry.sha256,
                size = entry.size,
                blobRef = if (stored) blobs.refFor(entry.sha256) else null,
                capturedBy = ArtifactSource.SCAN_DIFF.wire,
                capturedAt = now,
                state = if (stored) ArtifactState.VERIFIED.wire else ArtifactState.PARTIAL.wire,
            )
            dao.insertVersion(version)
        }
        // head 指针必须跟最新的实际内容走，否则"当前文件"列显示的是旧哈希。
        dao.updateArtifactHead(artifact.id, entry.sha256, entry.size, now, runId)
    }

    private suspend fun ensureArtifact(
        sessionId: String,
        projectId: String?,
        rootKind: ArtifactRootKind,
        relPath: String,
        sha: String,
        size: Long,
        runId: String?,
        now: Long,
    ): ArtifactEntity {
        val existing = dao.findArtifact(sessionId, relPath)
        if (existing != null) {
            // [P2-project-space-fix] 同一个 relPath 在"会话根"和"项目根"下是
            // 两个不同的文件（项目根的相对路径以 projectId 开头，理论上不会撞，
            // 但 managed_root 变了就必须更新，否则后续按根筛选会错）。
            val storedKind = ArtifactRootKind.fromWire(existing.managedRoot)
            if (storedKind != rootKind || existing.projectId != projectId) {
                dao.updateArtifactRoot(
                    id = existing.id,
                    managedRoot = rootKind.wire,
                    projectId = projectId,
                    sha256 = sha,
                    size = size,
                    updatedAt = now,
                )
            } else if (existing.deletedAt != null) {
                dao.updateArtifactHead(existing.id, sha, size, now, runId)
            }
            return existing
        }
        val entity = ArtifactEntity(
            id = UUID.randomUUID().toString(),
            projectId = projectId,
            sessionId = sessionId,
            managedRoot = rootKind.wire,
            relPath = relPath,
            displayName = ArtifactNames.clipDisplayName(ArtifactNames.displayName(relPath)),
            mime = ArtifactMime.fromName(relPath),
            size = size,
            sha256 = sha,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            lastRunId = runId,
        )
        dao.insertArtifact(entity)
        return entity
    }
}
