package com.openminis.app.ui.artifacts

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openminis.app.artifacts.ArtifactBlobGarbageCollector
import com.openminis.app.artifacts.ArtifactBlobStore
import com.openminis.app.artifacts.ArtifactCenter
import com.openminis.app.artifacts.ArtifactCompleteness
import com.openminis.app.artifacts.ArtifactNames
import com.openminis.app.artifacts.ArtifactPathPolicy
import com.openminis.app.artifacts.ArtifactRecorder
import com.openminis.app.artifacts.ArtifactRepository
import com.openminis.app.artifacts.ArtifactRootKind
import com.openminis.app.artifacts.ArtifactState
import com.openminis.app.artifacts.ArtifactTreeScan
import com.openminis.app.artifacts.SelectiveRollback
import com.openminis.app.artifacts.VersionDiff
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ArtifactEntity
import com.openminis.app.data.db.ArtifactVersionEntity
import com.openminis.app.logging.AppLogger
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * [P1-artifact-center] 成果中心列表 + 扫描状态。
 *
 * 和其它列表页一样：UI 不自己碰文件系统，全部通过 [ArtifactCenter]。
 * 刷新会跑一次扫描（lim 有预算），所以它是显式动作而不是每次 onResume
 * 都做 —— 打开列表顺手扫几万个文件不是"顺手"。
 */
class ArtifactsViewModel(
    private val context: Context,
    private val sessionId: String,
    /**
     * [P2-project-space-fix] 会话所属项目。有值时扫描会把项目根也算进去，
     * 并给成果带上 projectId —— 项目视图才查得到东西。
     */
    private val projectId: String? = null,
) : ViewModel() {

    data class Row(
        val artifact: ArtifactEntity,
        val versionCount: Int,
        val state: ArtifactState,
    )

    data class ScanSummary(
        val added: Int,
        val modified: Int,
        val deleted: Int,
        val completeness: ArtifactCompleteness,
        val notes: List<String>,
    )

    data class UiState(
        val loading: Boolean = true,
        val scanning: Boolean = false,
        val rows: List<Row> = emptyList(),
        val error: String? = null,
        val scan: ScanSummary? = null,
        val message: String? = null,
        val exporting: Boolean = false,
        val gcScanning: Boolean = false,
        val gcPreview: ArtifactBlobGarbageCollector.Preview? = null,
        val gcDeleted: Int? = null,
        val gcSkipped: Int = 0,
        val gcFailed: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val center: ArtifactCenter by lazy {
        val app = context.applicationContext
        ArtifactCenter(
            context = app,
            dao = AppDatabase.getInstance(app).artifactDao(),
            blobs = ArtifactBlobStore(ArtifactRecorder.blobRoot(app)),
        )
    }

    init {
        refresh()
    }

    /**
     * [P2-project-space-fix] 现查会话所属项目并刷新。
     *
     * 为什么不直接把 projectId 当构造参数从路由传：用户可能在后台改了归属
     * （聊天菜单 → 项目），路由参数会过期。这里读一次库，拿到最新值。
     */
    fun reloadProjectBinding() {
        viewModelScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                runCatching {
                    AppDatabase.getInstance(context.applicationContext)
                        .chatDao().getSession(sessionId)?.projectId
                }.getOrNull()
            }
            if (resolved != projectIdNow) {
                projectIdNow = resolved
                refresh()
            }
        }
    }

    /** 当前扫描用的项目归属；null = 只扫会话 workspace。 */
    @Volatile
    private var projectIdNow: String? = projectId

    fun refresh() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    center.list(sessionId).map { artifact ->
                        val versions = center.versions(artifact.id)
                        Row(
                            artifact = artifact,
                            versionCount = versions.size,
                            state = versions.firstOrNull()?.let { ArtifactState.fromWire(it.state) }
                                ?: ArtifactState.UNVERIFIED,
                        )
                    }
                }
            }
            _state.value = result.fold(
                onSuccess = { _state.value.copy(loading = false, rows = it) },
                onFailure = {
                    AppLogger.warning(TAG, "artifact list failed sid=$sessionId: ${it.message}")
                    _state.value.copy(loading = false, error = it.message ?: "failed to read artifacts")
                },
            )
        }
    }

    /** 显式扫描：把 shell/终端/后台 job 写的文件补进成果库。 */
    fun scan() {
        if (_state.value.scanning) return
        viewModelScope.launch {
            _state.value = _state.value.copy(scanning = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) { center.scanNow(sessionId, projectId = projectIdNow) }
            }
            result.fold(
                onSuccess = { report ->
                    _state.value = _state.value.copy(
                        scanning = false,
                        scan = report?.let {
                            ScanSummary(
                                added = it.added,
                                modified = it.modified,
                                deleted = it.deleted,
                                completeness = it.completeness,
                                notes = it.notes,
                            )
                        },
                    )
                    refresh()
                },
                onFailure = {
                    AppLogger.warning(TAG, "artifact scan failed sid=$sessionId: ${it.message}")
                    _state.value = _state.value.copy(
                        scanning = false,
                        error = it.message ?: "scan failed",
                    )
                },
            )
        }
    }

    /**
     * [P1-artifacts-fix] 把当前会话的成果打包成 zip 并交给系统分享。
     *
     * 只打包内容真的在磁盘上的；库里有、磁盘没了的会写进 `_skipped.txt`，
     * 不让用户以为"全都在包里"。
     */
    fun exportZip(onReady: (android.content.Intent) -> Unit) {
        viewModelScope.launch {
            _state.value = _state.value.copy(exporting = true, error = null, message = null)
            val result = try {
                withContext(Dispatchers.IO) {
                    val artifacts = center.list(sessionId)
                    if (artifacts.isEmpty()) {
                        return@withContext null to "还没有成果可以导出"
                    }
                    val summary = com.openminis.app.artifacts.ArtifactExporter.exportToZip(
                        context = context.applicationContext,
                        artifacts = artifacts,
                        resolveRoot = { artifact -> center.rootFor(sessionId, artifact) },
                        nameHint = "artifacts",
                    )
                    val text = buildString {
                        append("已打包 ${summary.files} 个文件（${summary.bytes} 字节）")
                        if (summary.skipped > 0) {
                            append("；${summary.skipped} 个未包含（内容不在磁盘或不可用）")
                        }
                    }
                    summary to text
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null to (e.message ?: "打包失败")
            }
            val (summary, text) = result
            if (summary == null) {
                _state.value = _state.value.copy(exporting = false, error = text)
                return@launch
            }
            _state.value = _state.value.copy(exporting = false, message = text)
            // 交给系统分享面板；调用方（Screen）负责 startActivity。
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(android.content.Intent.EXTRA_STREAM, summary.uri)
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            onReady(android.content.Intent.createChooser(send, "分享成果包"))
        }
    }

    /** Preview orphan blobs; only Apply after explicit confirmation can delete. */
    fun previewBlobCleanup(days: Int = 1) {
        if (days !in setOf(1, 7, 30)) return
        if (_state.value.gcScanning) return
        viewModelScope.launch {
            _state.value = _state.value.copy(gcScanning = true, gcDeleted = null, gcFailed = false, gcPreview = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val dao = AppDatabase.getInstance(context.applicationContext).artifactDao()
                    ArtifactBlobGarbageCollector(ArtifactRecorder.blobRoot(context.applicationContext),
                        days * ArtifactBlobGarbageCollector.MIN_AGE_MILLIS).preview(dao.allReferencedBlobHashes().toSet())
                }
            }
            _state.value = result.fold(
                onSuccess = { _state.value.copy(gcScanning = false, gcPreview = it) },
                onFailure = { _state.value.copy(gcScanning = false, gcFailed = true) },
            )
        }
    }

    /** Re-read all version references immediately before applying the preview. */
    fun applyBlobCleanup() {
        val preview = _state.value.gcPreview ?: return
        if (preview.partial || preview.candidates.isEmpty() || _state.value.gcScanning) return
        viewModelScope.launch {
            _state.value = _state.value.copy(gcScanning = true)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val dao = AppDatabase.getInstance(context.applicationContext).artifactDao()
                    val root = ArtifactRecorder.blobRoot(context.applicationContext)
                    ArtifactBlobStore(root).withPublicationLock {
                        ArtifactBlobGarbageCollector(root, preview.minAgeMillis)
                            .apply(preview, dao.allReferencedBlobHashes().toSet())
                    }
                }
            }
            _state.value = result.fold(
                onSuccess = {
                    _state.value.copy(
                        gcScanning = false,
                        gcPreview = null,
                        gcDeleted = it.deleted.size,
                        gcSkipped = it.skipped.size,
                    )
                },
                onFailure = { _state.value.copy(gcScanning = false, gcPreview = null, gcFailed = true) },
            )
        }
    }

    fun cancelBlobCleanup() {
        if (!_state.value.gcScanning) _state.value = _state.value.copy(gcPreview = null, gcDeleted = null, gcFailed = false)
    }

    /** 展示名截断，列表里不给超长文件名留位置。 */
    fun displayName(row: Row): String = ArtifactNames.clipDisplayName(row.artifact.displayName)

    companion object {
        private const val TAG = "ArtifactsViewModel"
    }
}

/**
 * [P1-artifact-center] 单文件版本页：版本链 + diff + 回滚。
 */
class ArtifactVersionsViewModel(
    private val context: Context,
    private val sessionId: String,
    private val artifactId: String,
) : ViewModel() {

    data class VersionRow(
        val version: ArtifactVersionEntity,
        val contentAvailable: Boolean,
        val label: String,
    )

    data class DiffUi(
        val fromLabel: String,
        val toLabel: String,
        val diff: VersionDiff.Result,
    )

    data class UiState(
        val loading: Boolean = true,
        val artifact: ArtifactEntity? = null,
        val versions: List<VersionRow> = emptyList(),
        val selected: ArtifactVersionEntity? = null,
        val diff: DiffUi? = null,
        val error: String? = null,
        val message: String? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val center: ArtifactCenter by lazy {
        val app = context.applicationContext
        ArtifactCenter(
            context = app,
            dao = AppDatabase.getInstance(app).artifactDao(),
            blobs = ArtifactBlobStore(ArtifactRecorder.blobRoot(app)),
        )
    }

    init {
        load(null)
    }

    fun load(selectVersionId: String?) {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val dao = AppDatabase.getInstance(context.applicationContext).artifactDao()
                    val artifact = dao.getArtifactInSession(sessionId, artifactId)
                    val versions = center.versions(artifactId)
                    val rows = versions.map { version ->
                        VersionRow(
                            version = version,
                            contentAvailable = center.isVersionContentAvailable(version),
                            label = "v${version.seq} · ${ArtifactState.fromWire(version.state).wire}",
                        )
                    }
                    Triple(artifact, rows, versions)
                }
            }
            result.fold(
                onSuccess = { (artifact, rows, rawVersions) ->
                    val selectedId = selectVersionId ?: rows.firstOrNull()?.version?.id
                    val selected = rawVersions.firstOrNull { it.id == selectedId }
                    val head = rawVersions.firstOrNull()
                    val diff = if (selected != null && head != null && selected.id != head.id) {
                        buildDiff(head, selected)
                    } else null
                    _state.value = _state.value.copy(
                        loading = false,
                        artifact = artifact,
                        versions = rows,
                        selected = selected,
                        diff = diff,
                    )
                },
                onFailure = {
                    AppLogger.warning(TAG, "artifact versions failed id=$artifactId: ${it.message}")
                    _state.value = _state.value.copy(
                        loading = false,
                        error = it.message ?: "failed to read versions",
                    )
                },
            )
        }
    }

    private fun buildDiff(head: ArtifactVersionEntity, target: ArtifactVersionEntity): DiffUi? {
        val headBytes = center.readVersionContent(head) ?: return null
        val targetBytes = center.readVersionContent(target) ?: return null
        val diff = VersionDiff.diff(
            before = targetBytes,
            after = headBytes,
            beforeSha = target.sha256,
            afterSha = head.sha256,
        )
        return DiffUi(
            fromLabel = "v${target.seq}",
            toLabel = "v${head.seq}（当前）",
            diff = diff,
        )
    }

    /**
     * 把文件回滚到 [version]。规则在纯逻辑层（[SelectiveRollback]），
     * 这里只负责"取当前状态 → 决策 → 写盘 → 登记新版本"。
     */
    fun rollbackTo(version: ArtifactVersionEntity) {
        viewModelScope.launch {
            _state.value = _state.value.copy(message = null, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val dao = AppDatabase.getInstance(context.applicationContext).artifactDao()
                    val artifact = dao.getArtifactInSession(sessionId, artifactId)
                        ?: return@withContext "成果记录不存在或不属于本会话"
                    if (!center.isVersionContentAvailable(version)) {
                        return@withContext "该版本内容不可用（EXPIRED/未入库），不能回滚"
                    }
                    val target = center.resolveFile(sessionId, artifact)
                        ?: return@withContext "目标路径不安全（越界/链接/目录），拒绝回滚"
                    val currentSha = when {
                        target.exists() -> ArtifactTreeScan.hashOf(target)
                        else -> SelectiveRollback.Request.ABSENT
                    }
                    val decision = SelectiveRollback.decide(
                        SelectiveRollback.Request(
                            expectedCurrentSha = currentSha,
                            targetSha = version.sha256,
                            targetContentAvailable = true,
                            pathSafe = true,
                            // [P4-workflow-fix] 真实闸门，不再硬编码 false。
                            // 硬编码等于这条拒绝理由在生产里永不命中：agent
                            // 正在流式写文件时点回滚会直接覆盖，两边互不知情。
                            sessionBusy = com.openminis.app.ui.chat.SessionWriteGate
                                .isBusy(sessionId),
                        ),
                    )
                    if (decision.verdict != SelectiveRollback.Verdict.ALLOW &&
                        decision.verdict != SelectiveRollback.Verdict.ALLOW_CREATE
                    ) {
                        return@withContext "拒绝回滚：${decision.reason}"
                    }
                    // 执行前复核一次当前哈希 —— UI 决策和真正写盘之间还有一段
                    // 时间，终端可能已经改过文件。
                    val expected = currentSha ?: ""
                    if (!SelectiveRollback.verifyCurrent(target, expected)) {
                        return@withContext "文件在回滚前被改动，已中止；请重新加载"
                    }
                    val bytes = center.readVersionContent(version)
                        ?: return@withContext "版本内容读取失败"
                    // [P4-workflow-fix] 落盘前**再查一次**闸门。第一次查完到
                    // 真正写之间还有一段协程调度时间，agent 可能刚好开始写。
                    if (com.openminis.app.ui.chat.SessionWriteGate.isBusy(sessionId)) {
                        return@withContext "会话正在写入，已中止回滚；等它停下再试"
                    }
                    val before = if (target.exists()) target.readBytes() else null
                    writeAtomically(target, bytes)
                    // 回滚也是一次内容写入：登记成新版本，历史不会被覆盖。
                    // 来源标 ROLLBACK —— 原来记成 TOOL_WRITE，等于冒充 agent 写的。
                    val repo = ArtifactRepository(
                        dao,
                        ArtifactBlobStore(ArtifactRecorder.blobRoot(context.applicationContext)),
                    )
                    val recorded = runCatching {
                        repo.recordToolWrite(
                            sessionId = sessionId,
                            projectId = artifact.projectId,
                            rootKind = ArtifactRootKind.fromWire(artifact.managedRoot),
                            relPath = artifact.relPath,
                            before = before,
                            after = bytes,
                            runId = null,
                            source = com.openminis.app.artifacts.ArtifactSource.ROLLBACK,
                        )
                    }
                    // 登记失败不反噬"已经回滚成功"：文件确实写回去了，
                    // 说成失败只会让用户再点一次。
                    if (recorded.isFailure) {
                        AppLogger.warning(
                            TAG,
                            "rollback version record failed: ${recorded.exceptionOrNull()?.message}",
                        )
                        "已回滚到 v${version.seq}（版本记录失败）"
                    } else {
                        "已回滚到 v${version.seq}"
                    }
                }
            }
            result.fold(
                onSuccess = {
                    _state.value = _state.value.copy(message = it)
                    load(null)
                },
                onFailure = {
                    AppLogger.warning(TAG, "rollback failed id=$artifactId: ${it.message}")
                    _state.value = _state.value.copy(error = it.message ?: "rollback failed")
                },
            )
        }
    }

    /**
     * [P4-workflow-fix] 同目录临时文件 + 原子改名，并保留原文件权限位。
     *
     * 原来 renameTo 失败就退回 `writeBytes`（截断式写）：掉电或写失败会
     * 留下半个文件；新建临时文件是 0600，覆盖 `+x` 脚本会吃掉可执行位。
     */
    private fun writeAtomically(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw java.io.IOException("no parent for ${target.path}")
        parent.mkdirs()
        val temp = File.createTempFile(".minis-rb-", ".tmp", parent)
        try {
            temp.writeBytes(bytes)
            runCatching {
                val perms = java.nio.file.Files.getPosixFilePermissions(target.toPath())
                java.nio.file.Files.setPosixFilePermissions(temp.toPath(), perms)
            }
            val moved = runCatching {
                java.nio.file.Files.move(
                    temp.toPath(),
                    target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }.isSuccess
            if (!moved && !temp.renameTo(target)) {
                throw java.io.IOException("cannot replace ${target.path}")
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    companion object {
        private const val TAG = "ArtifactVersionsVM"
    }
}
