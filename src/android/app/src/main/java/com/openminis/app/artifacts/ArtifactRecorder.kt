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

    /** 全局项目根目录（host）：`filesDir/minis-global/projects`。 */
    fun globalProjectsRoot(context: Context): File =
        File(context.filesDir, com.openminis.app.project.ProjectPolicy.GLOBAL_PROJECTS_SUBDIR)

    /**
     * [P2-project-space-fix] 把 host 文件换算成"受管根 + 相对路径"。
     *
     * 为什么需要这个：项目根是**全局**目录（跨会话共享），工具往
     * `/var/minis/projects/<id>/x.md` 写的时候，文件不在会话 workspace 里。
     * 原来只认会话根，于是项目里所有产物都被静默丢弃 —— 成果中心永远看不到
     * 项目产出。
     *
     * 先试会话根，再试项目根；都不在返回 null（挂载目录/shared 不登记）。
     */
    fun locateManaged(context: Context, sessionId: String, hostFile: File): Located? {
        relativeInSession(context, sessionId, hostFile)?.let {
            return Located(ArtifactRootKind.SESSION_WORKSPACE, it)
        }
        val projectsRoot = try {
            globalProjectsRoot(context).canonicalFile
        } catch (e: Exception) {
            return null
        }
        val fileCanonical = try {
            hostFile.canonicalFile
        } catch (e: Exception) {
            return null
        }
        val prefix = projectsRoot.path + File.separator
        if (!fileCanonical.path.startsWith(prefix)) return null
        val rel = fileCanonical.path.removePrefix(prefix).replace(File.separatorChar, '/')
        // 相对路径的第一段就是项目 id。
        return Located(ArtifactRootKind.PROJECT_ROOT, rel)
    }

    /** [locateManaged] 的结果：受管根种类 + 相对路径。 */
    data class Located(val rootKind: ArtifactRootKind, val relPath: String)

    /**
     * 把 host 文件换算成受管根内的相对路径；不在根内返回 null。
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
                // [P2-project-space-fix] 会话根之外还要认全局项目根。
                val located = locateManaged(appContext, sessionId, host) ?: return@launch
                val dao = AppDatabase.getInstance(appContext).artifactDao()
                val repo = ArtifactRepository(
                    dao,
                    ArtifactBlobStore(blobRoot(appContext)),
                )
                repo.recordToolWrite(
                    sessionId = sessionId,
                    // 项目根下的产物把第一段当 projectId（目录名就是 id）。
                    projectId = if (located.rootKind == ArtifactRootKind.PROJECT_ROOT) {
                        located.relPath.substringBefore('/')
                    } else {
                        null
                    },
                    rootKind = located.rootKind,
                    relPath = located.relPath,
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
