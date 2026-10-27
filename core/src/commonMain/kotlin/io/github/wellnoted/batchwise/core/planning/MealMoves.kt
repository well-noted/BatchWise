package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.inventory.Leftovers
import io.github.wellnoted.batchwise.core.inventory.ShelfLife
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot

/**
 * Putting a meal in a slot that already has a planned recipe meal. The food
 * for that meal was bought, or cooked, so it isn't dropped: it moves to a
 * later day, and stays in prep, on the shopping list and with its containers.
 *
 * Where it goes, for the people it no longer feeds:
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
     * Places [meals] in the plan of [s]. Each replaces an entry with its own
     * id (same day, occasion and people); [replacing] names one more entry
     * they take the place of, as when a meal is swapped on the phone. A
     * planned recipe meal sharing a slot with one of them is pushed out for
     * the people they share. What's pushed out moves when it can (see above).
     */
    fun place(s: Snapshot, meals: List<PlanEntry>, today: IsoDate, replacing: String? = null): Placing {
        val ids = meals.map { it.id }.toSet()
        val recipes = meals.mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.toSet()
        val eaten = s.data.eaten.map { it.entryId }.toSet()
        fun movable(e: PlanEntry) = e.source is MealSource.FromRecipe && e.date >= today && e.id !in eaten &&
            (e.source as MealSource.FromRecipe).recipeId !in recipes

        val dropped = mutableListOf<Change>()
        val stays = mutableListOf<PlanEntry>()
        val pushed = mutableListOf<Pair<PlanEntry, List<Attendee>>>()
        for (e in s.data.plan) {
            val people = when {
                e.id in ids || e.id == replacing -> e.attendees
                !movable(e) -> continue
                else -> {
                    val taken = meals.filter { it.date == e.date && it.occasionId == e.occasionId }.flatMap { m -> m.attendees.map { it.personId } }.toSet()
                    e.attendees.filter { it.personId in taken }.ifEmpty { continue }
                }
            }
            if (e.id !in ids) dropped += Change.DeletePlanEntry(e.id)
            if (!movable(e)) continue
            val rest = e.attendees - people.toSet()
            if (rest.isNotEmpty()) stays += e.copy(id = PlanEntry.idFor(e.date, e.occasionId, rest.map { it.personId }), attendees = rest)
            pushed += e to people
        }

        val gone = dropped.map { (it as Change.DeletePlanEntry).id }.toSet() + ids
        val plan = (s.data.plan.filter { it.id !in gone } + stays + meals).toMutableList()
        val last = plan.maxOfOrNull { it.date } ?: today
        val moved = pushed.map { (e, people) ->
            val (date, occasion) = destination(s, plan, e, people.map { it.personId }, last)
            val to = e.copy(id = PlanEntry.idFor(date, occasion, people.map { it.personId }), date = date, occasionId = occasion, attendees = people)
            plan += to
            Moved(e, to, useBy(s, to))
        }
        return Placing(dropped + stays.map { Change.UpsertPlanEntry(it) } + meals.map { Change.UpsertPlanEntry(it) } + moved.map { Change.UpsertPlanEntry(it.to) }, moved)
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
