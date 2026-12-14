package com.openminis.app.workflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [P3-workflow] 验收引擎五类规则。
 *
 * 这个测试最重要的职责是做结论的守护：PASS / FAIL / **ERROR** 三者分开。
 * 把 ERROR 说成 FAIL，用户会去修产物（其实产物没问题，是检查写错了）；
 * 把 FAIL 说成 PASS 就是本项目的反面 —— 假报成功。
 */
class AcceptanceEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun reader(root: File) = AcceptanceEngine.Reader { rel ->
        runCatching {
            com.openminis.app.artifacts.ArtifactPathPolicy
                .resolveWithin(root, rel)?.takeIf { it.isFile }?.readBytes()
        }.getOrNull()
    }

    private fun run(root: File, vararg checks: AcceptanceEngine.Check) =
        AcceptanceEngine.run(checks.toList(), root, reader(root))

    private fun sha(bytes: ByteArray) = AcceptanceEngine.sha256(bytes)

    // ---- file_exists -----------------------------------------------------

    @Test
    fun `file_exists passes for a regular file and fails when missing`() {
        val root = tmp.newFolder("ws")
        File(root, "report.md").writeText("done")
        val present = run(root, AcceptanceEngine.Check("c1", AcceptanceEngine.Kind.FILE_EXISTS, "", "report.md"))
        assertEquals(AcceptanceEngine.Verdict.PASS, present.verdict)
        assertNotNull(present.outcomes.single().evidenceSha256)

        val absent = run(root, AcceptanceEngine.Check("c2", AcceptanceEngine.Kind.FILE_EXISTS, "", "nope.md"))
        assertEquals(AcceptanceEngine.Verdict.FAIL, absent.verdict)
    }

    @Test
    fun `file_exists refuses traversal and symlink`() {
        val root = tmp.newFolder("ws")
        val outside = tmp.newFile("secret.txt").also { it.writeText("x") }
        java.nio.file.Files.createSymbolicLink(File(root, "link.txt").toPath(), outside.toPath())

        val traversal = run(root, AcceptanceEngine.Check("c1", AcceptanceEngine.Kind.FILE_EXISTS, "", "../secret.txt"))
        assertEquals(AcceptanceEngine.Verdict.ERROR, traversal.verdict)

        val link = run(root, AcceptanceEngine.Check("c2", AcceptanceEngine.Kind.FILE_EXISTS, "", "link.txt"))
        assertEquals(AcceptanceEngine.Verdict.ERROR, link.verdict)
    }

    // ---- sha256_equals ---------------------------------------------------

    @Test
    fun `sha256_equals distinguishes mismatch from unreadable`() {
        val root = tmp.newFolder("ws")
        val body = "content".toByteArray()
        File(root, "a.txt").writeBytes(body)

        val match = run(root, AcceptanceEngine.Check("c1", AcceptanceEngine.Kind.SHA256_EQUALS, sha(body), "a.txt"))
        assertEquals(AcceptanceEngine.Verdict.PASS, match.verdict)

        // 内容不对 = FAIL（读到了，只是不是那份）
        val mismatch = run(root, AcceptanceEngine.Check("c2", AcceptanceEngine.Kind.SHA256_EQUALS, sha("other".toByteArray()), "a.txt"))
        assertEquals(AcceptanceEngine.Verdict.FAIL, mismatch.verdict)

        // 读不到 = ERROR，不是 FAIL
        val unreadable = run(root, AcceptanceEngine.Check("c3", AcceptanceEngine.Kind.SHA256_EQUALS, sha(body), "missing.txt"))
        assertEquals(AcceptanceEngine.Verdict.ERROR, unreadable.verdict)

        // spec 写错 = ERROR
        val badSpec = run(root, AcceptanceEngine.Check("c4", AcceptanceEngine.Kind.SHA256_EQUALS, "nothex", "a.txt"))
        assertEquals(AcceptanceEngine.Verdict.ERROR, badSpec.verdict)
    }

    // ---- json_assert -----------------------------------------------------

    @Test
    fun `json_assert type path equality and ranges`() {
        val root = tmp.newFolder("ws")
        File(root, "out.json").writeText(
            """{"status":"ok","count":7,"items":[{"name":"a"},{"name":"b"}],"done":true}""",
        )
        fun check(id: String, spec: String) = AcceptanceEngine.Check(id, AcceptanceEngine.Kind.JSON_ASSERT, spec, "out.json")

        assertEquals(AcceptanceEngine.Verdict.PASS, run(root, check("a", "path=status type=string equals=ok")).verdict)
        assertEquals(AcceptanceEngine.Verdict.PASS, run(root, check("b", "path=count type=number min=1 max=10")).verdict)
        assertEquals(AcceptanceEngine.Verdict.PASS, run(root, check("c", "path=items type=array minLen=2")).verdict)
        assertEquals(AcceptanceEngine.Verdict.PASS, run(root, check("d", "path=items.1.name equals=b")).verdict)
        assertEquals(AcceptanceEngine.Verdict.PASS, run(root, check("e", "path=done type=bool")).verdict)

        assertEquals(AcceptanceEngine.Verdict.FAIL, run(root, check("f", "path=count max=5")).verdict)
        assertEquals(AcceptanceEngine.Verdict.FAIL, run(root, check("g", "path=missing type=string")).verdict)
        assertEquals(AcceptanceEngine.Verdict.FAIL, run(root, check("h", "path=status type=string equals=bad")).verdict)
        assertEquals(AcceptanceEngine.Verdict.FAIL, run(root, check("i", "path=done type=string")).verdict)
    }

    @Test
    fun `broken json is ERROR not FAIL`() {
        val root = tmp.newFolder("ws")
        File(root, "bad.json").writeText("{not json")
        val report = run(
            root,
            AcceptanceEngine.Check("c1", AcceptanceEngine.Kind.JSON_ASSERT, "path=a type=string", "bad.json"),
        )
        assertEquals(AcceptanceEngine.Verdict.ERROR, report.verdict)
    }

    @Test
    fun `malformed json spec is ERROR`() {
        val root = tmp.newFolder("ws")
        File(root, "ok.json").writeText("""{"a":"b"}""")
        val noPath = run(root, AcceptanceEngine.Check("c1", AcceptanceEngine.Kind.JSON_ASSERT, "type=string", "ok.json"))
        assertEquals(AcceptanceEngine.Verdict.ERROR, noPath.verdict)
        val noEquals = run(root, AcceptanceEngine.Check("c2", AcceptanceEngine.Kind.JSON_ASSERT, "path", "ok.json"))
        assertEquals(AcceptanceEngine.Verdict.ERROR, noEquals.verdict)
    }

    // ---- csv_shape -------------------------------------------------------

    @Test
    fun `csv_shape checks header exactly and minimum rows`() {
        val root = tmp.newFolder("ws")
        File(root, "t.csv").writeText("name,age\nA,1\nB,2\n")
        fun check(id: String, spec: String) = AcceptanceEngine.Check(id, AcceptanceEngine.Kind.CSV_SHAPE, spec, "t.csv")

        assertEquals(AcceptanceEngine.Verdict.PASS, run(root, check("a", "header=name,age rows=2")).verdict)
        assertEquals(AcceptanceEngine.Verdict.PASS, run(root, check("b", "rows=1")).verdict)
        // 表头顺序/大小写不同就是 FAIL —— 下游按列位置读会读错。
        assertEquals(AcceptanceEngine.Verdict.FAIL, run(root, check("c", "header=age,name")).verdict)
        assertEquals(AcceptanceEngine.Verdict.FAIL, run(root, check("d", "header=Name,Age")).verdict)
        assertEquals(AcceptanceEngine.Verdict.FAIL, run(root, check("e", "rows=5")).verdict)
    }

    @Test
    fun `quoted csv header parses correctly`() {
        val root = tmp.newFolder("ws")
        File(root, "q.csv").writeText("\"name\",\"age\"\nA,1\n")
        val report = run(root, AcceptanceEngine.Check("c", AcceptanceEngine.Kind.CSV_SHAPE, "rows=1", "q.csv"))
        assertEquals(AcceptanceEngine.Verdict.PASS, report.verdict)
    }


    @Test
    fun `quoted csv fields parse correctly and exact row widths are checked`() {
        val root = tmp.newFolder("quoted-csv")
        File(root, "q.csv").writeText("\"name\",age\r\n\"Doe, Jane\",42\r\n\"A \"\"quoted\"\" value\",7\r\n")
        assertEquals(
            AcceptanceEngine.Verdict.PASS,
            run(root, AcceptanceEngine.Check("q", AcceptanceEngine.Kind.CSV_SHAPE, "header=name,age rows=2 columns=2", "q.csv")).verdict,
        )
        File(root, "q.csv").writeText("name,age\nA,1,extra\n")
        assertEquals(
            AcceptanceEngine.Verdict.FAIL,
            run(root, AcceptanceEngine.Check("c", AcceptanceEngine.Kind.CSV_SHAPE, "columns=2", "q.csv")).verdict,
        )
    }

    @Test
    fun `malformed csv quotes are ERROR`() {
        val root = tmp.newFolder("bad-csv")
        File(root, "q.csv").writeText("name,age\n\"open,3\n")
        val report = run(root, AcceptanceEngine.Check("c", AcceptanceEngine.Kind.CSV_SHAPE, "rows=1", "q.csv"))
        assertEquals(AcceptanceEngine.Verdict.ERROR, report.verdict)
    }

    @Test
    fun `regex match passes fails and rejects malformed or unsafe patterns`() {
        val root = tmp.newFolder("regex")
        File(root, "a.txt").writeText("status: READY\n")
        fun regex(pattern: String, path: String? = "a.txt") = AcceptanceEngine.Check("r", AcceptanceEngine.Kind.REGEX_MATCH, pattern, path)
        assertEquals(AcceptanceEngine.Verdict.PASS, run(root, regex("status: [A-Z]+")).verdict)
        assertEquals(AcceptanceEngine.Verdict.FAIL, run(root, regex("status: NOPE")).verdict)
        assertEquals(AcceptanceEngine.Verdict.ERROR, run(root, regex("[")).verdict)
        assertEquals(AcceptanceEngine.Verdict.ERROR, run(root, regex(".*", "../secret")).verdict)
        assertEquals(AcceptanceEngine.Verdict.ERROR, run(root, regex("(a)\\1")).verdict)
    }

    @Test
    fun `BOM quoted embedded delimiter and multiline CSV count logical rows`() {
        val root = tmp.newFolder("multiline")
        val target = File(root, "a.csv")
        target.writeText("\uFEFF\"Last, first\",note\r\n\"A, B\",\"a\nb\"\r\n\r\n")
        val check = AcceptanceEngine.Check("csv", AcceptanceEngine.Kind.CSV_SHAPE,
            "header=\"Last, first\",note rows=1 columns=2", target.name)
        assertTrue(run(root, check).passed)
        assertEquals(AcceptanceEngine.Verdict.FAIL, run(root, check.copy(spec = "rows=2")).verdict)
        for (bad in listOf("header=\"oops", "rows=-1", "rows=2 junk", "columns=0", "row=0")) {
            assertEquals(AcceptanceEngine.Verdict.ERROR, run(root, check.copy(spec = bad)).verdict)
        }
        target.writeBytes(byteArrayOf(0x80.toByte()))
        assertEquals(AcceptanceEngine.Verdict.ERROR, run(root, check).verdict)
    }

    @Test fun `schema validates nested values and rejects unsupported or malformed schemas even on unused fields`() {
        val root = tmp.newFolder("schema")
        val file = File(root, "data.json")
        val schema = """{"type":"object","required":["items"],"additionalProperties":false,"properties":{"items":{"type":"array","minItems":1,"items":{"type":"integer","minimum":1}}}}"""
        val rule = AcceptanceEngine.Check("js", AcceptanceEngine.Kind.JSON_SCHEMA, schema, file.name)
        fun evaluate(input: String, spec: String = schema): AcceptanceEngine.Verdict {
            file.writeText(input)
            return run(root, rule.copy(spec = spec)).verdict
        }
        assertEquals(AcceptanceEngine.Verdict.PASS, evaluate("""{"items":[1,2]}"""))
        for (invalid in listOf("{}", """{"items":[]}""", """{"items":[1.4]}""", """{"items":[0]}""", """{"items":[1],"extra":0}""")) {
            assertEquals(AcceptanceEngine.Verdict.FAIL, evaluate(invalid))
        }
        for (bad in listOf("{" ,"""{"items":[01]}""", """{"x":1,"x":2}""", "[".repeat(1000))) {
            assertEquals(AcceptanceEngine.Verdict.ERROR, evaluate(bad))
        }
        assertEquals(AcceptanceEngine.Verdict.ERROR, evaluate("{}", """{"properties":{"x":{"unsupported":true}}}"""))
        assertEquals(AcceptanceEngine.Verdict.ERROR, evaluate("{}", """{"type":3}"""))
    }

    @Test fun `bounded regex does not backtrack exponentially and input cannot escape the reader`() {
        val root = tmp.newFolder("re2")
        val rule = AcceptanceEngine.Check("re", AcceptanceEngine.Kind.REGEX_MATCH, "(a+)+$", "x")
        val bytes = ("a".repeat(60_000) + "!").toByteArray()
        assertEquals(AcceptanceEngine.Verdict.FAIL, AcceptanceEngine.run(listOf(rule), root) { bytes }.verdict)
        assertEquals(AcceptanceEngine.Verdict.ERROR, AcceptanceEngine.run(listOf(rule), root) { ByteArray(65537) }.verdict)
        assertEquals(AcceptanceEngine.Verdict.ERROR, AcceptanceEngine.run(listOf(rule.copy(relPath="../x")), root) { error("read") }.verdict)
    }

    @Test fun `command requires approval plus allowlist and checks the registered bytes`() {
        val root = tmp.newFolder("command")
        val bytes = "sample".toByteArray()
        val rule = AcceptanceEngine.Check("cmd", AcceptanceEngine.Kind.COMMAND_EXIT, "nonempty", "item")
        val reader = AcceptanceEngine.Reader { bytes }
        assertEquals(AcceptanceEngine.Verdict.ERROR, AcceptanceEngine.run(listOf(rule), root, reader).verdict)
        val denied = rule.copy(spec = "unlisted")
        val untrusted = AcceptanceEngine.run(listOf(denied), root, reader) { _, _ -> error("unknown preset executed") }
        assertEquals(AcceptanceEngine.Verdict.ERROR, untrusted.verdict)
        fun execute(code: Int?) = AcceptanceEngine.run(listOf(rule), root, reader) { name, snapshot ->
            assertEquals("nonempty", name)
            assertTrue(snapshot.contentEquals(bytes))
            code
        }.outcomes.single()
        assertEquals(AcceptanceEngine.Verdict.PASS, execute(0).verdict)
        assertEquals(AcceptanceEngine.sha256(bytes), execute(0).evidenceSha256)
        assertEquals(AcceptanceEngine.Verdict.FAIL, execute(1).verdict)
        assertEquals(AcceptanceEngine.Verdict.ERROR, execute(null).verdict)
    }

    @Test fun `new rules survive a template round trip`() {
        val checks = listOf(
            AcceptanceEngine.Check("a", AcceptanceEngine.Kind.JSON_SCHEMA, """{"type":"integer"}""", "x"),
            AcceptanceEngine.Check("b", AcceptanceEngine.Kind.REGEX_MATCH, "\\d+", "x"),
            AcceptanceEngine.Check("c", AcceptanceEngine.Kind.COMMAND_EXIT, "nonempty", "x"),
        )
        val definition = WorkflowModel.Definition(listOf(WorkflowModel.Step("first", "First", "write", checks = checks)))
        assertEquals(definition, WorkflowCodec.decode(WorkflowCodec.encode(definition)))
    }

    fun `bounded content and invalid paths are rejected before a malicious reader can allocate or return content`() {
        val root = tmp.newFolder("read-limits")
        fun probe(kind: AcceptanceEngine.Kind, spec: String, bytes: ByteArray) = AcceptanceEngine.run(
            listOf(AcceptanceEngine.Check("c", kind, spec, "x.json")), root,
            object : AcceptanceEngine.Reader {
                override fun read(relPath: String): ByteArray? = error("must reject by path/limit before read")
                override fun readLimited(relPath: String, maxBytes: Int): ByteArray? {
                    assertTrue(maxBytes == 65_536 || maxBytes == 1_048_576)
                    return if (bytes.size <= maxBytes) bytes else ByteArray(maxBytes + 1)
                }
            },
        ).verdict
        assertEquals(AcceptanceEngine.Verdict.ERROR,
            probe(AcceptanceEngine.Kind.JSON_SCHEMA, "{}", ByteArray(1_048_577)))
        assertEquals(AcceptanceEngine.Verdict.ERROR,
            probe(AcceptanceEngine.Kind.REGEX_MATCH, ".*", ByteArray(65_537)))
        assertEquals(AcceptanceEngine.Verdict.ERROR,
            probe(AcceptanceEngine.Kind.COMMAND_EXIT, "nonempty", ByteArray(1_048_577)))
        for (kind in listOf(AcceptanceEngine.Kind.JSON_SCHEMA, AcceptanceEngine.Kind.REGEX_MATCH, AcceptanceEngine.Kind.COMMAND_EXIT)) {
            val result = AcceptanceEngine.run(
                listOf(AcceptanceEngine.Check("c", kind, if (kind == AcceptanceEngine.Kind.COMMAND_EXIT) "nonempty" else "{}", "../escape")),
                root, AcceptanceEngine.Reader { error("invalid path must stop before the reader") },
                AcceptanceEngine.CommandRunner { _, _ -> error("invalid path must not run a command") },
            )
            assertEquals(AcceptanceEngine.Verdict.ERROR, result.verdict)
        }
    }

    @Test
    fun `text_contains passes and fails on the required substring`() {
        val root = tmp.newFolder("ws")
        File(root, "r.md").writeText("结论：通过。")
        assertEquals(
            AcceptanceEngine.Verdict.PASS,
            run(root, AcceptanceEngine.Check("a", AcceptanceEngine.Kind.TEXT_CONTAINS, "通过", "r.md")).verdict,
        )
        assertEquals(
            AcceptanceEngine.Verdict.FAIL,
            run(root, AcceptanceEngine.Check("b", AcceptanceEngine.Kind.TEXT_CONTAINS, "失败", "r.md")).verdict,
        )
        assertEquals(
            AcceptanceEngine.Verdict.ERROR,
            run(root, AcceptanceEngine.Check("c", AcceptanceEngine.Kind.TEXT_CONTAINS, "", "r.md")).verdict,
        )
    }

    // ---- 汇总语义 --------------------------------------------------------

    @Test
    fun `one failure among several blocks the whole report`() {
        val root = tmp.newFolder("ws")
        File(root, "a.txt").writeText("x")
        val report = run(
            root,
            AcceptanceEngine.Check("ok", AcceptanceEngine.Kind.FILE_EXISTS, "", "a.txt"),
            AcceptanceEngine.Check("bad", AcceptanceEngine.Kind.FILE_EXISTS, "", "missing.txt"),
        )
        assertEquals(AcceptanceEngine.Verdict.FAIL, report.verdict)
        assertFalse(report.passed)
        assertEquals(1, report.failed.size)
    }

    @Test
    fun `an ERROR also blocks propagation`() {
        val root = tmp.newFolder("ws")
        File(root, "a.txt").writeText("x")
        val report = run(
            root,
            AcceptanceEngine.Check("ok", AcceptanceEngine.Kind.FILE_EXISTS, "", "a.txt"),
            AcceptanceEngine.Check("broken", AcceptanceEngine.Kind.SHA256_EQUALS, "zzz", "a.txt"),
        )
        assertEquals(AcceptanceEngine.Verdict.ERROR, report.verdict)
        assertEquals(1, report.errored.size)
    }

    @Test
    fun `empty check list is SKIPPED not PASS`() {
        val root = tmp.newFolder("ws")
        val report = AcceptanceEngine.run(emptyList(), root, reader(root))
        assertEquals(AcceptanceEngine.Verdict.SKIPPED, report.verdict)
        // SKIPPED 不是 PASS：没配检查 ≠ 检查通过了。
        assertFalse(report.passed)
    }

    @Test
    fun `non-required checks are skipped but do not affect the verdict`() {
        val root = tmp.newFolder("ws")
        File(root, "a.txt").writeText("x")
        val report = run(
            root,
            AcceptanceEngine.Check("opt", AcceptanceEngine.Kind.FILE_EXISTS, "", "missing.txt", required = false),
        )
        assertEquals(AcceptanceEngine.Verdict.PASS, report.verdict)
        assertEquals(AcceptanceEngine.Verdict.SKIPPED, report.outcomes.single().verdict)
    }

    @Test
    fun `unknown check kind is ERROR`() {
        val root = tmp.newFolder("ws")
        val report = run(root, AcceptanceEngine.Check("c", AcceptanceEngine.Kind.UNKNOWN, "", null))
        assertEquals(AcceptanceEngine.Verdict.ERROR, report.verdict)
    }

    // [P2-workflow-file] 存在性检查必须读本次产物，而不是磁盘上的同名旧文件。
    @Test
    fun `file_exists uses the verified reader instead of a stale disk file`() {
        val root = tmp.newFolder("ws")
        val stale = File(root, "notes.md").apply { writeText("old") }
        val fresh = "new".toByteArray()
        val checks = listOf(AcceptanceEngine.Check("c", AcceptanceEngine.Kind.FILE_EXISTS, "", "notes.md"))

        // 只存在于本次产物里的文件（磁盘根目录没有）也必须 PASS。
        val fromManifest = AcceptanceEngine.run(checks, root) { if (it == "notes.md") fresh else null }
        assertEquals(AcceptanceEngine.Verdict.PASS, fromManifest.verdict)
        assertEquals(sha(fresh), fromManifest.outcomes.single().evidenceSha256)

        // reader 读不到时不能退回旧文件，而且证据哈希不能是旧内容的。
        val missing = AcceptanceEngine.run(checks, root) { null }
        assertEquals(AcceptanceEngine.Verdict.FAIL, missing.verdict)
        assertNull(missing.outcomes.single().evidenceSha256)
        assertEquals("old", stale.readText())
    }

    @Test
    fun `file_exists still reports unsafe paths as ERROR even with a reader`() {
        val root = tmp.newFolder("ws")
        val check = AcceptanceEngine.Check("c", AcceptanceEngine.Kind.FILE_EXISTS, "", "../escape.txt")
        val report = AcceptanceEngine.run(listOf(check), root) { "x".toByteArray() }
        assertEquals(AcceptanceEngine.Verdict.ERROR, report.verdict)
    }
}
