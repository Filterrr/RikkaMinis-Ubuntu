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
        /**
         * [P4-edit-canvas-fix] 当前选区（在 [text] 里的字符区间）。
         * null = 没选中，局部改写不可用。
         */
        val selection: IntRange? = null,
        /**
         * 模型返回的候选片段 + 它要替换的区间。
         *
         * 单独存而不是直接改 [text]：用户必须先看到 diff 再决定接受，
         * 否则"局部改"就变成"模型直接改我的文件"。
         */
        val proposal: Proposal? = null,
        val proposing: Boolean = false,
        /** 正文每次变化都递增；改回相同文字也不能复用旧模型响应。 */
        val revision: Long = 0,
    )

    /** 一次局部改写的候选：替换 [range] 为 [replacement]。 */
    data class Proposal(
        val range: IntRange,
        val replacement: String,
        val instruction: String,
        /** 应用后会变成什么样 —— 直接给用户看，不用自己脑补。 */
        val preview: String,
        val original: String,
        val revision: Long,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var rewriteRequest = 0L

    private val db by lazy { AppDatabase.getInstance(context.applicationContext) }
    private val blobs by lazy { ArtifactBlobStore(ArtifactRecorder.blobRoot(context.applicationContext)) }
    private val center by lazy {
        ArtifactCenter(
            context = context.applicationContext,
            dao = db.artifactDao(),
            blobs = blobs,
        )
    }

    init {
        load()
    }

    fun load() {
        if (_state.value.saving || _state.value.loading && _state.value.artifact != null) return
        rewriteRequest++
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null, proposal = null, proposing = false)
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    // [P0-artifacts-fix] 必须按 (session, id) 取：成果 id 不能跨会话寻址。
                    val artifact = db.artifactDao()
                        .getArtifactInSession(sessionId, artifactId)
                        ?: return@withContext null
                    val file = center.resolveFile(sessionId, artifact)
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
                        revision = _state.value.revision + 1,
                    )
                },
                onFailure = {
                    AppLogger.warning(TAG, "edit canvas load failed: ${it.message}")
                    _state.value = _state.value.copy(loading = false, error = it.message ?: "读取失败")
                },
            )
        }
    }

    /**
     * [P4-edit-canvas-fix] 记录当前选区。
     *
     * 只接受"真的选中了一段"（start != end）：空选区上做局部改写没有意义，
     * 那会退化成"在光标处插入"，而用户要的是"改这一段"。
     */
    fun updateSelection(start: Int, end: Int) {
        val current = _state.value
        val range = EditDraftPolicy.selectionRange(current.text, start, end)
        if (range == null) {
            if (current.selection != null) {
                _state.value = current.copy(selection = null)
            }
            return
        }
        if (range != current.selection) {
            _state.value = current.copy(selection = range)
        }
    }

    /**
     * 生成局部改写候选。**不直接改文件** —— 结果先进 [UiState.proposal]，
     * 用户看过 diff 点"接受"才应用。
     *
     * [replacement] 由调用方（UI 层调模型）给出；这个 VM 不碰 provider，
     * 保持可测。模型给回来的文本可能顺手带上上下文，所以这里只取
     * "要替换的那一段"，不整文件重写。
     */
    fun proposeReplacement(replacement: String, instruction: String) {
        val current = _state.value
        val range = current.selection
        if (range == null) {
            _state.value = current.copy(error = "先在正文里选中要改的那一段")
            return
        }
        if (current.loading) return
        showReplacement(replacement, instruction, range, current.revision)
    }

    private fun showReplacement(replacement: String, instruction: String, range: IntRange, revision: Long) {
        val current = _state.value
        if (current.loading || current.revision != revision) return
        val trimmed = replacement.trim()
        if (trimmed.isEmpty()) {
            _state.value = current.copy(proposing = false, error = "模型没有返回可用内容")
            return
        }
        val applied = EditDraftPolicy.applySelection(
            text = current.text,
            start = range.first,
            end = range.last + 1,
            replacement = trimmed,
        )
        if (applied == null) {
            _state.value = current.copy(proposing = false, error = "选区越界，已放弃这次改写")
            return
        }
        _state.value = current.copy(
            proposing = false,
            error = null,
            proposal = Proposal(
                range = range,
                replacement = trimmed,
                instruction = instruction,
                preview = applied,
                original = current.text.substring(range.first, range.last + 1),
                revision = revision,
            ),
        )
    }

    /** 接受候选：只替换选区那一段。 */
    fun acceptProposal() {
        val current = _state.value
        val proposal = current.proposal ?: return
        if (current.loading || proposal.revision != current.revision) {
            _state.value = current.copy(proposal = null, error = "正文已变化，请重新请求改写")
            return
        }
        val applied = EditDraftPolicy.applySelection(
            text = current.text,
            start = proposal.range.first,
            end = proposal.range.last + 1,
            replacement = proposal.replacement,
        )
        if (applied == null) {
            _state.value = current.copy(error = "选区越界，已放弃这次改写", proposal = null)
            return
        }
        _state.value = current.copy(
            text = applied,
            dirty = applied != current.original,
            proposal = null,
            selection = null,
            revision = current.revision + 1,
            message = "已应用局部改写（还没保存）",
        )
    }

    /**
     * [P4-edit-canvas-fix] 请模型改写选中的这一段。
     *
     * 只把"选中文本 + 一句任务"发出去，返回的候选**先落到 proposal**，
     * 不直接改正文 —— 用户看过 before/after 才点接受。
     *
     * 模型调用失败时把原因显示出来，绝不静默把正文改掉。
     */
    fun requestRewrite(instruction: String) {
        val current = _state.value
        if (current.loading || current.proposing) return
        val range = current.selection
        if (range == null) {
            _state.value = current.copy(error = "先在正文里选中要改的那一段")
            return
        }
        if (EditDraftPolicy.selectionRange(current.text, range.first, range.last + 1) == null) {
            _state.value = current.copy(selection = null, error = "选区越界，请重新选择")
            return
        }
        val selected = current.text.substring(range.first, range.last + 1)
        if (selected.isBlank()) {
            _state.value = current.copy(error = "选中的内容是空的")
            return
        }
        val request = ++rewriteRequest
        _state.value = current.copy(proposing = true, proposal = null, error = null, message = null)
        viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { callModelForRewrite(selected, instruction) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null to (e.message ?: "调用模型失败")
            }
            if (request != rewriteRequest || _state.value.revision != current.revision) return@launch
            val (replacement, error) = result
            if (replacement == null) {
                _state.value = _state.value.copy(proposing = false, error = error)
            } else {
                showReplacement(replacement, instruction, range, current.revision)
            }
        }
    }

    /**
     * 一次最小化的模型调用：只发系统指令 + 选中文本，拿回替换片段。
     *
     * 不走 ChatViewModel 的完整 agent loop —— 这里要的是"改一段文字"，
     * 拉一整套工具/历史进去既慢又可能让模型去调工具。直接打 provider。
     */
    private suspend fun callModelForRewrite(
        selected: String,
        instruction: String,
    ): Pair<String?, String?> {
        val app = context.applicationContext
        val repo = (app as com.openminis.app.MinisApp).providerRepository
        val entry = repo.resolvedAgentLoopEntries().firstOrNull()
            ?: return null to "没有可用的模型，先在设置里配置一个"
        val instance = repo.instance(entry.providerInstanceId)
            ?: return null to "模型所属的 provider 不存在"
        val system = "你是文本改写助手。只返回改写后的这一段文字本身，" +
            "不要解释、不要加引号、不要重复上下文。"
        val user = "任务：$instruction\n\n原文：\n$selected"
        // [TF-E] 主进程**不许**直连 provider —— 必须走 :modelservice 网关。
        // 直接 ProviderFactory.create + sendMessage 会被 ProviderBoundary
        // 在运行时拦死（这条守卫就是为"新加的调用点忘了走网关"准备的）。
        val result = com.openminis.app.sandbox.offload.ProviderExecutionGateway.send(
            context = app,
            instance = instance,
            model = entry.model,
            messages = listOf(
                com.openminis.app.data.model.LLMMessage(
                    role = com.openminis.app.data.model.LLMMessage.Role.USER,
                    content = user,
                ),
            ),
            systemPrompt = system,
            // 改写一段文字用不了多少 token；给太多反而让模型开始解释。
            maxTokens = 2_000,
            temperature = 0.2,
        )
        return when (result) {
            is com.openminis.app.sandbox.offload.ProviderExecutionGateway.SendResult.Success -> {
                val text = result.response.text.trim()
                if (text.isEmpty()) null to "模型返回了空内容" else text to null
            }
            is com.openminis.app.sandbox.offload.ProviderExecutionGateway.SendResult.RemoteFailure ->
                null to (result.message.ifBlank { "模型调用失败（${result.code}）" })
            is com.openminis.app.sandbox.offload.ProviderExecutionGateway.SendResult.Unavailable ->
                null to (result.reason.ifBlank { "模型服务不可用" })
        }
    }

    /** 放弃候选，正文一个字不动。 */
    fun dismissProposal() {
        rewriteRequest++
        _state.value = _state.value.copy(proposal = null, proposing = false)
    }

    fun updateText(value: String) {
        val current = _state.value
        if (current.loading || value == current.text) return
        rewriteRequest++
        _state.value = current.copy(
            text = value,
            dirty = value != current.original,
            revision = current.revision + 1,
            selection = null,
            proposal = null,
            proposing = false,
        )
    }

    fun save() {
        val current = _state.value
        if (current.loading || current.saving) return
        val artifact = current.artifact ?: return
        if (!current.dirty) {
            _state.value = current.copy(message = "没有改动")
            return
        }
        _state.value = current.copy(saving = true, error = null, message = null)
        viewModelScope.launch {
            // [P4-workflow-fix] 结果必须区分三种，不能用"error 为 null"来猜：
            //  - Saved     更新已落盘底稿；保存期间的新输入仍留在编辑器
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
                    baseSha256 = result.sha256,
                    original = current.text,
                    dirty = _state.value.text != current.text,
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
        }
    }

    /** 保存的三态结果。见 [save] 的注释。 */
    private sealed interface SaveOutcome {
        data class Saved(val message: String, val sha256: String) : SaveOutcome
        /** 策略拒绝：草稿必须保留。 */
        data class Refused(val message: String) : SaveOutcome
        data class Failed(val message: String) : SaveOutcome
    }

    private suspend fun saveNow(current: UiState, artifact: ArtifactEntity): SaveOutcome {
        val file = center.resolveFile(sessionId, artifact)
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
            SaveOutcome.Saved("已保存（新版本已登记）", blobs.sha256(bytes))
        } else {
            AppLogger.warning(TAG, "version record failed after save: $recordError")
            SaveOutcome.Saved("已保存（版本记录失败：$recordError）", blobs.sha256(bytes))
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