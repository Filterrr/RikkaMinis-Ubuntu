package audit

import com.openminis.app.MinisApp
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
    db.sql.close()
    dir.deleteRecursively()
    println("Workflow P1 regression scenarios completed. Real ViewModel/DAO SQL; isolated executor, no device UI.")
}
