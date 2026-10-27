package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.PlannedDrink

/**
 * Adding and counting drinks the way people say it, as changes that undo
 * together: a drink someone's on is one they had at least one of. The phone
 * and the server both go through here.
 */
object DrinkChanges {
    /** The most of one drink anyone can have on a day (see [DrinkCount]). */
    const val MOST = 100.0

    /**
     * Puts [planned] on the plan and counts one more for each of its people.
     * When the same drink is already there ([existing], with what people had in
     * [counts]), it's changed to [planned] keeping everyone already on it, so
     * adding it again adds one to the count instead of making a new card.
     * [planned] should already leave out anyone who may not have it.
     */
    fun add(planned: PlannedDrink, existing: PlannedDrink?, counts: List<DrinkCount>): List<Change> {
        val had = existing?.let { DrinkCount.withDefaults(listOf(it), counts.filter { c -> c.drinkId == it.id }) }.orEmpty()
        val people = (existing?.people.orEmpty() + planned.people).distinct()
        val drink = planned.copy(people = people, entryId = planned.entryId ?: existing?.entryId)
        return listOf(Change.UpsertPlannedDrink(drink)) + planned.people.distinct().map { p ->
            val now = had.firstOrNull { it.personId == p }?.count ?: 0.0
            Change.SetDrinkCount(drink.id, p, (now + 1).coerceAtMost(MOST))
        }
    }

    /**
     * [personId] had [count] of [drink]. Counting someone who isn't on it puts
     * them on it. None takes them off it, and when nobody's left who had any
     * (in [counts]), the drink comes off the plan.
     */
    fun setCount(drink: PlannedDrink, counts: List<DrinkCount>, personId: String, count: Double): List<Change> {
        val set = Change.SetDrinkCount(drink.id, personId, count)
        if (count > 0) return listOfNotNull(drink.takeIf { personId !in it.people }?.let { Change.UpsertPlannedDrink(it.copy(people = it.people + personId)) }, set)
        val left = drink.people - personId
        val othersHad = counts.any { it.drinkId == drink.id && it.personId != personId && it.count > 0 }
        if (left.isEmpty() && !othersHad) return listOf(Change.DeletePlannedDrink(drink.id))
        return listOf(set, Change.UpsertPlannedDrink(drink.copy(people = left)))
    }
}
