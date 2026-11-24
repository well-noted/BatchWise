package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.inventory.IsoDateTime
import io.github.wellnoted.batchwise.core.inventory.ThawPlan
import io.github.wellnoted.batchwise.core.inventory.ThawSchedule
import io.github.wellnoted.batchwise.core.inventory.ThawStep
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * "What needs defrosting": core's [ThawPlan] for the planned meals in a range,
 * with other people's containers left out per [Kitchen.visible].
 */
object Thaw {
    /** Now, in the form [ThawPlan] takes: local time to the minute. */
    fun now(): IsoDateTime = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm"))

    /**
     * The thaw schedule for [from]..[to]. Loads what core reads: the plan
     * from today (or [from]) to [to], those entries' recipes, their eaten
     * marks, the inventory, the household and the match memory.
     */
    fun load(store: Store, catalog: FoodCatalog, from: IsoDate, to: IsoDate, now: IsoDateTime = now()): ThawSchedule {
        val today = now.take(10)
        val start = minOf(today, from)
        // Thawing is the household's freezer: its own meals, not a trip's.
        val plan = if (start <= to) store.scopedPlanEntries(start, to, io.github.wellnoted.batchwise.core.household.PlanScope.Home) else emptyList()
        val recipes = plan.mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.distinct().mapNotNull(store::recipe)
        val eaten = if (start <= to) store.eaten(start, to) else emptySet()
        val dates = plan.associate { it.id to it.date }
        val household = store.household() ?: Household()
        val inventory = store.inventory()
        val snapshot = Snapshot(
            library = BatchWiseDocument(recipes = recipes),
            data = HouseholdData(
                household = household,
                plan = plan,
                inventory = inventory,
                ingredientMatches = store.confirmedMatches(),
                eaten = eaten.map { (entry, person) -> EatenMark(entry, person, dates[entry] ?: today) },
            ),
        )
        val schedule = ThawPlan.forRange(from, to, snapshot, catalog, now)
        val me = ThisPhone.personId(store, household)
        val everyone = Kitchen.showEveryone(store)
        val items = inventory.associateBy { it.id }
        return schedule.copy(steps = schedule.steps.filter { step -> items[step.itemId]?.let { Kitchen.visible(it, me, everyone) } ?: true })
    }

    /** Steps to do by tonight: due, too late, or planned for this evening. */
    fun tonight(s: ThawSchedule, today: IsoDate): List<ThawStep> = s.steps.filter { it.status != "planned" || it.moveBy.take(10) <= today }

    /** The rest, by the evening they go in. */
    fun later(s: ThawSchedule, today: IsoDate): Map<IsoDate, List<ThawStep>> =
        (s.steps - tonight(s, today).toSet()).groupBy { it.moveBy.take(10) }.toSortedMap()

    /** Taking it out: the whole item, or [ThawStep.count] of it split off as its own item. */
    fun moveChange(step: ThawStep, today: IsoDate): Change =
        Change.MoveInventory(step.itemId, step.to, today, count = step.count, newId = step.count?.let { Kitchen.newId() }, name = step.name)
}
