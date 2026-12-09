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
            // [P4-workflow-fix] 结果必须区分三种，不能用"error 为 null"来猜：
            //  - Saved     真的写进磁盘了 → 可以 reload 换新 base
            //  - Refused   策略拒绝/冲突（草稿要留着）→ 绝不能 reload
            //  - Failed    异常 → 报错，草稿留着
            val result = try {
                withContext(Dispatchers.IO) { saveNow(current, artifact) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.warning(TAG, "edit save failed: ${e.message}")
                SaveOutcome.Failed(e.message ?: "保存失败")
            }
            _state.value = when (result) {
                is SaveOutcome.Saved -> _state.value.copy(
                    saving = false,
                    message = result.message,
                    original = _state.value.text,
                    dirty = false,
                )
                is SaveOutcome.Refused -> _state.value.copy(
                    saving = false,
                    message = result.message,
                    // dirty 保持 true：草稿还在，用户还能继续改或手动放弃。
                    dirty = true,
                )
                is SaveOutcome.Failed -> _state.value.copy(
                    saving = false,
                    error = result.message,
                    dirty = true,
                )
            }
            if (result is SaveOutcome.Saved) {
                // 只有真写成功才重读：保存后 base 变成新内容的哈希，
                // 否则下一次保存会立刻报"base 过期"。
                load()
            }
        }
    }

    /** 保存的三态结果。见 [save] 的注释。 */
    private sealed interface SaveOutcome {
        data class Saved(val message: String) : SaveOutcome
        /** 策略拒绝：草稿必须保留。 */
        data class Refused(val message: String) : SaveOutcome
        data class Failed(val message: String) : SaveOutcome
    }

    private suspend fun saveNow(current: UiState, artifact: ArtifactEntity): SaveOutcome {
        val root = center.workspaceRoot(sessionId)
        val file = ArtifactPathPolicy.resolveWithin(root, artifact.relPath)
            ?: return SaveOutcome.Refused("路径不安全（越界/链接/目录），拒绝写入")
        val onDisk = if (file.isFile) file.readBytes() else ByteArray(0)
        val currentSha = if (file.isFile) ArtifactTreeScan.hashOf(file) else null
        val shape = com.openminis.app.artifacts.VersionDiff.parseText(onDisk)
            ?: return SaveOutcome.Refused("当前内容无法解析为文本")
        val draft = EditDraftPolicy.Draft(
            relPath = artifact.relPath,
            baseSha256 = current.baseSha256,
            text = current.text,
            shape = shape,
        )
        val bytes = when (val verdict = EditDraftPolicy.canSave(draft, currentSha)) {
            is EditDraftPolicy.SaveVerdict.Rejected -> return SaveOutcome.Refused(verdict.reason)
            is EditDraftPolicy.SaveVerdict.StaleBase ->
                // 冲突：草稿保留，让用户决定重新加载还是放弃。
                return SaveOutcome.Refused("文件在编辑期间被改动（base 已过期），草稿已保留。请重新加载后再改。")
            is EditDraftPolicy.SaveVerdict.Ready -> verdict.bytes
        }
        // [P4-workflow-fix] 真正写盘前**重新算一次哈希**。
        // 原来第二次"复核"比的是同一个 currentSha 变量（恒等），等于没查；
        // 从读到写之间的窗口完全裸奔。
        val beforeWrite = if (file.isFile) ArtifactTreeScan.hashOf(file) else null
        if (beforeWrite == null || !beforeWrite.equals(current.baseSha256, ignoreCase = true)) {
            return SaveOutcome.Refused("保存前复核失败：文件已被改动，草稿已保留")
        }
        val before = if (file.isFile) file.readBytes() else null
        file.parentFile?.mkdirs()
        writeAtomically(file, bytes)
        // 保存也是一次内容写入：登记成新版本（不覆盖历史）。
        // 登记失败不能反噬"已经写成功"这个事实 —— 否则用户会以为没保存，
        // 再点一次就是重复写。
        var recordError: String? = null
        try {
            ArtifactRepository(
                db.artifactDao(),
                ArtifactBlobStore(ArtifactRecorder.blobRoot(context.applicationContext)),
            ).recordToolWrite(
                sessionId = sessionId,
                projectId = artifact.projectId,
                rootKind = ArtifactRootKind.fromWire(artifact.managedRoot),
                relPath = artifact.relPath,
                before = before,
                after = bytes,
                runId = null,
                source = com.openminis.app.artifacts.ArtifactSource.USER_EDIT,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            recordError = e.message ?: "未知错误"
        }
        return if (recordError == null) {
            SaveOutcome.Saved("已保存（新版本已登记）")
        } else {
            AppLogger.warning(TAG, "version record failed after save: $recordError")
            SaveOutcome.Saved("已保存（版本记录失败：$recordError）")
        }
    }

    /**
     * 同目录临时文件 + rename 落盘，并**保留原文件的权限位**。
     *
     * 为什么不直接 `writeBytes`：那是截断式写，掉电/失败会留下半个文件。
     * 为什么不能只用 `createTempFile` + rename：新建的临时文件是 0600，
     * 覆盖一个 `+x` 脚本会把可执行位吃掉。
     */
    private fun writeAtomically(file: File, bytes: ByteArray) {
        val parent = file.parentFile ?: throw java.io.IOException("no parent dir for ${file.path}")
        val temp = File.createTempFile(".minis-edit-", ".tmp", parent)
        try {
            temp.writeBytes(bytes)
            // 权限位：先把原文件的 Posix 权限套到临时文件上，再 rename。
            runCatching {
                val perms = java.nio.file.Files.getPosixFilePermissions(file.toPath())
                java.nio.file.Files.setPosixFilePermissions(temp.toPath(), perms)
            }
            val moved = runCatching {
                java.nio.file.Files.move(
                    temp.toPath(),
                    file.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                )
            }.isSuccess
            if (!moved) {
                // 兜底：ATOMIC_MOVE 在部分文件系统不支持时退回普通 rename。
                if (!temp.renameTo(file)) {
                    throw java.io.IOException("cannot replace ${file.path}")
                }
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    companion object {
        private const val TAG = "EditCanvasVM"
    }
}