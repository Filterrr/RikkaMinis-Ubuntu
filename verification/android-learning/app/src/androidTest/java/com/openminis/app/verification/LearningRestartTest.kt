package com.openminis.app.verification

import android.Manifest
import android.content.pm.PackageManager
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.openminis.app.conversation.*
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Run each method through a SEPARATE am instrument invocation, force-stop between them. */
@RunWith(AndroidJUnit4::class)
class LearningRestartTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory get() = File(context.filesDir, "restart-proof")
    private val witness get() = File(directory, "witness.json")
    private fun argument(name: String): String {
        val value = checkNotNull(InstrumentationRegistry.getArguments().getString(name)) { "Missing $name" }
        check(UUID.fromString(value).toString() == value) { "Invalid $name" }
        return value
    }
    private val runId get() = argument("verificationRunId")
    private val nonce get() = argument("verificationNonce")
    private fun identityIsIsolated() {
        assertEquals("com.rikkaminis.verification.learning", context.packageName)
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.INTERNET))
    }
    private fun assertDifferentProcess(saved: JSONObject) {
        assertEquals("witness belongs to another run", runId, saved.getString("runId"))
        assertNotEquals("phase challenge replayed", nonce, saved.getString("nonce"))
        assertNotEquals("process was not restarted", saved.getInt("pid"), Process.myPid())
        assertNotEquals("in-memory witness survived", saved.getString("processToken"), ProcessWitness.token)
    }
    private fun write(data: JSONObject, phase: String) {
        data.put("phase", phase).put("pid", Process.myPid()).put("processToken", ProcessWitness.token)
            .put("runId", runId).put("nonce", nonce)
        witness.writeText(data.toString(2))
        val export = File(checkNotNull(context.getExternalFilesDir(null)), "verification-processes/$phase.json")
        check(export.parentFile!!.mkdirs() || export.parentFile!!.isDirectory)
        // One phase, one exclusive file. Never silently replace earlier process evidence.
        check(export.createNewFile()) { "Process witness already exists: $export" }
        export.writeText(data.toString(2))
    }

    @Test fun seedState() {
        identityIsIsolated()
        check(!directory.exists()) { "Refusing to overwrite an existing restart witness" }
        LearningFixture(context, directory).use { fixture ->
            fixture.seedFiles()
            val book = fixture.seedBinding()
            val approval = book.approvals.single()!!
            val binding = approval.binding!!
            for (manual in listOf(false, true)) {
                val body = fixture.recall(manual)
                assertTrue(body, "AMBER-41" in body); assertFalse(body, "BLUE-72" in body)
            }
            write(JSONObject().put("recordId", binding.recordId).put("fingerprint", binding.fingerprint)
                .put("confirmationId", approval.confirmationId).put("version", book.version), "seeded")
        }
    }

    @Test fun verifyAfterProcessRestart() {
        identityIsIsolated()
        val saved = JSONObject(witness.readText())
        assertEquals("seeded", saved.getString("phase")); assertDifferentProcess(saved)
        LearningFixture(context, directory).use { fixture ->
            val book = fixture.read()
            val approval = book.approvals.single()!!
            val binding = approval.binding!!
            assertEquals(saved.getString("recordId"), binding.recordId)
            assertEquals(saved.getString("fingerprint"), binding.fingerprint)
            assertEquals(saved.getString("confirmationId"), approval.confirmationId)
            assertEquals(saved.getString("version"), book.version)
            fixture.input = fixture.input.copy(scope = TurnScope("a-new-session", "A", 29), revision = 29)
            for (manual in listOf(false, true)) {
                val body = fixture.recall(manual)
                assertTrue(body, "AMBER-41" in body); assertFalse(body, "BLUE-72" in body)
                assertFalse("cross-project record escaped", "AMBER-41" in fixture.recall(manual, "B"))
            }
            assertTrue(fixture.read("B").history.isEmpty())
            fixture.withdraw()
            assertEquals(approval, fixture.read().revokedBindings.single().approval)
            write(saved, "revoked")
        }
    }

    @Test fun verifyRevokedAfterProcessRestart() {
        identityIsIsolated()
        val saved = JSONObject(witness.readText())
        assertEquals("revoked", saved.getString("phase")); assertDifferentProcess(saved)
        LearningFixture(context, directory).use { fixture ->
            val book = fixture.read()
            assertTrue(book.history.isEmpty())
            assertEquals(saved.getString("recordId"), book.revokedBindings.single().approval.binding!!.recordId)
            assertEquals(saved.getString("confirmationId"), book.revokedBindings.single().approval.confirmationId)
            for (manual in listOf(false, true)) {
                val body = fixture.recall(manual)
                assertTrue(body, body.startsWith("Bound memory unavailable:"))
                assertFalse(body, "AMBER-41" in body); assertFalse(body, "BLUE-72" in body)
            }
            val dialog = fixture.dialog("/learn alias 设计思路 = 双轨方案", "after-restart")
            assertEquals(ProjectResult.Notice.EXPIRED, fixture.learn(dialog,
                ProjectLessons.Change.Add(dialog.proposal!!.lesson), null))
            assertEquals(book, fixture.read())
            assertTrue(fixture.read("B").history.isEmpty())
            write(saved, "complete")
        }
    }
}

private object ProcessWitness { val token: String = UUID.randomUUID().toString() }
