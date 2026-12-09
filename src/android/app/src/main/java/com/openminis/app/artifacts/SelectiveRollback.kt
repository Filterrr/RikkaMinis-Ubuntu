package com.openminis.app.artifacts

import java.io.File

/**
 * [P0-artifacts] 单文件回滚的决策层 —— 纯 JVM，无 IO。
 *
 * 回滚是**破坏性**操作，这里把所有拒绝理由集中成一个纯函数，让测试能
 * 穷举，UI 只是渲染结论。三条铁律：
 *
 *  1. **当前文件必须还是用户以为的那个**。`expected_current_sha` 为空 =
 *     调用方没读当前状态，直接拒绝，不许"顺手覆盖"。
 *  2. **目标版本内容必须可读**。版本状态 EXPIRED / blob 缺失 = 回不去，
 *     明确报错，不许假装成功。
 *  3. **目标路径必须是普通文件、在根内**。符号链接/目录/越界一律拒绝。
 */
object SelectiveRollback {

    enum class Verdict {
        /** 可以执行。 */
        ALLOW,
        /** 目标文件当前不存在，正常（恢复被删文件）。 */
        ALLOW_CREATE,
        /** 当前哈希不匹配：有人在打开之后改过它。 */
        CONFLICT,
        /** 目标版本内容不可用（blob 缺失/EXPIRED）。 */
        CONTENT_UNAVAILABLE,
        /** 路径非法：穿越、链接、目录、越界。 */
        UNSAFE_PATH,
        /** 调用方没提供当前状态，拒绝盲写。 */
        MISSING_PRECONDITION,
        /** 会话仍在写：拒绝破坏性操作。 */
        SESSION_BUSY,
    }

    data class Request(
        /** 回滚前调用方读到的当前文件哈希；文件不存在时传 ABSENT 哨兵。 */
        val expectedCurrentSha: String?,
        /** 目标版本声明的哈希，必须有。 */
        val targetSha: String?,
        /** 目标版本内容是否在 blob 库里可读。 */
        val targetContentAvailable: Boolean,
        /** 目标路径当前是否符号链接/目录/越界。 */
        val pathSafe: Boolean,
        /** 同一会话是否有活跃写者（主 agent / 子代理 / 终端 / 后台 job）。 */
        val sessionBusy: Boolean,
    ) {
        companion object {
            /** "文件不存在"的显式哨兵；和 null（未提供）严格区分。 */
            const val ABSENT = "<absent>"
        }
    }

    data class Decision(val verdict: Verdict, val reason: String)

    fun decide(request: Request): Decision {
        if (!request.pathSafe) {
            return Decision(Verdict.UNSAFE_PATH, "target path is not a safe regular file inside the managed root")
        }
        if (request.sessionBusy) {
            return Decision(Verdict.SESSION_BUSY, "session still has active writers; stop them before rolling back")
        }
        val targetSha = request.targetSha?.trim()?.lowercase()
        if (targetSha == null || !isSha256(targetSha)) {
            return Decision(Verdict.CONTENT_UNAVAILABLE, "target version has no valid sha256")
        }
        if (!request.targetContentAvailable) {
            return Decision(
                Verdict.CONTENT_UNAVAILABLE,
                "target version content is not stored (EXPIRED/UNVERIFIED); cannot restore",
            )
        }
        val expected = request.expectedCurrentSha?.trim()?.lowercase()
        if (expected == null) {
            return Decision(Verdict.MISSING_PRECONDITION, "expected current sha256 is required for rollback")
        }
        if (expected == Request.ABSENT) {
            return Decision(Verdict.ALLOW_CREATE, "file is absent; restore will create it")
        }
        if (!isSha256(expected)) {
            return Decision(Verdict.MISSING_PRECONDITION, "expected current sha256 is malformed")
        }
        if (expected == targetSha) {
            return Decision(Verdict.ALLOW, "file already equals target content")
        }
        return Decision(Verdict.ALLOW, "rollback allowed")
    }

    /**
     * 实际执行前再核一次当前文件哈希。UI 层的第一次检查挡不住竞态：
     * 打开弹窗之后终端还能改文件，所以执行路径必须重新算。
     */
    fun verifyCurrent(file: File, expectedCurrentSha: String): Boolean {
        val expected = expectedCurrentSha.trim().lowercase()
        if (expected == Request.ABSENT) {
            return !file.exists()
        }
        if (!file.isFile) return false
        val actual = ArtifactTreeScan.hashOf(file) ?: return false
        return actual.equals(expected, ignoreCase = true)
    }

    fun isSha256(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
}
