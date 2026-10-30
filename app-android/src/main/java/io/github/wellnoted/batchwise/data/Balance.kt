package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.people.Body
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.planning.BalanceResult
import io.github.wellnoted.batchwise.core.planning.BalanceSettings
import io.github.wellnoted.batchwise.core.planning.Balancing
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.EatenMark
import java.time.LocalDate

/**
 * Calorie balancing on the phone (core [Balancing]): each member's balanced
 * targets from what the household recorded, the calculator for the portions
 * people are shown, and changing someone's settings.
 */
object Balance {
    /**
     * [personId]'s balancing as of [today], from the plan, eaten marks and
     * drink counts on this phone. [settings] in place of theirs (turned on, say)
     * shows what balancing would do.
     */
    fun forPerson(store: Store, catalog: FoodCatalog, personId: String, today: IsoDate = LocalDate.now().toString(), settings: BalanceSettings? = null, household: Household? = store.household()): BalanceResult? {
        val h = household ?: return null
        val from = IsoDates.plusDays(today, -Balancing.LOOK_BACK_DAYS)
        val to = IsoDates.plusDays(today, BalanceSettings.MAX_SPREAD)
        val plan = store.planEntries(from, to)
        val dates = plan.associate { it.id to it.date }
        val eaten = store.eaten(from, to).mapNotNull { (entryId, pid) -> dates[entryId]?.let { EatenMark(entryId, pid, it) } }
        return Balancing.forPerson(
            personId, today, h, plan, eaten, store.plannedDrinks(from, to), store.drinkCounts(from, to), store.inventory(),
            store::recipe, catalog, settings,
        )
    }

    /** Balancing for each member who has it on. */
    fun forHousehold(store: Store, catalog: FoodCatalog, household: Household, today: IsoDate = LocalDate.now().toString()): Map<String, BalanceResult> =
        household.people.filter { it.kind == PersonKind.MEMBER && it.balancing.enabled }
            .mapNotNull { p -> forPerson(store, catalog, p.id, today, household = household)?.let { p.id to it } }.toMap()

    /** The calculator for portions on the plate: balanced targets for those who have it on. Shopping and cooking use the plain one. */
    fun calculator(store: Store, catalog: FoodCatalog, household: Household, today: IsoDate = LocalDate.now().toString(), plan: List<io.github.wellnoted.batchwise.core.household.PlanEntry> = emptyList()): PlanCalculator {
        val balances = forHousehold(store, catalog, household, today)
        return if (balances.isEmpty()) PlanCalculator(household, store::recipe, catalog, plan = plan) else Balancing.calculator(household, store::recipe, catalog, balances, plan)
    }

    /**
     * Marks [entry] eaten (or not) by [personId]. A meal from a box takes the
     * share of a container their balanced serving is, so the rest stays as leftovers.
     */
    fun setEaten(store: Store, catalog: FoodCatalog, entry: PlanEntry, personId: String, on: Boolean): Long? {
        val fromBox = entry.fromContainer || entry.source is MealSource.Leftover
        val share = if (!fromBox) 1.0 else store.household()?.person(personId)?.takeIf { it.balancing.enabled }
            ?.let { forPerson(store, catalog, personId)?.factor(entry.date) } ?: 1.0
        return store.setEaten(entry, personId, on, catalog, share)
    }

    /** Changes [personId]'s balancing settings, as one undoable change. Returns the undo id, or null when nothing changed. */
    fun set(store: Store, personId: String, settings: BalanceSettings): Long? {
        val person = store.household()?.person(personId) ?: return null
        val next = settings.normalized()
        if (next == person.balancing) return null
        val summary = when {
            next.enabled && !person.balancing.enabled -> "Turn on calorie balancing for ${person.name}"
            !next.enabled && person.balancing.enabled -> "Turn off calorie balancing for ${person.name}"
            else -> "Change calorie balancing for ${person.name}"
        }
        return store.commit(summary, listOf(Change.UpsertPerson(person.copy(balancing = next))))
    }

    /**
     * Sets [personId]'s calorie target to what [body] works out to (keeping
     * their goal), and keeps the body details for next time. They can still
     * change the number by hand.
     */
    fun useSuggested(store: Store, personId: String, body: Body): Long? {
        val person = store.household()?.person(personId) ?: return null
        val withBody = person.copy(body = body)
        val kcal = withBody.suggestedKcal() ?: return null
        return store.commit("Work out ${person.name}'s calories", listOf(Change.UpsertPerson(withBody.copy(kcalOverride = Math.round(kcal).toDouble()))))
    }
}
