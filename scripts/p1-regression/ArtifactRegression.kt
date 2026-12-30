package audit

import com.openminis.app.MinisApp
import com.openminis.app.artifacts.*
import com.openminis.app.conversation.ProjectReplies
import com.openminis.app.conversation.ProjectMemorySpace
import com.openminis.app.conversation.ReplyChoice
import com.openminis.app.conversation.ReplyKey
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
    val centerBlobs = ArtifactBlobStore(ArtifactRecorder.blobRoot(app))
    val center = ArtifactCenter(app, dao, centerBlobs)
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

    // [P2-artifact-rebind] 会话从项目 A 改绑 B 后扫描 B，不能把 A 的成果标删除。
    val projectB = (ProjectStore(app, db.projectDao()).create(ProjectStore.Draft("beta")) as ProjectStore.Result.Ok).value
    val rebindSid = "rebind-sid"
    center.workspaceRoot(rebindSid).mkdirs()
    File(center.projectsRoot(), projectB.id).apply { mkdirs() }
    File(File(center.projectsRoot(), projectB.id), "b.md").writeText("b")
    val scanA = center.scanNow(rebindSid, projectId = project.id)!!
    check(scanA.added == 1)
    val scanB = center.scanNow(rebindSid, projectId = projectB.id)!!
    check(scanB.deleted == 0)
    check(dao.listArtifacts(rebindSid).any { it.relPath == "${project.id}/report.md" })
    check(dao.listArtifacts(rebindSid).any { it.relPath == "${projectB.id}/b.md" })
    println("PASS rebinding to another project never deletes the previous project's artifacts")

    // [P2-artifact-aba] 磁盘 A -> B -> A，恢复旧内容必须推进 head 并追加版本。
    val abaSid = "aba-sid"
    val abaFile = File(center.workspaceRoot(abaSid).apply { mkdirs() }, "a.txt")
    val modified = ArrayList<Int>()
    for (value in listOf("A", "B", "A", "A")) {
        abaFile.writeText(value)
        modified += center.scanNow(abaSid)!!.modified
    }
    val aba = dao.listArtifacts(abaSid).single()
    val abaHead = dao.headVersion(aba.id)!!
    val headText = String(center.readVersionContent(abaHead)!!)
    check(modified == listOf(0, 1, 1, 0)) { "modified=$modified" }
    check(headText == "A" && aba.sha256 == centerBlobs.sha256("A".toByteArray()))
    check(dao.versionsDesc(aba.id).map { it.seq } == listOf(3, 2, 1))
    println("PASS restoring an older content appends a version and advances the head")
    val orphan = "cached-only".toByteArray()
    val orphanSha = centerBlobs.sha256(orphan)
    centerBlobs.store(orphan)
    val old = System.currentTimeMillis() - 2 * ArtifactBlobGarbageCollector.MIN_AGE_MILLIS
    check(centerBlobs.fileFor(orphanSha).setLastModified(old))
    check(centerBlobs.fileFor(abaHead.sha256).setLastModified(old))
    vm.previewBlobCleanup()
    val preview = withTimeout(5000) { vm.state.first { it.gcPreview != null || it.gcFailed } }.gcPreview!!
    check(preview.candidates.single().sha256 == orphanSha && centerBlobs.has(orphanSha))
    // A different session starts using the same bytes before confirmation.
    abaFile.writeBytes(orphan)
    center.scanNow(abaSid)
    vm.applyBlobCleanup()
    val applied = withTimeout(5000) { vm.state.first { it.gcDeleted != null || it.gcFailed } }
    check(applied.gcDeleted == 0 && applied.gcSkipped == 1 && centerBlobs.has(orphanSha))
    println("PASS cleanup rechecks all sessions and protects versions created after preview")

    // Delete metadata via the real store. The session and workspace must survive.
    val store = ProjectStore(app, db.projectDao())
    val member = db.chatDao().createEmpty()
    check(store.bindSession(member, project.id) is ProjectStore.Result.Ok)
    fun epoch() = db.sql.prepareStatement("SELECT binding_epoch FROM sessions WHERE id=?").use { stmt ->
        stmt.setString(1, member)
        stmt.executeQuery().use { rs -> check(rs.next()); rs.getString(1) }
    }
    val firstEpoch = epoch()
    check(firstEpoch.matches(Regex("[0-9a-f]{32}")))
    check(store.bindSession(member, project.id) is ProjectStore.Result.Ok && epoch() == firstEpoch)
    check(store.bindSession(member, projectB.id) is ProjectStore.Result.Ok)
    val middleEpoch = epoch()
    check(store.bindSession(member, project.id) is ProjectStore.Result.Ok)
    val secondEpoch = epoch()
    check(setOf(firstEpoch, middleEpoch, secondEpoch).size == 3)
    check(db.chatDao().getSession(member)!!.projectId == project.id)
    println("PASS durable A-B-A membership without intervening messages; same project idempotent")
    val root = app.noBackupFilesDir
    for (id in listOf(project.id, projectB.id)) {
        ProjectMemorySpace.access(root, id) { dir ->
            listOf("2026-12-27.md", "MEMORY-ROLLUP.md", "lessons.v1").forEach { dir.resolve(it).writeText(id) }
        }
        val before = ProjectReplies.read(root, id)
        check(ProjectReplies.update(root, id, before, ReplyKey.LANGUAGE, ReplyChoice.CHINESE))
    }
    val privateDir = ProjectMemorySpace.access(root, project.id) { it }
    val otherProfile = ProjectReplies.read(root, projectB.id)
    check(store.delete(project.id) == ProjectStore.Result.Ok(1))
    check(store.get(project.id) == null && db.chatDao().getSession(member)!!.projectId == null)
    check(epoch() != secondEpoch && epoch().length == 32)
    check(ProjectReplies.read(root, project.id).values.isEmpty())
    check(ProjectReplies.read(root, projectB.id) == otherProfile)
    check(file.readText() == "project-v1" && collision.readText() == "unrelated-workspace-file")
    check(!privateDir.exists())
    check(runCatching { ProjectMemorySpace.access(root, project.id) { } }.isFailure)
    ProjectMemorySpace.access(root, projectB.id) { dir ->
        check(dir.listFiles()!!.size == 3 && dir.listFiles()!!.all { it.readText() == projectB.id })
    }
    println("PASS project deletion clears private logs, rollup, lessons and preferences only; delayed writes blocked")
    db.sql.close()
    dir.deleteRecursively()
    println("Artifact P1 regression scenarios completed. Real files, ViewModels and SQLite SQL; no Android UI.")
}
