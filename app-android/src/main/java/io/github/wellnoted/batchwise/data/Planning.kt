package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.state.Change

object Planning {
    /** The id scheme agents use too, so re-adding the same people to the same slot replaces the entry. */
    fun entryId(date: IsoDate, occasionId: String, people: List<String>) = "$date:$occasionId:${people.sorted().joinToString("+")}"

    fun entry(date: IsoDate, occasionId: String, recipeId: String, attendees: List<Attendee>) =
        PlanEntry(entryId(date, occasionId, attendees.map { it.personId }), date, occasionId, MealSource.FromRecipe(recipeId), attendees)

    /** Saves [entry], replacing [replacing] when it was a different slot. One logged batch. */
    fun save(store: Store, entry: PlanEntry, title: String, replacing: String? = null): Long? = store.commit(
        "Plan $title for ${entry.date} ${entry.occasionId}",
        listOfNotNull(replacing?.takeIf { it != entry.id }?.let(Change::DeletePlanEntry), Change.UpsertPlanEntry(entry)),
    )

    fun remove(store: Store, entry: PlanEntry, title: String): Long? =
        store.commit("Remove $title from ${entry.date} ${entry.occasionId}", listOf(Change.DeletePlanEntry(entry.id)))
}
