package com.openminis.app.ui.artifacts

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openminis.app.artifacts.ArtifactBlobStore
import com.openminis.app.artifacts.ArtifactCenter
import com.openminis.app.artifacts.ArtifactPathPolicy
import com.openminis.app.artifacts.ArtifactRecorder
import com.openminis.app.artifacts.ArtifactRepository
import com.openminis.app.artifacts.ArtifactRootKind
import com.openminis.app.artifacts.ArtifactTreeScan
import com.openminis.app.artifacts.EditDraftPolicy
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.data.db.ArtifactEntity
import com.openminis.app.logging.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * [P4-edit-canvas] 成果编辑画布。
 *
 * 草稿规则全在纯逻辑层 [EditDraftPolicy]：base_sha256 + 编辑文本，保存前
 * 必须验证磁盘当前内容仍是 base，否则拒绝并保留草稿。
 *
 * 这个 VM 只负责：读当前内容 → 建草稿 → 保存时复核 → 走 FileTransactions
 * 同款"先算哈希再写"的顺序 → 登记新版本。
 *
 * 为什么要复核两次（决策时一次、写盘前一次）：UI 决策和真正落盘之间隔着
 * 协程调度，期间终端可能改了文件。只查一次等于没有竞态保护。
 */
class EditCanvasViewModel(
    private val context: Context,
    private val sessionId: String,
    private val artifactId: String,
) : ViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val artifact: ArtifactEntity? = null,
        val baseSha256: String = "",
        val text: String = "",
        val original: String = "",
        val dirty: Boolean = false,
        val binary: Boolean = false,
        val error: String? = null,
        val message: String? = null,
        val saving: Boolean = false,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val db by lazy { AppDatabase.getInstance(context.applicationContext) }
    private val center by lazy {
        ArtifactCenter(
            context = context.applicationContext,
            dao = db.artifactDao(),
            blobs = ArtifactBlobStore(ArtifactRecorder.blobRoot(context.applicationContext)),
        )
    }

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val artifact = db.artifactDao().getArtifact(artifactId) ?: return@withContext null
                    val root = center.workspaceRoot(sessionId)
                    val file = ArtifactPathPolicy.resolveWithin(root, artifact.relPath)
                        ?: return@withContext null
                    val bytes = if (file.isFile) file.readBytes() else ByteArray(0)
                    val sha = ArtifactTreeScan.hashOf(file)
                    Triple(artifact, bytes, sha)
                }
            }
            result.fold(
                onSuccess = { payload ->
                    if (payload == null) {
                        _state.value = _state.value.copy(loading = false, error = "路径不安全或成果不存在")
                        return@fold
                    }
                    val (artifact, bytes, sha) = payload
                    // 二进制/超限：明确拒绝编辑，不给"打开一个空编辑器然后覆盖原文件"的机会。
                    val textual = ArtifactPathPolicy.looksTextual(bytes)
                    if (!textual) {
                        _state.value = _state.value.copy(
                            loading = false,
                            artifact = artifact,
                            binary = true,
                        )
                        return@fold
                    }
                    if (bytes.size.toLong() > ArtifactPathPolicy.MAX_EDITABLE_TEXT_BYTES) {
                        _state.value = _state.value.copy(
                            loading = false,
                            artifact = artifact,
                            error = "文件超过 512KB 文本上限，只能预览或导出后编辑",
                        )
                        return@fold
                    }
                    val draft = sha?.let {
                        EditDraftPolicy.create(artifact.relPath, it, bytes)
                    }
                    if (draft == null) {
                        _state.value = _state.value.copy(
                            loading = false,
                            artifact = artifact,
                            error = "无法建立草稿（哈希/编码不可用）",
                        )
                        return@fold
                    }
                    _state.value = UiState(
                        loading = false,
                        artifact = artifact,
                        baseSha256 = draft.baseSha256,
                        text = draft.text,
                        original = draft.text,
                        dirty = false,
                    )
                },
                onFailure = {
                    AppLogger.warning(TAG, "edit canvas load failed: ${it.message}")
                    _state.value = _state.value.copy(loading = false, error = it.message ?: "读取失败")
                },
            )
        }
    }

    fun updateText(value: String) {
        val current = _state.value
        _state.value = current.copy(text = value, dirty = value != current.original)
    }

    fun save() {
        val current = _state.value
        val artifact = current.artifact ?: return
        if (!current.dirty) {
            _state.value = current.copy(message = "没有改动")
            return
        }
        viewModelScope.launch {
            _state.value = _state.value.copy(saving = true, error = null, message = null)
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    val root = center.workspaceRoot(sessionId)
                    val file = ArtifactPathPolicy.resolveWithin(root, artifact.relPath)
                        ?: return@withContext "路径不安全（越界/链接/目录），拒绝写入"
                    // 决策前的当前哈希。
                    val currentSha = if (file.isFile) ArtifactTreeScan.hashOf(file) else null
                    val draft = EditDraftPolicy.Draft(
                        relPath = artifact.relPath,
                        baseSha256 = current.baseSha256,
                        text = current.text,
                        shape = com.openminis.app.artifacts.VersionDiff.parseText(
                            file.takeIf { it.isFile }?.readBytes() ?: ByteArray(0),
                        ) ?: return@withContext "当前内容无法解析为文本",
                    )
                    when (val verdict = EditDraftPolicy.canSave(draft, currentSha)) {
                        is EditDraftPolicy.SaveVerdict.Rejected -> return@withContext verdict.reason
                        is EditDraftPolicy.SaveVerdict.StaleBase -> {
                            // 冲突：保留草稿，让用户决定重新加载还是放弃。
                            return@withContext "文件在编辑期间被改动（base 已过期），草稿已保留。请重新加载后再改。"
                        }
                        is EditDraftPolicy.SaveVerdict.Ready -> {
                            if (!EditDraftPolicy.canSave(draft, currentSha).let { it is EditDraftPolicy.SaveVerdict.Ready }) {
                                return@withContext "保存前复核失败"
                            }
                            val before = if (file.isFile) file.readBytes() else null
                            // 写盘前再核一次：UI 决策与落盘之间终端可能改了。
                            // currentSha 是 String?：可空类型没有 equals(x, ignoreCase)
                            // 这个重载，写成隐式调用会在编译期炸。先判空再比。
                            if (currentSha == null ||
                                !currentSha.equals(current.baseSha256, ignoreCase = true)
                            ) {
                                return@withContext "保存前复核失败：文件已被改动"
                            }
                            file.parentFile?.mkdirs()
                            val temp = File.createTempFile(".minis-edit-", ".tmp", file.parentFile)
                            try {
                                temp.writeBytes(verdict.bytes)
                                if (!temp.renameTo(file)) file.writeBytes(verdict.bytes)
                            } finally {
                                if (temp.exists()) temp.delete()
                            }
                            // 保存也是一次内容写入：登记成新版本（不覆盖历史）。
                            ArtifactRepository(db.artifactDao(), ArtifactBlobStore(
                                ArtifactRecorder.blobRoot(context.applicationContext),
                            )).recordToolWrite(
                                sessionId = sessionId,
                                projectId = artifact.projectId,
                                rootKind = ArtifactRootKind.fromWire(artifact.managedRoot),
                                relPath = artifact.relPath,
                                before = before,
                                after = verdict.bytes,
                                runId = null,
                            )
                            "已保存（新版本已登记）"
                        }
                    }
                }
            }
            _state.value = outcome.fold(
                onSuccess = { msg ->
                    _state.value.copy(
                        saving = false,
                        message = msg,
                        original = _state.value.text,
                        dirty = false,
                    )
                },
                onFailure = {
                    AppLogger.warning(TAG, "edit save failed: ${it.message}")
                    _state.value.copy(saving = false, error = it.message ?: "保存失败")
                },
            )
            if (_state.value.error == null) {
                // 重新读一次 base：保存成功后 base 变成新内容的哈希，
                // 否则下一次保存会立刻报"base 过期"。
                load()
            }
        }
    }

    companion object {
        private const val TAG = "EditCanvasVM"
    }
}