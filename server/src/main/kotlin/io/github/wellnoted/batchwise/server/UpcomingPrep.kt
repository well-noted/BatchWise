package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.inventory.BeanPrep
import io.github.wellnoted.batchwise.core.inventory.Beans
import io.github.wellnoted.batchwise.core.inventory.ThawPlan
import io.github.wellnoted.batchwise.core.inventory.UpcomingPrep
import io.github.wellnoted.batchwise.core.inventory.UpcomingPrepItem
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.core.units.UnitSystem
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.web.ApiJson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Prep to do ahead of a planned meal, worked out from the plan, the inventory and the process templates. The rules are in
// core (core/inventory/BeanPrep.kt); nothing is stored.

const val MAX_PREP_DAYS = 31

/**
 * Upcoming prep for the next [daysAhead] days (default 7), soonest start first, as JSON: each item's fields plus its amounts
 * written in [system], a sentence for people, and the start_process call that begins it. [now] is the user's local time.
 */
fun BatchWiseService.upcomingPrep(
    p: Principal, daysAhead: Int = 7, now: String? = null, system: UnitSystem = UnitSystem.US,
    soak: Boolean = false, releaseMinutes: Int = BeanPrep.DEFAULT_RELEASE_MINUTES,
): JsonElement {
    listOf(Domain.PLAN, Domain.RECIPES, Domain.INVENTORY, Domain.HOUSEHOLD).forEach { requireRead(p, it) }
    require(daysAhead in 0..MAX_PREP_DAYS) { "days_ahead is 0 to $MAX_PREP_DAYS" }
    require(releaseMinutes in 0..60) { "release_minutes is 0 to 60" }
    val at = now?.trim()?.takeIf { it.isNotEmpty() } ?: nowMinute()
    ThawPlan.parse(at)
    val s = snapshot
    val homemade = s.data.household.homemadeBeans
    val items = if (!homemade) emptyList() else {
        val from = at.take(10)
        val entries = plan(from, IsoDates.plusDays(from, daysAhead)).filter { it.source is MealSource.FromRecipe && it.cookedOn == null }
        val catalog = catalog(s)
        val needs = UpcomingPrep.needs(
            entries, calculator(s).demands(entries),
            recipeIdOf = { (it.source as MealSource.FromRecipe).recipeId },
            recipeTitle = { id -> s.library.recipes.firstOrNull { it.id == id }?.title },
            catalog = catalog,
            recipeMinutes = { id -> s.library.recipes.firstOrNull { it.id == id }?.prepMinutes },
        )
        UpcomingPrep.compute(needs, UpcomingPrep.stock(s.data.inventory, s.data.ingredientMatches, catalog), at, homemade = true, daysAhead = daysAhead, soak = soak, releaseMinutes = releaseMinutes)
    }
    return buildJsonObject {
        put("enabled", homemade)
        put("now", at)
        if (!homemade) {
            put("note", "The household hasn't turned on \"prefer homemade beans\", so nothing is prompted. A person turns it on in the app (Kitchen) or with set_homemade_beans.")
        }
        put("items", buildJsonArray { items.forEach { add(view(it, system)) } })
    }
}

private fun view(item: UpcomingPrepItem, system: UnitSystem): JsonObject {
    val base = ApiJson.encodeToJsonElement(UpcomingPrepItem.serializer(), item) as JsonObject
    return buildJsonObject {
        base.filterKeys { it != "start" }.forEach { (k, v) -> put(k, v) }
        put("needed_text", Beans.weightText(item.neededCookedGrams, system))
        put("dry_text", Beans.weightText(item.dryGrams, system))
        put("reason", item.reason(system))
        put("start_process", buildJsonObject {
            put("tool", item.start.tool)
            put("arguments", buildJsonObject {
                put("template", item.start.template)
                put("bean_type", item.start.beanType)
                put("amount", item.start.amount)
                put("unit", item.start.unit)
                put("soak", item.start.soak)
                put("release_minutes", item.start.releaseMinutes)
                put("name", item.start.name)
            })
        })
    }
}

/** Turns "prefer homemade beans" on or off for the household as one change (applied or proposed). */
suspend fun BatchWiseService.setHomemadeBeans(p: Principal, on: Boolean): SubmitResult {
    val change = Change.SetHomemadeBeans(on)
    return submit(p, change.describe(), listOf(change))
}
