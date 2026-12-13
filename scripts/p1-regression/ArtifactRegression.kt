package audit

import com.openminis.app.MinisApp
import com.openminis.app.artifacts.*
import com.openminis.app.data.db.AppDatabase
import com.openminis.app.project.ProjectStore
import com.openminis.app.ui.artifacts.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

fun main() = runBlocking {
    val dir = Files.createTempDirectory("p1-artifacts").toFile()
    val app = MinisApp(dir)
    val db = AppDatabase.getInstance(app)
    val dao = db.artifactDao()
    val center = ArtifactCenter(app, dao, ArtifactBlobStore(ArtifactRecorder.blobRoot(app)))
    val project = (ProjectStore(app, db.projectDao()).create(ProjectStore.Draft("project")) as ProjectStore.Result.Ok).value
    val sid = "artifact-sid"
    val ws = center.workspaceRoot(sid).apply { mkdirs() }
    val pr = File(center.projectsRoot(), project.id).apply { mkdirs() }
    val file = File(pr, "report.md").apply { writeText("project-v1") }
    center.scanNow(sid, projectId = project.id)
    file.writeText("project-v2")
    center.scanNow(sid, projectId = project.id)
    val artifact = dao.listArtifacts(sid).single()
    check(artifact.relPath == "${project.id}/report.md")
    val editor = EditCanvasViewModel(app, sid, artifact.id)
    withTimeout(5000) { editor.state.first { !it.loading } }
    check(editor.state.value.text == "project-v2" && editor.state.value.error == null)
    println("PASS project editor opens global project file without a workspace collision")
    val collision = File(ws, artifact.relPath).apply { parentFile.mkdirs(); writeText("unrelated-workspace-file") }
    val sameName = EditCanvasViewModel(app, sid, artifact.id)
    withTimeout(5000) { sameName.state.first { !it.loading } }
    check(sameName.state.value.text == "project-v2")
    sameName.updateText("project-edited")
    sameName.save()
    withTimeout(5000) { sameName.state.first { !it.saving } }
    check(file.readText() == "project-edited" && collision.readText() == "unrelated-workspace-file")
    println("PASS project save changes only project file and preserves unrelated workspace file")
    val versions = ArtifactVersionsViewModel(app, sid, artifact.id)
    val state = withTimeout(5000) { versions.state.first { !it.loading } }
    versions.rollbackTo(state.versions.last().version)
    withTimeout(5000) { versions.state.first { it.message?.startsWith("已回滚") == true || it.error != null } }
    check(file.readText() == "project-v1" && collision.readText() == "unrelated-workspace-file")
    println("PASS project rollback restores intended project file without touching workspace alias")
    val vm = ArtifactsViewModel(app, sid, project.id)
    withTimeout(5000) { vm.state.first { !it.loading } }
    val zip = CompletableDeferred<File>()
    vm.exportZip { zip.complete(it.uri!!.file) }
    ZipFile(withTimeout(5000) { zip.await() }).use { z ->
        val entry = z.getEntry(artifact.relPath)
        check(entry != null && z.getInputStream(entry).bufferedReader().readText() == "project-v1")
        check(z.getEntry("_skipped.txt") == null)
    }
    check(center.resolveFile("other-session", artifact) == null)
    println("PASS export uses same global root and rejects cross-session artifact lookup")
    val other = File(ws, "session.txt").apply { writeText("session") }
    center.scanNow(sid, projectId = project.id)
    val sessionArtifact = dao.findArtifact(sid, "session.txt")!!
    check(center.resolveFile(sid, sessionArtifact)!!.canonicalFile == other.canonicalFile)
    check(center.resolveFile(sid, artifact.copy(managedRoot = "FUTURE_ROOT")) == null)
    println("PASS session artifacts retain workspace root and unknown roots are refused")
    db.sql.close()
    dir.deleteRecursively()
    println("Artifact P1 regression scenarios completed. Real files, ViewModels and SQLite SQL; no Android UI.")
}
