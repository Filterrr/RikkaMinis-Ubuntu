package com.rikkaminis.desktop

import kotlinx.serialization.json.*
import java.net.URI
import java.net.http.*
import java.nio.file.*
import java.time.Duration
import kotlin.test.*

class GroupBackupTest {
    private val token = "group-backup-local-test-token-123456"
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private fun call(service: DesktopService, method: String, path: String, body: JsonObject? = null, expected: Int = 200): JsonElement {
        val request = HttpRequest.newBuilder(URI("http://localhost:${service.port}/api/$path"))
            .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer $token")
            .method(method, body?.let { HttpRequest.BodyPublishers.ofString(it.toString()) } ?: HttpRequest.BodyPublishers.noBody()).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        assertEquals(expected, response.statusCode(), "$method $path: ${response.body()}")
        return codec.parseToJsonElement(response.body())
    }
    private fun withService(test: (DesktopService, Path) -> Unit) {
        val directory = Files.createTempDirectory("rikka-group-backup-")
        try { DesktopService(Store(directory), token).use { service -> service.start(); test(service, directory) } }
        finally { Files.walk(directory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } }
    }
    private fun array(vararg values: JsonElement) = JsonArray(values.toList())
    private fun provider(id: String = "old-provider", model: String = "model") = obj("id" to str(id), "name" to str(id),
        "type" to str("openAI"), "baseUrl" to str("http://localhost:9/v1"), "apiKey" to str("local-backup-placeholder"),
        "models" to array(obj("id" to str(model))))
    private fun group(id: String = "old-group", member: String = "old-provider:model") = obj("id" to str(id), "name" to str("Group"),
        "memberModelIds" to array(str(member)), "memberCosts" to obj(member to num(3)))
    private fun backup(state: JsonObject) = obj("format" to str("rikka-desktop"), "version" to num(1), "state" to state)
    private fun state(service: DesktopService) = call(service, "GET", "state").jsonObject
    private fun assertRejectedUnchanged(service: DesktopService, directory: Path, method: String, path: String, body: JsonObject) {
        val before = state(service)
        val disk = Files.readString(directory.resolve("workspace.json"))
        val keyPath = directory.resolve("credentials.json")
        val keys = if (Files.exists(keyPath)) Files.readString(keyPath) else null
        call(service, method, path, body, expected = 400)
        assertEquals(before, state(service), "$method $path changed memory")
        assertEquals(disk, Files.readString(directory.resolve("workspace.json")), "$method $path changed disk")
        assertEquals(keys, if (Files.exists(keyPath)) Files.readString(keyPath) else null, "$method $path changed keys")
        assertFalse(Files.exists(directory.resolve(".import-commit.json")))
    }

    @Test fun unknownGroupFieldsAreRejectedAtomicallyOnPostPatchAndImport() = withService { service, directory ->
        val created = call(service, "POST", "collections/groups", group()).jsonObject
        for (field in listOf("apiKey", "headers", "unknownRoutingOption")) {
            val unknown = obj(field to str("legacy-group-secret"))
            assertRejectedUnchanged(service, directory, "POST", "collections/groups", group().patch(unknown))
            assertRejectedUnchanged(service, directory, "PATCH", "collections/groups/${created.s("id")}", unknown)
            val incoming = backup(obj("providers" to array(provider()), "collections" to obj("groups" to array(group().patch(unknown)))))
            assertRejectedUnchanged(service, directory, "POST", "import", obj("data" to incoming))
        }
    }

    @Test fun legacySingleMemberExplicitEmptyAndPublicViewsNeverEchoOldSecrets() = withService { service, _ ->
        val legacy = obj("id" to str("legacy"), "name" to str("Legacy"), "defaultModelId" to str("old-provider:model"))
        // Old workspaces predate validation. Seed their raw disk shape without going through collectionPut.
        service.store.state["collections"]!!.jsonObject.let { collections ->
            val raw = legacy.patch(obj("apiKey" to str("legacy-group-secret"), "headers" to obj("Authorization" to str("legacy-header-secret"))))
            val state = service.store.state.patch(obj("collections" to collections.patch(obj("groups" to array(raw)))))
            // Import cannot be used to seed invalid legacy data: it must reject it.
            Files.writeString(service.store.directory.resolve("workspace.json"), state.toString())
        }
        val legacyStore = Store(service.store.directory)
        assertEquals(listOf("old-provider:model"), legacyStore.collection("groups").single().a("memberModelIds").map { it.jsonPrimitive.content })
        DesktopService(legacyStore, token).use { legacyService ->
            legacyService.start()
            for (path in listOf("collections/groups", "state", "export")) {
                val view = call(legacyService, "GET", path).toString()
                assertFalse(view.contains("legacy-group-secret"), path)
                assertFalse(view.contains("legacy-header-secret"), path)
                assertFalse(view.contains("Authorization"), path)
            }
            val created = call(legacyService, "POST", "collections/groups", legacy).jsonObject
            assertEquals(array(str("old-provider:model")), created.a("memberModelIds"))
            val empty = call(legacyService, "PATCH", "collections/groups/${created.s("id")}", obj("memberModelIds" to array())).jsonObject
            assertTrue(empty.a("memberModelIds").isEmpty(), "Explicit empty must not resurrect legacy defaultModelId")
            val exported = call(legacyService, "GET", "export")
            val targetDirectory = Files.createTempDirectory("rikka-group-empty-import-")
            try { DesktopService(Store(targetDirectory), token).use { target ->
                target.start(); call(target, "POST", "import", obj("data" to exported))
                val imported = state(target)["collections"]!!.jsonObject.a("groups").map { it.jsonObject }.single { it.s("id") != "legacy" && it.a("memberModelIds").isEmpty() }
                assertTrue(imported.a("memberModelIds").isEmpty())
            } } finally { Files.walk(targetDirectory).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } } }
        }
    }

    private fun routedState(reference: String, providers: JsonArray = array(provider())): JsonObject {
        val requested = "group:old-group"
        val attribution = obj("modelId" to str(reference), "requestedModelId" to str(requested), "groupId" to str("old-group"))
        val message = obj("id" to str("message"), "role" to str("assistant"), "content" to str("history"), "status" to str("complete"),
            "attempts" to array(obj("modelId" to str(reference), "status" to str("complete")))).patch(attribution)
        return obj("providers" to providers,
            "collections" to obj("groups" to array(group(member = reference)), "agents" to array(obj("id" to str("old-agent"), "modelId" to str(requested)))),
            "sessions" to array(obj("id" to str("old-session"), "modelId" to str(requested), "running" to bool(true), "messages" to array(message))),
            "settings" to obj("defaultModelId" to str(requested)),
            "usage" to array(obj("id" to str("old-usage"), "sessionId" to str("old-session"), "inputTokens" to num(7), "outputTokens" to num(2)).patch(attribution)))
    }

    @Test fun desktopRoundTripRemapsGroupMembersCostsAndEveryAttribution() = withService { service, _ ->
        call(service, "POST", "import", obj("data" to backup(routedState("old-provider:model"))))
        val imported = state(service)
        val provider = imported.a("providers").single().jsonObject
        val group = imported["collections"]!!.jsonObject.a("groups").single().jsonObject
        val member = "${provider.s("id")}:model"
        val target = "group:${group.s("id")}"
        assertNotEquals("old-provider", provider.s("id")); assertNotEquals("old-group", group.s("id"))
        assertEquals(array(str(member)), group.a("memberModelIds"))
        assertEquals(obj(member to num(3)), group["memberCosts"])
        assertEquals(target, imported["settings"]!!.jsonObject.s("defaultModelId"))
        assertEquals(target, imported["collections"]!!.jsonObject.a("agents").single().jsonObject.s("modelId"))
        val session = imported.a("sessions").single().jsonObject
        assertEquals(target, session.s("modelId")); assertFalse(session.b("running"))
        val message = session.a("messages").single().jsonObject
        assertEquals(member, message.s("modelId")); assertEquals(target, message.s("requestedModelId")); assertEquals(group.s("id"), message.s("groupId"))
        assertEquals(member, message.a("attempts").single().jsonObject.s("modelId"))
        val usage = imported.a("usage").single().jsonObject
        assertEquals(session.s("id"), usage.s("sessionId")); assertEquals(member, usage.s("modelId"))
        assertEquals(target, usage.s("requestedModelId")); assertEquals(group.s("id"), usage.s("groupId"))
        val exported = call(service, "GET", "export")
        assertFalse(exported.toString().contains("local-backup-placeholder"))
        call(service, "POST", "import", obj("data" to exported))
        val after = state(service)
        assertEquals(2, after["collections"]!!.jsonObject.a("groups").size)
        assertEquals(2, after.a("usage").size)
    }

    @Test fun bareSourceReferencesCanonicalizeToImportedProviderDespiteDestinationCollision() = withService { service, _ ->
        val existing = call(service, "POST", "providers", provider("existing")).jsonObject.s("id")
        val incoming = routedState("model").let { original ->
            val session = original.a("sessions").single().jsonObject
            val message = session.a("messages").single().jsonObject.patch(obj("requestedModelId" to str("model")))
            original.patch(obj("settings" to obj("defaultModelId" to str("model")),
                "sessions" to array(session.patch(obj("modelId" to str("model"), "messages" to array(message)))),
                "usage" to array(original.a("usage").single().jsonObject.patch(obj("requestedModelId" to str("model"))))))
        }
        call(service, "POST", "import", obj("data" to backup(incoming)))
        val imported = state(service)
        val pid = imported.a("providers").map { it.jsonObject }.single { it.s("id") != existing }.s("id")
        val canonical = "$pid:model"
        val group = imported["collections"]!!.jsonObject.a("groups").single().jsonObject
        assertEquals(array(str(canonical)), group.a("memberModelIds"))
        assertEquals(obj(canonical to num(3)), group["memberCosts"])
        assertEquals(canonical, imported["settings"]!!.jsonObject.s("defaultModelId"))
        val session = imported.a("sessions").single().jsonObject
        assertEquals(canonical, session.s("modelId"))
        val message = session.a("messages").single().jsonObject
        assertEquals(canonical, message.s("modelId")); assertEquals(canonical, message.s("requestedModelId"))
        assertEquals(canonical, message.a("attempts").single().jsonObject.s("modelId"))
        val usage = imported.a("usage").single().jsonObject
        assertEquals(canonical, usage.s("modelId")); assertEquals(canonical, usage.s("requestedModelId"))
    }

    @Test fun ambiguousBareSourceIdentityRejectsWholeImportButExplicitIdentityWins() = withService { service, directory ->
        val providers = array(provider(), provider("other-provider"))
        assertRejectedUnchanged(service, directory, "POST", "import", obj("data" to backup(routedState("model", providers))))
        // Another provider's raw id literally equals a qualified reference; do not treat it as ambiguous.
        val shadow = provider("shadow-provider", "old-provider:model")
        call(service, "POST", "import", obj("data" to backup(routedState("old-provider:model", array(provider(), shadow)))))
        val imported = state(service)
        val intended = imported.a("providers").map { it.jsonObject }.single { it.s("name") == "old-provider" }
        assertEquals(array(str("${intended.s("id")}:model")), imported["collections"]!!.jsonObject.a("groups").single().jsonObject.a("memberModelIds"))
    }

    @Test fun aliasMembersRoundTripWithFirstEffectiveCostAndExplicitImportWarning() = withService { source, _ ->
        val pid = call(source, "POST", "providers", provider("source")).jsonObject.s("id")
        val qualified = "$pid:model"
        val cases = listOf(
            listOf("model", qualified) to obj("model" to num(9), qualified to num(1)),
            listOf(qualified, "model") to obj("model" to num(9), qualified to num(1)),
            listOf("model", qualified) to obj(qualified to num(1)),
            listOf(qualified, "model") to obj("model" to num(9)),
        )
        for ((index, case) in cases.withIndex()) {
            val (members, costs) = case
            call(source, "POST", "collections/groups", obj("name" to str("Aliases $index"),
                "memberModelIds" to JsonArray(members.map(::str)), "memberCosts" to costs))
        }
        val exported = call(source, "GET", "export")
        withService { target, _ ->
            val existing = call(target, "POST", "providers", provider("existing")).jsonObject.s("id")
            val result = call(target, "POST", "import", obj("data" to exported)).jsonObject
            assertTrue(result.b("ok"))
            val imported = state(target)
            val newProvider = imported.a("providers").map { it.jsonObject }.single { it.s("id") != existing }
            val canonical = "${newProvider.s("id")}:model"
            val groups = imported["collections"]!!.jsonObject.a("groups").map { it.jsonObject }
            assertEquals(cases.size, groups.size)
            assertEquals(cases.size, result.a("warnings").size)
            for ((index, case) in cases.withIndex()) {
                val group = groups.single { it.s("name") == "Aliases $index" }
                assertEquals(array(str(canonical)), group.a("memberModelIds"))
                val firstCost = case.second[case.first.first()]
                assertEquals(if (firstCost == null) obj() else obj(canonical to firstCost), group["memberCosts"],
                    "Collapsing aliases must preserve the first member's effective cost, including absence")
                val warning = result.a("warnings").map { it.jsonObject }.single { it.s("groupId") == group.s("id") }
                assertEquals("group-aliases-collapsed", warning.s("code"))
                assertEquals("first-member", warning.s("costPolicy"))
            }
        }
    }

    private fun android(entries: JsonArray = array(
        obj("uuid" to str("entry-a"), "providerInstanceId" to str("android-provider"), "model" to obj("id" to str("a")), "costTier" to num(9)),
        obj("uuid" to str("entry-b"), "providerInstanceId" to str("android-provider"), "model" to obj("id" to str("b")), "costTier" to num(1))
    ), strategy: String = "cheapestFirst") = obj(
        "instances" to array(obj("id" to str("android-provider"), "label" to str("Android local"), "providerType" to str("openAI"),
            "customBaseURL" to str("http://localhost:9/v1"), "apiKey" to str("android-local-placeholder"))),
        "modelEntries" to entries,
        "modelGroups" to array(obj("id" to str("android-group"), "name" to str("Android group"), "strategy" to str(strategy),
            "fallbackStrategy" to str("always"), "defaultThinkingLevel" to str("LOW"), "memberEntryIds" to array(str("entry-a"), str("entry-b")))))

    @Test fun androidStrategyAndCostTierMapAndBadDuplicatesOrFractionalCostsAreAtomic() = withService { service, directory ->
        for (strategy in listOf("fallback", "loadBalance", "cheapestFirst")) {
            call(service, "POST", "import", obj("data" to android(strategy = strategy)))
            val imported = state(service)
            val group = imported["collections"]!!.jsonObject.a("groups").map { it.jsonObject }.single { it.s("strategy") == strategy }
            val provider = imported.a("providers").map { it.jsonObject }.single { group.a("memberModelIds").first().jsonPrimitive.content == "${it.s("id")}:a" }
            val a = "${provider.s("id")}:a"; val b = "${provider.s("id")}:b"
            assertEquals(array(str(a), str(b)), group.a("memberModelIds"))
            assertEquals(a, group.s("defaultModelId"))
            assertEquals(obj(a to num(9), b to num(1)), group["memberCosts"])
            assertEquals("always", group.s("fallbackStrategy")); assertEquals("LOW", group.s("defaultThinkingLevel"))
        }
        val entries = android().a("modelEntries")
        val duplicate = array(entries[0], entries[1].jsonObject.patch(obj("model" to obj("id" to str("a")))))
        val fractional = array(entries[0], entries[1].jsonObject.patch(obj("costTier" to num(1.5))))
        for (invalid in listOf(duplicate, fractional)) {
            assertRejectedUnchanged(service, directory, "POST", "import", obj("data" to android(invalid)))
        }
    }
}
