package com.openminis.app.ui.subagent

import com.openminis.app.tools.SubagentRunRegistry
import kotlinx.coroutines.flow.StateFlow

/**
 * [T-subagent-ui] Bridge between the per-chat [ChatViewModel.subagentRunRegistry]
 * and the nav-level [SubagentDetailScreen] route.
 *
 * The route lives in AppNavigation, which has no ChatViewModel reference
 * (each chat owns one VM keyed by ChatViewModelStore). Rather than threading
 * the live state through NavBackStackEntry arguments (would serialize the
 * whole stream), ChatScreen publishes its registry's runs StateFlow here —
 * the flow object is stable for the VM's lifetime — and the detail page
 * collects it directly. Updates keep flowing while the detail page is on
 * top because the VM outlives the NavBackStackEntry (it is released only
 * when the session is deleted, see SessionListViewModel).
 *
 * This mirrors the existing FilePreviewHolder pattern in AppNavigation
 * (stash reference → navigate → screen reads holder).
 */
object ChatSubagentRunsHolder {
    @Volatile
    var currentRuns: StateFlow<List<SubagentRunRegistry.Run>>? = null

    /**
     * [T-subagent-user-cancel] User-facing cancel, published the same way as
     * [currentRuns] and for the same reason: the detail page is a nav-level
     * route with no ViewModel reference.
     *
     * WHY THE HOLDER CARRIES AN ACTION, not just state: until this existed the
     * UI had no way to stop a run at all — the detail page offered only "back"
     * and the pill only "open". Every cancellation went through the model
     * calling cancel_subagents, which meant a user watching a detached
     * research run burn tokens had to TYPE a request into the chat and hope
     * the model complied. Detached runs are explicitly "nobody is watching"
     * background work, so this was the one case where a manual override
     * matters most and existed least.
     *
     * Held as a plain lambda (not a VM reference) so the nav layer stays
     * decoupled; null when no chat is mounted.
     */
    @Volatile
    var cancelRun: ((String) -> Unit)? = null

    /**
     * [P4-workflow] 工作流执行一步的能力，由 ChatScreen 在组合时登记。
     *
     * 和 [cancelRun] 同一个理由：运行页是 nav 层路由，拿不到 ChatViewModel。
     * 但它需要**真正的** SubagentRunner 才能执行步骤 —— 那套装配在
     * ChatViewModel 里已经有一份，再装一份等于复制最易错的部分。
     *
     * [P4-workflow-fix] 签名改成 **suspend**，并且返回 ToolExecutionResult 的
     * 成功位。原来是同步 `(...) -> Boolean` + 内部 `launch`，有两个致命后果：
     *
     *  1. `launch` 立刻返回，`SubagentStepExecutor` 马上读 registry，run 还没
     *     注册 → `missingRun()` → 每一步恒 FAILED，验收器一次都不跑；
     *  2. 派发用的 `rememberCoroutineScope()` 属于 ChatScreen，而"执行一步"
     *     必须先离开 ChatScreen 进运行页 —— scope 早已取消，`launch` 返回
     *     但 body 根本不执行（实测 bodyExecuted=false）。
     *
     * 现在由调用方在自己的 scope 里 await 完整执行（executeSpawnAgent 在
     * run_until=done 下本来就是挂起到 run 结束的）。
     */
    @Volatile
    var workflowStepRunner: (suspend (
        ownerSessionId: String,
        argsJson: String,
        blockId: String,
    ) -> Boolean)? = null

    /** Publish the cancel action alongside the runs. */
    fun push(
        runs: StateFlow<List<SubagentRunRegistry.Run>>,
        onCancel: ((String) -> Unit)? = null,
        detachedIds: (() -> Set<String>)? = null,
        /**
         * [T-subagent-ask-user] The chat's pending `ask_user` requests and the
         * two actions that resolve them. A child asking a question renders in
         * the chat dialog; when the user is watching the run on the detail
         * page (a nav-level route, so the ChatScreen is not composed), that
         * page renders the SAME dialog from this flow. Published as a flow +
         * two lambdas for the same reason as [cancelRun]: the nav layer holds
         * no ViewModel reference.
         */
        asks: StateFlow<List<com.openminis.app.tools.AskUserRequest>>? = null,
        onAnswerAskUser: ((String, Int, String?) -> Unit)? = null,
        onDismissAskUser: ((String) -> Unit)? = null,
        /** [batch3-user-controls] See [steerRun]. Returns the user-facing feedback line. */
        onSteer: ((String, String) -> String)? = null,
        /** [batch3-user-controls] See [extendRun]. */
        onExtend: ((String) -> String)? = null,
        /** [batch3-user-controls] See [resumeRun]. */
        onResume: ((String) -> String)? = null,
        /** [feat/subagent-retry] Spawn a FRESH run of the same task — not a
         * continuation of the old workspace. Distinct from resumeRun which
         * reuses the previous run's directory. */
        onRetry: ((String) -> String)? = null,
    ) {
        currentRuns = runs
        cancelRun = onCancel
        detachedRunIds = detachedIds
        askUserRequests = asks
        answerAskUser = onAnswerAskUser
        dismissAskUser = onDismissAskUser
        steerRun = onSteer
        extendRun = onExtend
        resumeRun = onResume
        retryRun = onRetry
    }

    /** [T-subagent-ask-user] See [push]. */
    @Volatile
    var askUserRequests: StateFlow<List<com.openminis.app.tools.AskUserRequest>>? = null
    @Volatile
    var answerAskUser: ((String, Int, String?) -> Unit)? = null
    @Volatile
    var dismissAskUser: ((String) -> Unit)? = null

    /**
     * [batch3-user-controls] Direct user actions from the detail page —
     * published exactly like [cancelRun] because that route has no VM
     * reference.
     *
     *  - [steerRun]: queue a course correction (same mailbox as the model's
     *    steer_subagent tool);
     *  - [extendRun]: add wall-clock budget to a live run (user-only action);
     *  - [resumeRun]: spawn a detached continuation of a finished run.
     *
     * Null when no chat is mounted; the page then hides the affordances
     * instead of offering dead buttons.
     */
    @Volatile
    var steerRun: ((String, String) -> String)? = null
    @Volatile
    var extendRun: ((String) -> String)? = null
    @Volatile
    var resumeRun: ((String) -> String)? = null

    /**
     * [feat/subagent-retry] Spawn a FRESH run (new runId, new workspace)
     * with the same skill + query as the source run. Opposite of
     * [resumeRun] which CONTINUES the old workspace. Null when no chat is
     * mounted; the page hides the affordance rather than offering a dead
     * button.
     */
    @Volatile
    var retryRun: ((String) -> String)? = null

    /** Clear everything (chat torn down) so no stale action outlives its VM. */
    fun clear() {
        currentRuns = null
        cancelRun = null
        detachedRunIds = null
        askUserRequests = null
        answerAskUser = null
        dismissAskUser = null
        steerRun = null
        extendRun = null
        resumeRun = null
        retryRun = null
    }

    /**
     * [T-subagent-user-cancel] Which runs are DETACHED, published alongside
     * the cancel action so the detail page can decide whether a Stop button is
     * meaningful. Supplied by the chat layer (it owns the orchestration
     * registry); a run absent from the set — or a null set, i.e. no chat
     * mounted — is treated as non-detached, which hides the button rather
     * than offering an action that would be refused.
     */
    @Volatile
    var detachedRunIds: (() -> Set<String>)? = null

    /** True when [runId] is a detached run the user can stop. */
    fun isDetached(runId: String): Boolean =
        detachedRunIds?.invoke()?.contains(runId) == true
}
