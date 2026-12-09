package com.openminis.app.artifacts

/**
 * [P0-artifacts] 成果状态与枚举。全部持久化枚举都走这里的手写解析，
 * **不用 `valueOf`**：旧包/未来的新枚举值落到老代码上必须降级成"未知"，
 * 不能抛 IllegalArgumentException 把整个成果列表炸掉（scan gate 也会红）。
 *
 * 状态语义，谁都不能乱标：
 *  - VERIFIED   有本次写入的 before/after 字节哈希（工具写、用户编辑保存）
 *  - UNVERIFIED 只登记了路径存在（子代理自报、导入登记），内容没被本进程确认
 *  - PARTIAL    扫描预算用完 / 有路径读失败，清单不完整
 *  - EXPIRED    blob 没落盘（超限、读失败），元数据在但内容不可取
 */
enum class ArtifactState(val wire: String) {
    VERIFIED("VERIFIED"),
    UNVERIFIED("UNVERIFIED"),
    PARTIAL("PARTIAL"),
    EXPIRED("EXPIRED");

    companion object {
        /** 未知值一律降级成 UNVERIFIED —— 宁可少标可信，不可假报可信。 */
        fun fromWire(raw: String?): ArtifactState =
            when (raw?.trim()?.uppercase()) {
                "VERIFIED" -> VERIFIED
                "PARTIAL" -> PARTIAL
                "EXPIRED" -> EXPIRED
                else -> UNVERIFIED
            }
    }
}

/** 变更类型。diff 侧只会产出 ADD / MODIFY / DELETE，绝不猜重命名。 */
enum class ArtifactChangeKind(val wire: String) {
    ADD("ADD"),
    MODIFY("MODIFY"),
    DELETE("DELETE"),
    /** 保留给显式观测到 rename 的来源；v1 的 diff 不会产出它。 */
    RENAME_AS_ADD_DELETE("RENAME_AS_ADD_DELETE");

    companion object {
        fun fromWire(raw: String?): ArtifactChangeKind =
            when (raw?.trim()?.uppercase()) {
                "ADD" -> ADD
                "MODIFY" -> MODIFY
                "DELETE" -> DELETE
                "RENAME_AS_ADD_DELETE" -> RENAME_AS_ADD_DELETE
                else -> MODIFY
            }
    }
}

/** 变更集的完整度。PARTIAL 是**诚实**结论，不是错误：范围/预算不够就要说出来。 */
enum class ArtifactCompleteness(val wire: String) {
    COMPLETE("COMPLETE"),
    PARTIAL("PARTIAL"),
    FAILED("FAILED");

    companion object {
        fun fromWire(raw: String?): ArtifactCompleteness =
            when (raw?.trim()?.uppercase()) {
                "COMPLETE" -> COMPLETE
                "FAILED" -> FAILED
                else -> PARTIAL
            }
    }
}

/** 谁把这条版本/变更集写进来的。未知来源降级成 SCAN_DIFF（最不可信的那档）。 */
enum class ArtifactSource(val wire: String) {
    TOOL_WRITE("TOOL_WRITE"),
    SUBAGENT_REGISTER("SUBAGENT_REGISTER"),
    SCAN_DIFF("SCAN_DIFF"),
    USER_EDIT("USER_EDIT"),
    ROLLBACK("ROLLBACK");

    companion object {
        fun fromWire(raw: String?): ArtifactSource =
            when (raw?.trim()?.uppercase()) {
                "TOOL_WRITE" -> TOOL_WRITE
                "SUBAGENT_REGISTER" -> SUBAGENT_REGISTER
                "USER_EDIT" -> USER_EDIT
                "ROLLBACK" -> ROLLBACK
                else -> SCAN_DIFF
            }
    }
}

/** 受管根的种类。会话 workspace 是默认；项目根是 workspace/projects/<id>。 */
enum class ArtifactRootKind(val wire: String) {
    SESSION_WORKSPACE("SESSION_WORKSPACE"),
    PROJECT_ROOT("PROJECT_ROOT");

    companion object {
        fun fromWire(raw: String?): ArtifactRootKind =
            when (raw?.trim()?.uppercase()) {
                "PROJECT_ROOT" -> PROJECT_ROOT
                else -> SESSION_WORKSPACE
            }
    }
}

/**
 * 版本链规划（纯逻辑，无 IO）。调用方给出当前 head 和期望的父版本，
 * 这里只回答三件事：能不能追加、序号是多少、内容没变要不要复用。
 *
 * 为什么必须显式给 parent：编辑画布保存时用的是 base_sha256，回滚用旧
 * 版本；如果允许"不看父版本直接追加"，两路并发写就会把一条历史链拆成
 * 两条各说各话的链，UI 上看起来版本连续，实际早就分叉了。
 */
object ArtifactVersionPlanner {

    data class Head(val id: String, val seq: Int, val sha256: String)

    sealed interface Decision {
        /** 追加新版本；parentId 为空 = 首版本。 */
        data class Append(val seq: Int, val parentId: String?) : Decision
        /** 内容与 head 完全相同：不重复落库，直接复用 head。 */
        data class Reuse(val head: Head) : Decision
        /** 期望父版本与当前 head 不符：拒绝写，调用方必须重新读最新版本。 */
        data class Conflict(val reason: String) : Decision
    }

    fun plan(head: Head?, parentVersionId: String?, newSha256: String): Decision {
        if (head == null) {
            if (parentVersionId != null) {
                return Decision.Conflict("first version must not declare a parent")
            }
            return Decision.Append(seq = 1, parentId = null)
        }
        if (parentVersionId != head.id) {
            return Decision.Conflict(
                "version chain moved: expected parent=${parentVersionId ?: "<none>"} head=${head.id}",
            )
        }
        if (head.sha256.equals(newSha256, ignoreCase = true)) {
            return Decision.Reuse(head)
        }
        if (head.seq < 1) {
            return Decision.Conflict("stored head has invalid seq=${head.seq}")
        }
        return Decision.Append(seq = head.seq + 1, parentId = head.id)
    }
}
