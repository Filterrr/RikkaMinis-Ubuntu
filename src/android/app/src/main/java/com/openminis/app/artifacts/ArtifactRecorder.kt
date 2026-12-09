package com.openminis.app.artifacts

import android.content.Context
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.sandbox.PRootKernel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * [P0-artifacts] 工具写入的成果登记入口（Android 侧）。
 *
 * 这是 A 级来源：只接受 `FileWriteTool` / `FileEditTool` / `ApplyPatchTool`
 * **提交成功之后**传进来的 before/after 字节。三条纪律，别改：
 *
 *  1. **失败不反噬主操作**。登记挂了只是少了版本记录，绝不能把"文件已经
 *     写成功"变成工具报错 —— 那会让模型以为没写成，重试一遍就是重复副作用。
 *  2. **只登记受管根内的路径**。`/root`、`/var/minis/shared`、挂载目录一律
 *     跳过：它们不属于本会话 workspace，登记了也无法用会话边界保证安全。
 *  3. **不信任调用方给的相对路径**。会话根 = `filesDir/minis-sessions/<sid>/
 *     workspace`，相对路径必须由 host 文件真实路径反推，且 canonical 校验。
 *
 * 登记是异步的（IO 线程），调用点不需要 suspend。P0 没有 UI 依赖，P1 的
 * 成果列表通过 DAO 的 Flow 自动刷新。
 */
object ArtifactRecorder {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** `filesDir/artifacts` —— 和备份暂存区分开，生命周期独立。 */
    fun blobRoot(context: Context): File = File(context.filesDir, "artifacts")

    /**
     * 会话 workspace 根。故意**不**复用 `resolveSessionHostPath` 的 session
     * base 拼接之外的逻辑：这里要的是根，不是某个 Linux 路径。
     */
    fun sessionWorkspaceRoot(context: Context, sessionId: String): File =
        File(context.filesDir, "minis-sessions/$sessionId/workspace")

    /**
     * 把 host 文件换算成受管根内的相对路径；不在根内返回 null。
     * `rootKind` 目前只支持 SESSION_WORKSPACE（项目根 P2 再接）。
     */
    fun relativeInSession(context: Context, sessionId: String, hostFile: File): String? {
        val root = sessionWorkspaceRoot(context, sessionId)
        val rootCanonical = try {
            root.canonicalFile
        } catch (e: Exception) {
            return null
        }
        val fileCanonical = try {
            hostFile.canonicalFile
        } catch (e: Exception) {
            return null
        }
        val prefix = rootCanonical.path + File.separator
        if (!fileCanonical.path.startsWith(prefix)) return null
        return fileCanonical.path.removePrefix(prefix).replace(File.separatorChar, '/')
    }

    /**
     * 工具写成功后调用。`before` 为 null 表示新建。`after` 必须是本次真正
     * 写进文件的字节（调用方从 commit 的 Change 里拿），不是事后回读。
     */
    fun recordToolWrite(
        context: Context,
        sessionId: String,
        linuxPath: String,
        before: ByteArray?,
        after: ByteArray,
        runId: String? = null,
    ) {
        val appContext = context.applicationContext
        scope.launch {
            try {
                val host = PRootKernel.resolveSessionHostPath(sessionId, linuxPath, appContext)
                    ?: return@launch
                val relPath = relativeInSession(appContext, sessionId, host) ?: return@launch
                val dao = AppDatabase.getInstance(appContext).artifactDao()
                val repo = ArtifactRepository(
                    dao,
                    ArtifactBlobStore(blobRoot(appContext)),
                )
                repo.recordToolWrite(
                    sessionId = sessionId,
                    projectId = null,
                    rootKind = ArtifactRootKind.SESSION_WORKSPACE,
                    relPath = relPath,
                    before = before,
                    after = after,
                    runId = runId,
                )
            } catch (e: Exception) {
                // 只记日志语义：不抛、不重试、不影响工具结果。
                android.util.Log.w("ArtifactRecorder", "record failed for $linuxPath: ${e.message}")
            }
        }
    }
}
