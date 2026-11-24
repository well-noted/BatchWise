package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.inventory.BeanPrep
import io.github.wellnoted.batchwise.core.inventory.BeanType
import io.github.wellnoted.batchwise.core.inventory.IsoDateTime
import io.github.wellnoted.batchwise.core.inventory.Processes
import io.github.wellnoted.batchwise.core.inventory.UpcomingPrep
import io.github.wellnoted.batchwise.core.inventory.UpcomingPrepItem
import io.github.wellnoted.batchwise.core.state.Change

/**
 * Prep to start ahead of a planned meal (cooking dried beans), for the notifications panel. The rules are core's
 * [UpcomingPrep]: worked out fresh from the plan, the inventory and the household's setting, never stored.
 */
object PrepWarnings {
    /** Upcoming prep for the next [daysAhead] days. Empty unless the household prefers homemade beans. */
    fun items(store: Store, catalog: FoodCatalog, now: IsoDateTime = Thaw.now(), daysAhead: Int = 7): List<UpcomingPrepItem> {
        val household = store.household() ?: return emptyList()
        if (!household.homemadeBeans) return emptyList()
        val from: IsoDate = now.take(10)
        val entries = store.scopedPlanEntries(from, IsoDates.plusDays(from, daysAhead), io.github.wellnoted.batchwise.core.household.PlanScope.Home)
            .filter { it.source is MealSource.FromRecipe && it.cookedOn == null }
        val calc = PlanCalculator(household, store::recipe, catalog, plan = entries)
        val needs = UpcomingPrep.needs(
            entries, calc.demands(entries),
            recipeIdOf = { (it.source as MealSource.FromRecipe).recipeId },
            recipeTitle = { id -> store.recipe(id)?.title },
            catalog = catalog,
            recipeMinutes = { id -> store.recipe(id)?.prepMinutes },
        )
        val stock = UpcomingPrep.stock(store.inventory(), store.confirmedMatches(), catalog)
        return UpcomingPrep.compute(needs, stock, now, homemade = true, daysAhead = daysAhead)
    }

    fun homemadeBeans(store: Store): Boolean = store.household()?.homemadeBeans == true

    /** Switches it, as a household change that syncs, so every phone and agent sees it. */
    fun setHomemadeBeans(store: Store, on: Boolean): Long? {
        val change = Change.SetHomemadeBeans(on)
        return store.commit(change.describe(), listOf(change))
    }

    /**
     * Starts the batch: a "Cook dried beans" process in the inventory, with the dry weight in its note. Nothing is counted as cooked
     * beans until it's finished and someone says how much.
     */
    fun startChange(type: BeanType, dryGrams: Double, soak: Boolean, on: IsoDate, releaseMinutes: Int = BeanPrep.DEFAULT_RELEASE_MINUTES): Change.StartProcess =
        Change.StartProcess(
            Processes.start(BeanPrep.spec(type, soak, releaseMinutes), Kitchen.newId(), "Cooked ${type.label}", on, notes = BeanPrep.note(type, dryGrams, soak)),
        )
}
