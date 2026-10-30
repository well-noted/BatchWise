package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.household.PlanEntry

/** What follows finishing a recipe in Cooking Mode. */
enum class FinishFlow {
    /** Several portions or several people: a short celebration, then the weigh-the-batch / portion dialog. */
    CELEBRATE_AND_WEIGH,

    /** One meal for one person: no weighing, just "Eat it now?" with eat now / save for later. */
    EAT_OR_SAVE;

    companion object {
        private const val EPS = 1e-6

        /** One person with at most one portion is a single-portion meal; anything more is a batch. */
        fun of(people: Int, portions: Double): FinishFlow =
            if (people <= 1 && portions <= 1.0 + EPS) EAT_OR_SAVE else CELEBRATE_AND_WEIGH

        /**
         * For the planned meals being cooked (the ones not cooked yet): all their attendees' servings added up, so the same
         * recipe planned for several days or for several people is a batch. Nothing planned is judged by [servings], what the
         * recipe makes.
         */
        fun forEntries(entries: List<PlanEntry>, servings: Double): FinishFlow {
            val attendees = entries.flatMap { it.attendees }
            if (attendees.isEmpty()) return of(1, servings)
            return of(attendees.map { it.personId }.distinct().size, attendees.sumOf { it.servings })
        }
    }
}
