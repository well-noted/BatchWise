package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.cooking.FinishFlow
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.inventory.CookPlan
import io.github.wellnoted.batchwise.core.inventory.Cooking
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.inventory.ThawPlan
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A prep session's "Done": core's [Cooking.cookEntries] works out what came
 * out of the inventory and which containers go in, and the phone commits it
 * as one batch so one undo puts it all back.
 */
object Cook {
    /**
     * What cooking [entryIds] on [on] does. [cookedGrams] (recipe id → weight
     * of the finished batch, from the portion calculator) sizes each container.
     * Loads only what core reads: those entries, their recipes, the household,
     * the inventory and the match memory.
     */
    fun plan(store: Store, catalog: FoodCatalog, entryIds: List<String>, on: IsoDate, cookedGrams: Map<String, Double> = emptyMap(), wholeDish: Set<String> = emptySet(), boxToday: Boolean = false): CookPlan {
        val entries = entryIds.distinct().mapNotNull(store::planEntry)
        val recipes = entries.mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.distinct().mapNotNull(store::recipe)
        val snapshot = Snapshot(
            library = BatchWiseDocument(recipes = recipes),
            data = HouseholdData(
                household = store.household() ?: Household(),
                plan = entries,
                inventory = store.inventory(),
                ingredientMatches = store.confirmedMatches(),
            ),
        )
        return Cooking.cookEntries(entryIds, on, snapshot, catalog, cookedGrams, wholeDish, boxToday)
    }

    /**
     * Finishing a single-portion meal: [eatNow] records the cooking and marks it eaten; otherwise the portion is boxed for
     * later. [entries] are the planned meals being cooked (none when the recipe isn't planned); returns the log id and the plan.
     */
    fun cookSingle(store: Store, catalog: FoodCatalog, recipe: Recipe, entries: List<PlanEntry>, on: IsoDate, eatNow: Boolean): Pair<Long?, CookPlan> {
        val plan = if (entries.isNotEmpty()) {
            val boxed = plan(store, catalog, entries.map { it.id }, on, boxToday = !eatNow)
            val person = entries.flatMap { it.attendees }.map { it.personId }.distinct()
            if (eatNow) withEatingNow(boxed, person.toSet(), entries, on) else boxed
        } else planUnplanned(store, catalog, recipe, on, eatingNow = if (eatNow) 1 else 0)
        return commit(store, plan, if (eatNow) "Ate ${recipe.title}" else "Cooked ${recipe.title}") to plan
    }

    /**
     * Cooking [recipe] when it isn't planned: [servings] of it (the recipe as
     * written by default), with [leftovers] containers (anyone's) at [location];
     * by default one per serving except the [eatingNow] ones.
     */
    fun planUnplanned(
        store: Store,
        catalog: FoodCatalog,
        recipe: Recipe,
        on: IsoDate,
        eatingNow: Int = 0,
        servings: Double = recipe.servings,
        leftovers: Int = (servings.roundToInt() - eatingNow).coerceAtLeast(0),
        location: StorageLocation = StorageLocation.FRIDGE,
        whole: Boolean = false,
        cookedGrams: Double? = null,
    ): CookPlan {
        val snapshot = Snapshot(
            data = HouseholdData(household = store.household() ?: Household(), inventory = store.inventory(), ingredientMatches = store.confirmedMatches()),
        )
        return Cooking.cookRecipe(recipe, servings, on, snapshot, catalog, leftovers = leftovers, location = location, whole = whole, cookedGrams = cookedGrams)
    }

    /**
     * [plan]'s changes with [people] eating a portion now, in the same batch so
     * one undo covers both. Someone with the meal planned on [on] has it marked
     * eaten (it was never boxed up), the one nearest [nowMinute] (minutes after
     * midnight) when there are several; anyone else's comes out of their new
     * container, fridge first.
     */
    fun withEatingNow(plan: CookPlan, people: Set<String>, entries: List<PlanEntry>, on: IsoDate, nowMinute: Int = LocalTime.now().let { it.hour * 60 + it.minute }): CookPlan {
        var changes = plan.changes
        var leftovers = plan.leftovers
        for (pid in people) {
            val today = entries.filter { it.date == on && it.attendees.any { a -> a.personId == pid } }
                .minByOrNull { abs(ThawPlan.mealMinute(it.occasionId) - nowMinute) }
            if (today != null) {
                changes = changes + Change.SetEaten(today.id, pid, on, true)
                continue
            }
            val box = plan.leftovers.filter { it.personId == pid }.minByOrNull { it.location == StorageLocation.FREEZER } ?: continue
            changes = changes.mapNotNull { c ->
                when {
                    c is Change.UpsertInventoryItem && c.item.id == box.id -> {
                        val left = (c.item.quantity?.amount ?: 1.0) - 1
                        if (left <= 1e-9) null else c.copy(item = c.item.copy(quantity = c.item.quantity?.copy(amount = left)))
                    }
                    c is Change.AdjustInventory && c.id == box.id -> if (c.by - 1 <= 1e-9) null else c.copy(by = c.by - 1)
                    else -> c
                }
            }
            leftovers = leftovers.mapNotNull { if (it.id != box.id) it else it.adjusted(-1.0).takeIf { b -> (b.quantity?.amount ?: 0.0) > 1e-9 } }
        }
        return plan.copy(changes = changes, leftovers = leftovers)
    }

    /** Which way finishing [recipe] goes, from the planned meals [entries] still to cook. */
    fun finishFlow(recipe: Recipe, entries: List<PlanEntry>) = FinishFlow.forEntries(entries, recipe.servings)

    /** Commits [plan]; the log id, for undo. */
    fun commit(store: Store, plan: CookPlan, summary: String): Long? = if (plan.changes.isEmpty()) null else store.commit(summary, plan.changes)

    /** "2 containers in the fridge, 1 in the freezer". */
    fun madeText(plan: CookPlan): String {
        val by = plan.leftovers.groupBy { it.location }.mapValues { (_, items) -> items.sumOf { it.quantity?.amount ?: 1.0 }.roundToInt() }
        if (by.isEmpty()) return "No containers"
        return by.entries.joinToString(", ") { (where, n) -> "$n container${if (n == 1) "" else "s"} in the ${where.name.lowercase()}" }
    }
}
