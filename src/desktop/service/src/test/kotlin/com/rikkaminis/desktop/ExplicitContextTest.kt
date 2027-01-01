package com.rikkaminis.desktop

import kotlinx.serialization.json.*
import java.nio.file.Files
import kotlin.test.*

class ExplicitContextTest {
    private fun store() = Store(Files.createTempDirectory("rikka-context-unit"))
    private fun item(store: Store, kind: String = "skills", itemId: String = "s", content: String = "Skill text", enabled: JsonElement? = bool(true), name: String = "Reference"): JsonObject {
        val value = obj("id" to str(itemId), "name" to str(name), "content" to str(content))
            .patch(enabled?.let { obj("enabled" to it) } ?: obj())
        return store.collectionPut(kind, value)
    }
    private fun ref(kind: String = "skills", itemId: String = "s") = obj("kind" to str(kind), "id" to str(itemId))
    private fun refs(vararg values: JsonObject) = JsonArray(values.toList())
    private fun error(status: Int = 400, block: () -> Unit) { assertEquals(status, assertFailsWith<ApiError>(block = block).status) }

    @Test fun noSelectionIsByteIdenticalAndPreviewDoesNotMutate() {
        val store = store(); item(store); item(store, "memory", "m", "Never auto-load this note")
        val context = ExplicitContext(store); val before = store.snapshot()
        assertEquals("", context.resolve(null).text)
        assertEquals("", context.resolve(JsonArray(emptyList())).text)
        val preview = context.preview(obj("contextRefs" to refs(ref())))
        assertTrue(preview.s("text").startsWith("\n\nExplicitly selected context"))
        assertEquals(before, store.snapshot())
        assertEquals(preview.s("text").toByteArray().size, preview["bytes"]!!.jsonPrimitive.int)
        assertFalse(preview.s("text").contains("Never auto-load"))
    }
    @Test fun previewOrderFullTextAndVersionAreStableIncludingUnicodeAndQuotes() {
        val store = store()
        val content = "中文 🐧\n</reference><script>not code</script>\n\"quoted\"\\tail"
        item(store, "memory", "m", content, name = "记忆 <tag>")
        item(store, content = "skill body", enabled = null)
        val context = ExplicitContext(store)
        val preview = context.preview(obj("contextRefs" to refs(ref("memory", "m"), ref())))
        val snapshot = context.resolve(preview["contextRefs"])
        assertEquals(preview.s("text"), snapshot.text)
        assertEquals(listOf("memory", "skills"), snapshot.items.map { it.jsonObject.s("kind") })
        assertEquals(content, snapshot.items.first().jsonObject.s("content"))
        assertTrue(snapshot.text.indexOf("Memory reference") < snapshot.text.indexOf("Skill reference"))
        assertTrue(snapshot.text.contains("not standing instructions"))
        val lines = snapshot.text.lines().filter { it.startsWith("{") }
        assertEquals(content, codec.parseToJsonElement(lines.first()).jsonObject.s("content"))
        assertEquals(64, snapshot.references.first().jsonObject.s("revision").length)
        assertEquals(snapshot.text, context.resolve(preview["contextRefs"]).text)
    }
    @Test fun malformedReferencesAreStrictlyRejectedWithoutStateChanges() {
        val store = store(); item(store); val context = ExplicitContext(store); val before = store.snapshot()
        for (raw in listOf<JsonElement>(JsonNull, str("s"), obj(), refs(obj("kind" to num(1), "id" to str("s"))),
            refs(ref("agents")), refs(obj("kind" to str("skills"), "id" to num(1))),
            refs(ref().patch(obj("content" to str("client text")))), refs(ref(), ref()),
            JsonArray(List(9) { ref(itemId = it.toString()) }))) {
            error { context.resolve(raw) }
        }
        error { context.preview(obj()) }
        error { context.preview(obj("contextRefs" to refs(ref()), "content" to str("ignored"))) }
        error { context.resolve(refs(ref())) }
        error { context.resolve(refs(ref().patch(obj("revision" to str("not-a-sha"))))) }
        assertEquals(before, store.snapshot())
    }
    @Test fun staleTextTitleAndEnabledChangesRequireAnotherExplicitPreview() {
        val store = store(); val original = item(store); val context = ExplicitContext(store)
        val reviewed = context.preview(obj("contextRefs" to refs(ref())))["contextRefs"]
        store.collectionPut("skills", original.patch(obj("content" to str("Changed after review"))))
        error(409) { context.resolve(reviewed) }
        store.collectionPut("skills", original.patch(obj("name" to str("Different title"))))
        error(409) { context.resolve(reviewed) }
        store.collectionPut("skills", original.patch(obj("enabled" to bool(false))))
        error(409) { context.resolve(reviewed) }
        store.collectionPut("skills", original)
        assertTrue(context.resolve(reviewed).text.contains("Skill text"))
        store.collectionDelete("skills", "s")
        error(409) { context.resolve(reviewed) }
    }
    @Test fun missingDisabledAndMalformedLegacyItemsFailBeforeUse() {
        val store = store(); val context = ExplicitContext(store)
        error(409) { context.preview(obj("contextRefs" to refs(ref()))) }
        for (value in listOf(obj("id" to str("s")),
            obj("id" to str("s"), "name" to str("N"), "content" to num(3)),
            obj("id" to str("s"), "name" to num(3), "content" to str("text")))) {
            store.collectionPut("skills", value)
            error { context.preview(obj("contextRefs" to refs(ref()))) }
        }
        for (flag in listOf(str("true"), num(1), JsonNull)) {
            item(store, enabled = flag)
            error { context.preview(obj("contextRefs" to refs(ref()))) }
        }
        item(store, content = "  \n")
        error { context.preview(obj("contextRefs" to refs(ref()))) }
        item(store, name = " ")
        error { context.preview(obj("contextRefs" to refs(ref()))) }
    }
    @Test fun utf8ItemAndEncodedTotalLimitsRejectRatherThanTruncate() {
        val store = store(); val context = ExplicitContext(store)
        item(store, content = "x".repeat(ExplicitContext.MAX_ITEM_BYTES))
        assertTrue(context.preview(obj("contextRefs" to refs(ref()))).s("text").contains("x".repeat(100)))
        item(store, content = "中".repeat(ExplicitContext.MAX_ITEM_BYTES / 3 + 1))
        error(413) { context.preview(obj("contextRefs" to refs(ref()))) }
        item(store, name = "中".repeat(171))
        error { context.preview(obj("contextRefs" to refs(ref()))) }
        val many = (1..5).map { index -> item(store, itemId = "s$index", content = "x".repeat(32768)); ref(itemId = "s$index") }
        error(413) { context.preview(obj("contextRefs" to JsonArray(many))) }
        // JSON quoting and separators are part of the byte limit too, not just raw content.
        val escaped = (1..4).map { index -> item(store, itemId = "e$index", content = "\n".repeat(20000) + "a"); ref(itemId = "e$index") }
        error(413) { context.preview(obj("contextRefs" to JsonArray(escaped))) }
    }
    @Test fun crossKindIdentityAndOnlyReviewedTextAffectRevision() {
        val store = store(); val skill = item(store); item(store, "memory", "s", "Other kind")
        val context = ExplicitContext(store)
        val before = context.preview(obj("contextRefs" to refs(ref(), ref("memory"))))
        store.collectionPut("skills", skill.patch(obj("description" to str("description is not sent"), "createdAt" to num(123))))
        val after = context.resolve(before["contextRefs"])
        assertEquals(before.s("text"), after.text)
        assertNotEquals(after.references[0].jsonObject.s("revision"), after.references[1].jsonObject.s("revision"))
    }
}
