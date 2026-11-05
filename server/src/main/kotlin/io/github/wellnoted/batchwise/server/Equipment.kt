package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.cooking.Appliances
import io.github.wellnoted.batchwise.core.cooking.ApplianceType
import io.github.wellnoted.batchwise.core.cooking.CookingReference
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put

/** An appliance type from an id ("DOUBLE_OVEN") or its name ("double oven", "Instant Pot"), or null. */
fun applianceTypeOf(text: String): ApplianceType? {
    val t = text.trim().lowercase().replace(Regex("""[\s-]+"""), "_")
    return ApplianceType.entries.firstOrNull { it.name.lowercase() == t || it.label.lowercase().replace(Regex("""[\s-]+"""), "_") == t }
        ?: if (t in setOf("burner", "burners", "large_burner", "stove_burner")) ApplianceType.LARGE_BURNER else if (t in setOf("instantpot", "pressure_cooker")) ApplianceType.INSTANT_POT else null
}

/** The household's equipment as JSON: each kind with its count, and every kind that can be set. */
fun equipmentJson(h: Household): JsonArray = buildJsonArray {
    ApplianceType.entries.forEach { t ->
        addJsonObject {
            put("type", t.name.lowercase()); put("label", t.label); put("count", Appliances.count(h.appliances, t)); put("max", t.max)
        }
    }
}

/** Sets how many of one appliance the household has (0 removes it), as one change (applied or proposed). */
suspend fun BatchWiseService.setAppliance(p: Principal, type: String, count: Int): SubmitResult {
    val t = applianceTypeOf(type) ?: throw IllegalArgumentException("type is one of ${ApplianceType.entries.joinToString { it.name.lowercase() }}")
    require(count in 0..t.max) { "count for ${t.label.lowercase()} is 0 to ${t.max}" }
    val change = Change.SetAppliance(t, count)
    return submit(p, change.describe(), listOf(change))
}

suspend fun BatchWiseService.setInstantPotBeans(p: Principal, on: Boolean): SubmitResult {
    val change = Change.SetInstantPotBeans(on)
    return submit(p, change.describe(), listOf(change))
}

/** Cooking times from the built-in reference for foods matching [query] (all of them when blank), as JSON. */
fun cookingTimesJson(query: String?): JsonElement {
    val q = query?.trim()?.lowercase().orEmpty()
    val found = CookingReference.ALL.filter { q.isEmpty() || it.matches(q) || it.label.lowercase().contains(q) || it.kind.name.lowercase() == q }
    return buildJsonArray {
        found.forEach { s ->
            addJsonObject {
                put("id", s.id); put("food", s.label); put("kind", s.kind.name.lowercase()); put("stovetop_minutes", s.stovetopMinutes)
                s.pressureMinutes?.let { put("instant_pot_high_pressure_minutes", it); put("instant_pot_natural_release_minutes", s.releaseMinutes) }
                if (s.tip.isNotEmpty()) put("tip", JsonPrimitive(s.tip))
            }
        }
    }
}
