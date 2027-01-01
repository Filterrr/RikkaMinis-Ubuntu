package com.rikkaminis.desktop

import com.openminis.core.GroupRouting
import kotlinx.serialization.json.*

/** Resolves a target under the Store lock; no network and no credential values in the plan. */
class GroupTargets(private val store: Store) {
    data class Candidate(val id: String, val provider: JsonObject, val model: String)
    data class Plan(val requestedId: String, val group: JsonObject?, val candidates: List<Candidate>)
    private val anchors = linkedMapOf<String, String>()

    fun resolve(target: String): Plan {
        requireApi(target.isNotBlank(), "Select a model before sending")
        if (!target.startsWith("group:")) return Plan(target, null, listOf(concrete(target)))
        val group = store.collection("groups").find { it.s("id") == target.removePrefix("group:") }
            ?: throw ApiError(400, "Selected model group is unavailable")
        requireApi(group.b("enabled", true), "Selected model group is disabled")
        val costs = group["memberCosts"] as? JsonObject
        val candidates = group.a("memberModelIds").mapNotNull { raw ->
            val reference = raw.jsonPrimitive.content
            val candidate = try { concrete(reference) } catch (e: ApiError) { if (e.status == 400) null else throw e }
            candidate?.let { it to (costs?.get(reference) as? JsonPrimitive)?.intOrNull }
        }.distinctBy { it.first.id }
        requireApi(candidates.isNotEmpty(), "Model group has no enabled, credentialed text models")
        val strategy = GroupRouting.Strategy.parse(group.s("strategy")) ?: throw ApiError(400, "Unsupported model group strategy")
        val members = candidates.map { GroupRouting.Member(it.first.id, it.second) }
        val first = GroupRouting.select(strategy, members, stickyId = anchors[group.s("id")])!!
        val byId = candidates.associate { it.first.id to it.first }
        val costOf = candidates.associate { it.first.id to it.second }
        val order = listOf(first) + GroupRouting.fallbackOrder(strategy, members.map { it.id }, first, byId.getValue(first).model,
            { byId[it]?.model }, { costOf[it] })
        return Plan(target, group, order.map { byId.getValue(it) })
    }

    /** One advance for each accepted run; never for failed validation or an internal fallback. */
    fun accepted(plan: Plan) {
        val group = plan.group ?: return
        if (group.s("strategy") != "loadBalance") return
        anchors[group.s("id")] = plan.candidates.first().id
        if (anchors.size > 256) anchors.remove(anchors.keys.first())
    }

    private fun concrete(modelId: String): Candidate {
        val available = store.array("providers").flatMap { p ->
            p.a("models").map { p to it.jsonObject }
        }
        val explicit = available.filter { (p, model) -> modelId == "${p.s("id")}:${model.s("id")}" }
        // A qualified identity always wins, even if another provider uses that string as a raw model id.
        val matches = (if (explicit.isNotEmpty()) explicit else available.filter { (_, model) -> modelId == model.s("id") })
            .filter { (_, model) -> model.a("outputModalities").isEmpty() || model.a("outputModalities").any { (it as? JsonPrimitive)?.contentOrNull == "text" } }
            .map { (provider, model) -> provider to model.s("id") }
        requireApi(matches.size == 1, if (matches.isEmpty()) "Selected text model is unavailable" else "Model id is ambiguous; select provider:model")
        val (provider, model) = matches.single()
        requireApi(provider.b("enabled", true), "Selected model provider is disabled")
        requireApi(store.key(provider.s("id")).isNotBlank(), "Save a provider API key first")
        return Candidate("${provider.s("id")}:$model", provider, model)
    }
}
