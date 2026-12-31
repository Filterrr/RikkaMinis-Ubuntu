package audit

import com.openminis.app.MinisApp
import com.openminis.app.artifacts.ArtifactBlobStore
import com.openminis.app.artifacts.ArtifactRecorder
import com.openminis.app.data.db.*
import com.openminis.app.ui.workflow.*
import com.openminis.app.workflow.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.nio.file.Files
import java.util.UUID

private suspend fun WorkflowRunViewModel.awaitState(predicate: (WorkflowRunViewModel.UiState) -> Boolean) =
    withTimeout(9000) { state.first { !it.loading && !it.busy && predicate(it) } }

fun main() = runBlocking {
    val dir = Files.createTempDirectory("p1-workflow").toFile()
    val app = MinisApp(dir)
    val db = AppDatabase.getInstance(app)
    val dao = db.workflowDao()
    val store = WorkflowTemplateStore(app, dao)
    val sid = "workflow"
    val root = ArtifactRecorder.sessionWorkspaceRoot(app, sid).apply { mkdirs() }
    var calls = 0
    val pause = CompletableDeferred<Unit>()
    val executing = CompletableDeferred<Unit>()
    val executor = object : StepExecutor {
        override suspend fun execute(step: WorkflowModel.Step, query: String, runId: String, attemptNo: Int): StepExecutor.Result {
            calls++
            if (query == "pause") { executing.complete(Unit); pause.await() }
            return StepExecutor.Result("child-$calls", true)
        }
    }
    suspend fun start(def: WorkflowModel.Definition): Pair<String, WorkflowRunViewModel> {
        val template = (store.create("template-${UUID.randomUUID()}", null, def) as WorkflowTemplateStore.Result.Ok).value
        val detail = WorkflowTemplateDetailViewModel(app, template.id)
        withTimeout(5000) { detail.state.first { !it.loading } }
        val started = CompletableDeferred<String>()
        detail.startRun(sid, null) { started.complete(it) }
        val rid = withTimeout(5000) { started.await() }
        return rid to WorkflowRunViewModel(app, rid) { executor }
    }
    val def = WorkflowModel.Definition(listOf(
        WorkflowModel.Step("first", "first", "pause"),
        WorkflowModel.Step("second", "second", "next"),
        WorkflowModel.Step("review", "review", "approve", manual = true),
    ))
    val (rid, vm) = start(def)
    val initial = vm.awaitState { it.steps.size == 3 }
    check(initial.steps.all { it.execution == WorkflowModel.RunState.PENDING && it.attempts == 0 })
    check((initial.next as WorkflowModel.Advance.Next).step.id == "first")
    println("PASS new database run exposes first pending step as executable")
    vm.advanceOneStep()
    check(vm.state.value.busy)
    withTimeout(5000) { executing.await() }
    vm.advanceOneStep()
    pause.complete(Unit)
    val second = vm.awaitState { (it.next as? WorkflowModel.Advance.Next)?.step?.id == "second" }
    check(calls == 1 && second.steps[0].attempts == 1)
    println("PASS execute entry uses same initial-step decision and duplicate clicks do not rerun it")
    vm.advanceOneStep()
    vm.awaitState { it.next is WorkflowModel.Advance.WaitUser }
    check(calls == 2)
    vm.approveManual("review")
    val done = vm.awaitState { it.next == WorkflowModel.Advance.Done }
    check(done.run!!.state == "SUCCEEDED" && done.run.finishedAt != null)
    check(dao.getRun(rid)!!.state == "SUCCEEDED")
    vm.advanceOneStep()
    check(calls == 2)
    println("PASS pending next step and manual confirmation reach persisted terminal success")

    val check = AcceptanceEngine.Check("contains", AcceptanceEngine.Kind.TEXT_CONTAINS, "required", "out.txt")
    File(root, "out.txt").writeText("wrong")
    val (failedId, failing) = start(WorkflowModel.Definition(listOf(
        WorkflowModel.Step("check", "check", "run", checks = listOf(check)),
        WorkflowModel.Step("must-not-run", "must-not-run", "later"),
    )))
    failing.awaitState { it.next is WorkflowModel.Advance.Next }
    val before = calls
    failing.advanceOneStep()
    val failed = failing.awaitState { it.run?.state == "FAILED" }
    check(failed.next is WorkflowModel.Advance.Blocked && calls == before + 1)
    check(dao.attempts(failedId).size == 1 && dao.results(failedId).single().verdict == "FAIL")
    failing.advanceOneStep()
    check(calls == before + 1)
    println("PASS execution success with acceptance failure remains blocked and cannot execute downstream")

    val (optionalId, optional) = start(WorkflowModel.Definition(listOf(
        WorkflowModel.Step("optional", "optional", "run", checks = listOf(check), required = false),
        WorkflowModel.Step("final", "final", "run"),
    )))
    optional.awaitState { it.next is WorkflowModel.Advance.Next }
    optional.advanceOneStep()
    optional.awaitState { (it.next as? WorkflowModel.Advance.Next)?.step?.id == "final" }
    optional.advanceOneStep()
    optional.awaitState { it.run?.state == "SUCCEEDED" }
    check(dao.attempts(optionalId).size == 2)
    println("PASS optional failed checks do not strand subsequent pending steps")

    // [P2-workflow-input] 缺参数必须拒绝启动，run 不能落库。
    val paramDef = WorkflowModel.Definition(
        listOf(WorkflowModel.Step("research", "research", "研究 {{topic}}")),
        params = listOf("topic"),
    )
    val paramTemplate = (store.create("param-${UUID.randomUUID()}", null, paramDef) as WorkflowTemplateStore.Result.Ok).value
    val paramDetail = WorkflowTemplateDetailViewModel(app, paramTemplate.id)
    withTimeout(5000) { paramDetail.state.first { !it.loading } }
    val runsBefore = dao.runsForSession(sid).size
    val started = CompletableDeferred<String>()
    paramDetail.startRun(sid, null) { started.complete(it) }
    val missingError = withTimeout(5000) { paramDetail.state.first { it.error != null } }.error!!
    check(dao.runsForSession(sid).size == runsBefore && !started.isCompleted)
    check(missingError.contains("topic"))
    println("PASS starting without a declared parameter is refused and creates no run")
    paramDetail.startRun(sid, """{"topic":"机器人"}""") { started.complete(it) }
    val paramRunId = withTimeout(5000) { started.await() }
    check(workflowParams(dao.getRun(paramRunId)!!.paramsJson) == mapOf("topic" to "机器人"))
    println("PASS supplied parameters are persisted with the run")

    // [P2-workflow-file] file_exists 读本次产物，不读会话根同名旧文件。
    val fileRoot = ArtifactRecorder.sessionWorkspaceRoot(app, "file-sid").apply { mkdirs() }
    File(fileRoot, "notes.md").writeText("stale-root-file")
    val childFile = File(fileRoot, "subagents/child/notes.md").apply {
        parentFile.mkdirs()
        writeText("fresh")
    }
    val blobRoot = ArtifactBlobStore(ArtifactRecorder.blobRoot(app))
    val freshSha = blobRoot.sha256(childFile)
    val existsCheck = AcceptanceEngine.Check("exists", AcceptanceEngine.Kind.FILE_EXISTS, "", "notes.md")
    val step = WorkflowModel.Step("notes", "notes", "write notes", checks = listOf(existsCheck))
    val fileRunner = WorkflowRunner(
        definition = WorkflowModel.Definition(listOf(step)),
        executor = object : StepExecutor {
            override suspend fun execute(step: WorkflowModel.Step, query: String, runId: String, attemptNo: Int) =
                StepExecutor.Result("child", true, artifacts = listOf(StepExecutor.Artifact("notes.md", freshSha, childFile.length())))
        },
        readArtifact = { sha -> blobRoot.read(sha) },
        managedRoot = fileRoot,
        subagentRoot = { id -> id?.let { File(fileRoot, "subagents/$it") } },
        resolveArtifacts = { list -> list.map { StepExecutor.Artifact(it, freshSha, childFile.length()) } },
    )
    blobRoot.storeFile(childFile)
    val outcome = fileRunner.runStep(step, emptyMap(), "run", 1).report!!.outcomes.single()
    check(outcome.verdict == AcceptanceEngine.Verdict.PASS && outcome.evidenceSha256 == freshSha)
    println("PASS file_exists reads this attempt's artifact instead of a stale root file")
    val cmd = AcceptanceEngine.Check("cmd", AcceptanceEngine.Kind.COMMAND_EXIT, "nonempty", "out.txt")
    val (cmdId, gate) = start(WorkflowModel.Definition(listOf(
        WorkflowModel.Step("command", "command", "run", checks = listOf(cmd)),
    )))
    gate.awaitState { it.next is WorkflowModel.Advance.Next }
    val previousCalls = calls
    gate.advanceOneStep()
    gate.awaitState { it.commandApproval != null }
    gate.answerCommandApproval(false)
    check(calls == previousCalls && dao.attempts(cmdId).isEmpty())
    gate.advanceOneStep()
    gate.awaitState { it.commandApproval != null }
    check(calls == previousCalls && dao.attempts(cmdId).isEmpty())
    // This fixture has no Android toybox or cache. A missing binary must not be a PASS.
    val committing = CompletableDeferred<Unit>()
    val release = java.util.concurrent.CountDownLatch(1)
    db.beforeFailedRun = {
        committing.complete(Unit)
        check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
    }
    try {
        gate.answerCommandApproval(true)
        withTimeout(5000) { committing.await() }
        check(gate.state.value.busy) { "Terminal update is pending but the UI is already idle" }
        gate.refresh()
        gate.advanceOneStep()
        check(gate.state.value.busy && !gate.state.value.loading && gate.state.value.commandApproval == null)
    } finally {
        db.beforeFailedRun = null
        release.countDown()
    }
    val terminal = gate.awaitState { it.run?.state == "FAILED" }
    check(terminal.next is WorkflowModel.Advance.Blocked && terminal.run!!.finishedAt != null)
    check(dao.getRun(cmdId)!!.state == "FAILED" && dao.attempts(cmdId).size == 1)
    println("PASS terminal write remains busy until persisted; refresh and duplicate clicks cannot race it")
    check(calls == previousCalls + 1 && dao.results(cmdId).single().verdict == "ERROR")
    println("PASS command checks require fresh approval, cancel writes nothing and missing utilities block the run")
    db.sql.close()
    dir.deleteRecursively()
    println("Workflow P1 regression scenarios completed. Real ViewModel/DAO SQL; isolated executor, no device UI.")
}
