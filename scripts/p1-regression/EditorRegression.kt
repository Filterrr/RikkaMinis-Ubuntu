package audit

import com.openminis.app.MinisApp
import com.openminis.app.artifacts.*
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.sandbox.offload.ProviderExecutionGateway as Gateway
import com.openminis.app.ui.artifacts.EditCanvasViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

private suspend fun EditCanvasViewModel.ready() = withTimeout(9000) { state.first { !it.loading && !it.saving } }
private suspend fun reply() = withTimeout(9000) { Gateway.requests.receive() }
private suspend fun EditCanvasViewModel.proposed() = withTimeout(9000) { state.first { it.proposal != null } }
private fun pass(name: String) = println("PASS $name")

fun main() = runBlocking {
    val dir = Files.createTempDirectory("p1-editor").toFile()
    val app = MinisApp(dir)
    val db = AppDatabase.getInstance(app)
    val blobs = ArtifactBlobStore(ArtifactRecorder.blobRoot(app))
    val center = ArtifactCenter(app, db.artifactDao(), blobs)
    val sid = "editor"
    val root = center.workspaceRoot(sid).apply { mkdirs() }
    val file = File(root, "doc.txt").apply { writeText("AAA BBB") }
    center.scanNow(sid)
    val id = db.artifactDao().findArtifact(sid, "doc.txt")!!.id
    suspend fun editor() = EditCanvasViewModel(app, sid, id).also { it.ready() }

    val save = editor()
    save.updateText("saved-A")
    db.pauseVersion = true
    save.save()
    check(save.state.value.saving)
    check(db.inserting.await(5, TimeUnit.SECONDS))
    save.updateText("saved-A + typed-B")
    save.save() // duplicate clicks must not enqueue a second write
    save.load() // a reload while saving must not overwrite the editor
    db.resume.countDown()
    val first = save.ready()
    db.pauseVersion = false
    check(file.readText() == "saved-A")
    check(first.text == "saved-A + typed-B" && first.original == "saved-A" && first.dirty)
    check(first.baseSha256 == blobs.sha256(file))
    check(db.artifactDao().versionsDesc(id).size == 2)
    pass("save keeps input typed while version registration is paused and rejects duplicate saves")
    save.save()
    val second = save.ready()
    check(file.readText() == "saved-A + typed-B" && !second.dirty)
    check(second.baseSha256 == blobs.sha256(file) && second.original == second.text)
    pass("next save commits remaining input against the new base")

    val conflict = editor()
    conflict.updateText("local draft")
    file.writeText("external writer")
    conflict.save()
    val refused = conflict.ready()
    check(refused.dirty && refused.text == "local draft" && file.readText() == "external writer")
    pass("stale base refuses writes and keeps draft")

    file.writeText("AAA BBB")
    val rewrite = editor()
    rewrite.updateSelection(0, 3)
    rewrite.requestRewrite("shorten")
    val request = reply()
    check(request.query.endsWith("AAA"))
    rewrite.updateSelection(4, 7)
    request.response.complete("XXX")
    val candidate = rewrite.proposed().proposal!!
    check(candidate.range == 0..2 && candidate.original == "AAA" && candidate.preview == "XXX BBB")
    rewrite.acceptProposal()
    check(rewrite.state.value.text == "XXX BBB")
    pass("async rewrite keeps request selection when cursor moves")

    rewrite.updateText("AAA BBB")
    rewrite.updateSelection(4, 7)
    rewrite.proposeReplacement("YYY", "rewrite")
    val old = rewrite.state.value.proposal!!
    check(old.original == "BBB")
    rewrite.updateText("A")
    check(rewrite.state.value.proposal == null && rewrite.state.value.selection == null)
    // A captured Compose render snapshot remains safe after a shorter document is emitted.
    check(old.original == "BBB")
    rewrite.acceptProposal()
    check(rewrite.state.value.text == "A")
    pass("shortening text clears candidate and old preview uses immutable original")

    rewrite.updateText("AAA BBB")
    rewrite.updateSelection(0, 3)
    rewrite.requestRewrite("rewrite")
    val stale = reply()
    rewrite.updateText("CCC BBB")
    rewrite.updateText("AAA BBB") // same text after another revision is still stale
    rewrite.updateSelection(4, 7)
    rewrite.requestRewrite("rewrite new selection")
    val latest = reply()
    stale.response.complete("OLD")
    latest.response.complete("NEW")
    val newest = rewrite.proposed().proposal!!
    check(newest.original == "BBB" && newest.preview == "AAA NEW")
    rewrite.acceptProposal()
    check(rewrite.state.value.text == "AAA NEW")
    pass("late response from changed-and-restored text cannot replace a newer candidate")

    rewrite.updateSelection(0, 3)
    rewrite.requestRewrite("rewrite")
    val reloadStale = reply()
    rewrite.load()
    rewrite.ready()
    reloadStale.response.complete("late")
    rewrite.updateSelection(4, 7)
    rewrite.requestRewrite("latest after reload")
    val afterLoad = reply()
    afterLoad.response.complete("OK")
    check(rewrite.proposed().proposal!!.preview == "AAA OK")
    pass("reload invalidates any in-flight rewrite")

    // File byte shape survives the new no-reload save path.
    val shaped = File(root, "bom.txt").apply { writeBytes(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + "one\r\ntwo\r\n".toByteArray()) }
    center.scanNow(sid)
    val shapedId = db.artifactDao().findArtifact(sid, "bom.txt")!!.id
    val shapedEditor = EditCanvasViewModel(app, sid, shapedId)
    shapedEditor.ready()
    // Draft text excludes the source's final newline; the saved shape restores it.
    shapedEditor.updateText("one\nchanged")
    shapedEditor.save()
    val shapedState = shapedEditor.ready()
    val expected = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + "one\r\nchanged\r\n".toByteArray()
    check(shaped.readBytes().contentEquals(expected) && shapedState.baseSha256 == blobs.sha256(expected))
    pass("BOM and CRLF are preserved with the hash of exact saved bytes")
    db.sql.close()
    dir.deleteRecursively()
    println("Editor P1 regression scenarios completed. Android/provider are isolated fixtures; real files and SQLite SQL are used.")
}
