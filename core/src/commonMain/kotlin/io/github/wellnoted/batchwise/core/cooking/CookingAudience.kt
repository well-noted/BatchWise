package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips

/**
 * Who a recipe is being cooked for in Cooking Mode: the planned meal's
 * [entries] (the amounts come from portioning those) and the words for it.
 */
data class CookingAudience(val entries: List<PlanEntry>, val label: String) {
    companion object {
        /**
         * The plan decides, not whoever holds the phone: the entries for [recipeId] today, else on the nearest
         * later day, else null (it isn't planned, so the caller falls back to this phone's person or one serving).
         * Several entries on that day are cooked together.
         *
         * One attendee: "Thomas's portion". One person with several portions: "2 portions". Several people:
         * "Thomas, Sam and Alex", or "everyone" when that is every household member.
         */
        fun choose(recipeId: String, plan: List<PlanEntry>, today: IsoDate, household: Household): CookingAudience? {
            val mine = plan.filter { (it.source as? MealSource.FromRecipe)?.recipeId == recipeId && it.attendees.isNotEmpty() }
            val day = mine.filter { it.date == today }.ifEmpty {
                val next = mine.filter { it.date > today }.minOfOrNull { it.date } ?: return null
                mine.filter { it.date == next }
            }
            val attendees = day.flatMap { it.attendees }
            val people = attendees.map { it.personId }.distinct()
            fun name(id: String) = household.person(id)?.name ?: "someone"
            val label = when {
                attendees.size == 1 -> "${name(people.single())}'s portion"
                people.size == 1 -> "${attendees.size} portions"
                else -> {
                    // Everyone is everyone in the party eating: the household's members at home, or a trip's travellers.
                    val tripId = Trips.sharedTrip(household, people)
                    val members = if (tripId == null) Trips.homeMembers(household).map { it.id } else Trips.people(household, PlanScope.OnTrip(tripId)).map { it.id }
                    if (members.isNotEmpty() && people.containsAll(members)) "everyone" else names(people.map(::name))
                }
            }
            return CookingAudience(day, label)
        }

        /** "Thomas, Sam and Alex". */
        fun names(names: List<String>): String =
            if (names.size <= 1) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()
    }
}
