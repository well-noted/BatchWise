package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.inventory.Leftovers
import io.github.wellnoted.batchwise.core.inventory.ShelfLife
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot

/**
 * Putting a meal in the plan. A slot (a day's occasion) can hold several
 * meals for the same people, so a meal that is added lands beside the ones
 * already there and nothing is pushed out. Only an explicit swap replaces: a
 * meal with the id of one already planned (see [PlanEntry.freeId] for ids
 * that don't), or one named in `replacing`.
 *
 * What a swap replaces is a planned recipe meal whose food was bought or
 * cooked, so it isn't dropped: it moves to a later day, and stays in prep, on
 * the shopping list and with its containers. Where it goes, for the people it
 * no longer feeds:
 * 1. the next day in the plan with the same occasion free for all of them;
 * 2. else the next free comparable occasion (lunch and dinner stand in for
 *    each other, snacks for snacks), later the same day first;
 * 3. else the same occasion on the first free day after the plan's last day.
 * "Free" means none of them has anything planned there, skipped meals
 * included, and the occasion is in their day that day. The plan runs to the
 * last day anything is planned.
 *
 * Only recipe meals from today on that nobody has eaten move, and only when
 * what replaces them is something else (a meal out, another recipe, skipping
 * it). Anything else is replaced as before. Taking a meal off for good is a
 * plain [Change.DeletePlanEntry]: its containers stay in the inventory.
 *
 * [moveToOccasion] is the other way a meal changes slot: the same meal, kept
 * whole, at another food occasion.
 */
object MealMoves {
    /**
     * [from] now planned as [to]. [useBy] is set when it's eaten from
     * containers that go off before [to]'s day: it moves anyway, and whoever
     * moved it is told.
     */
    data class Moved(val from: PlanEntry, val to: PlanEntry, val useBy: IsoDate? = null)

    /** The changes that put the meals in and move what they push out, as one batch, and what moved. */
    data class Placing(val changes: List<Change>, val moved: List<Moved>)

    private val MAINS = listOf("lunch", "dinner", "meal")

    /**
     * Places [meals] in the plan of [s]. A meal whose id is already planned
     * replaces that entry; [replacing] names more entries they take the place
     * of, as when a meal is swapped on the phone. Anything else is added
     * beside what's in its slot. What's replaced moves when it can (see above).
     */
    fun place(s: Snapshot, meals: List<PlanEntry>, today: IsoDate, replacing: Collection<String> = emptyList()): Placing {
        val ids = meals.map { it.id }.toSet()
        val recipes = meals.mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.toSet()
        val eaten = s.data.eaten.map { it.entryId }.toSet()
        fun movable(e: PlanEntry) = e.source is MealSource.FromRecipe && e.date >= today && e.id !in eaten &&
            (e.source as MealSource.FromRecipe).recipeId !in recipes

        val dropped = mutableListOf<Change>()
        val pushed = mutableListOf<PlanEntry>()
        for (e in s.data.plan) {
            if (e.id !in ids && e.id !in replacing) continue
            if (e.id !in ids) dropped += Change.DeletePlanEntry(e.id)
            if (movable(e)) pushed += e
        }

        val gone = dropped.map { (it as Change.DeletePlanEntry).id }.toSet() + ids
        val plan = (s.data.plan.filter { it.id !in gone } + meals).toMutableList()
        val last = plan.maxOfOrNull { it.date } ?: today
        val moved = pushed.map { e ->
            val people = e.attendees
            val (date, occasion) = destination(s, plan, e, people.map { it.personId }, last)
            val to = e.copy(id = PlanEntry.freeId(PlanEntry.idFor(date, occasion, people.map { it.personId }), plan.map { it.id }), date = date, occasionId = occasion)
            plan += to
            Moved(e, to, useBy(s, to))
        }
        return Placing(dropped + meals.map { Change.UpsertPlanEntry(it) } + moved.map { Change.UpsertPlanEntry(it.to) }, moved)
    }

    /** [place] swapping out the one entry [replacing], as the phone's swap does. */
    fun place(s: Snapshot, meals: List<PlanEntry>, today: IsoDate, replacing: String?): Placing =
        place(s, meals, today, listOfNotNull(replacing))

    /**
     * The changes that put planned meal [entryId] at [occasionId] (on [date]
     * when given, else its own day), as the same meal: its cooked state,
     * what's been eaten, its weight, shares and drinks all go with it. Meals
     * already at that occasion keep their place, so it joins them. Empty when
     * it's already there. Drinks, the `drinks` occasion, aren't meals: nothing
     * moves into or out of it.
     */
    fun moveToOccasion(s: Snapshot, entryId: String, occasionId: String, date: IsoDate? = null): List<Change> {
        val entry = s.data.plan.firstOrNull { it.id == entryId }
            ?: throw IllegalArgumentException(
                if (s.data.drinks.any { it.id == entryId }) "$entryId is a drink; drinks can't be moved to a meal"
                else "there's no planned meal $entryId",
            )
        require(occasionId.isNotBlank()) { "say which occasion to move it to" }
        require(occasionId != PlannedDrink.ON_ITS_OWN && entry.occasionId != PlannedDrink.ON_ITS_OWN) {
            "a meal can't move to or from drinks (the '${PlannedDrink.ON_ITS_OWN}' occasion)"
        }
        val day = date?.let(::requireIsoDate) ?: entry.date
        if (day == entry.date && occasionId == entry.occasionId) return emptyList()
        val people = entry.attendees.map { it.personId }
        val id = PlanEntry.freeId(PlanEntry.idFor(day, occasionId, people), s.data.plan.filter { it.id != entry.id }.map { it.id })
        val to = entry.copy(id = id, date = day, occasionId = occasionId)

        val changes = mutableListOf<Change>(Change.DeletePlanEntry(entry.id), Change.UpsertPlanEntry(to))
        // Eaten marks are keyed by the entry id, so they follow it.
        s.data.eaten.filter { it.entryId == entry.id }.forEach {
            changes += Change.SetEaten(entry.id, it.personId, it.date, false)
            changes += Change.SetEaten(id, it.personId, it.date, true)
        }
        // A drink added from the meal goes with it, counts included.
        s.data.drinks.filter { it.entryId == entry.id }.forEach { d ->
            val moved = d.copy(id = PlannedDrink.idFor(day, occasionId, d.drink.name), date = day, occasionId = occasionId, entryId = id)
            changes += Change.DeletePlannedDrink(d.id)
            changes += Change.UpsertPlannedDrink(moved)
            s.data.drinkCounts.filter { it.drinkId == d.id }.forEach { changes += Change.SetDrinkCount(moved.id, it.personId, it.count) }
        }
        return changes
    }

    /** Where [e] goes for [people], given the plan as it will be. */
    private fun destination(s: Snapshot, plan: List<PlanEntry>, e: PlanEntry, people: List<String>, last: IsoDate): Pair<IsoDate, String> {
        val h = s.data.household
        fun inDay(date: IsoDate, occasion: String) = people.all { p ->
            // An extra meal that isn't in their day where it was can go at its own occasion on any day.
            h.templateFor(p, date).occasions.any { it.id == occasion } ||
                (occasion == e.occasionId && h.templateFor(p, e.date).occasions.none { it.id == occasion })
        }
        fun free(date: IsoDate, occasion: String) = inDay(date, occasion) &&
            plan.none { it.date == date && it.occasionId == occasion && it.attendees.any { a -> a.personId in people } }
        val later = if (last > e.date) IsoDates.range(IsoDates.plusDays(e.date, 1), last) else emptyList()

        later.firstOrNull { free(it, e.occasionId) }?.let { return it to e.occasionId }

        val alike = when {
            e.occasionId in MAINS -> MAINS - e.occasionId
            e.occasionId.startsWith("snack") -> h.dayTemplates.flatMap { t -> t.occasions.map { it.id } }.filter { it.startsWith("snack") && it != e.occasionId }.distinct()
            else -> emptyList()
        }
        if (alike.isNotEmpty()) {
            val order = h.templateFor(people.first(), e.date).occasions.map { it.id }
            val here = order.indexOf(e.occasionId)
            alike.filter { here >= 0 && order.indexOf(it) > here }.firstOrNull { free(e.date, it) }?.let { return e.date to it }
            for (d in later) alike.firstOrNull { free(d, it) }?.let { return d to it }
        }

        // After the plan: the first day it fits, or the day after the plan if it never does in a fortnight.
        val after = IsoDates.plusDays(maxOf(last, e.date), 1)
        return ((0 until 14).map { IsoDates.plusDays(after, it) }.firstOrNull { free(it, e.occasionId) } ?: after) to e.occasionId
    }

    /** The use-by of the first container someone eats [to] from, when it's before [to]'s day. */
    private fun useBy(s: Snapshot, to: PlanEntry): IsoDate? {
        if (to.cookedOn == null) return null
        val recipeId = (to.source as MealSource.FromRecipe).recipeId
        val recipe = s.library.recipes.firstOrNull { it.id == recipeId }
        return to.attendees.mapNotNull { a -> Leftovers.candidates(recipeId, a.personId, s.data.inventory).firstOrNull() }
            .mapNotNull { ShelfLife.useBy(it, null, recipe).date }
            .minOrNull()?.takeIf { it < to.date }
    }
}
