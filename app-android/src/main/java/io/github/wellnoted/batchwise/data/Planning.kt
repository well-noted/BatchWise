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

    /** Plans one recipe on several days at once (cook once, eat over N days), as one undoable batch. */
    fun saveAll(store: Store, entries: List<PlanEntry>, title: String, replacing: String? = null): Long? {
        if (entries.isEmpty()) return null
        val drop = replacing?.takeIf { r -> entries.none { it.id == r } }?.let(Change::DeletePlanEntry)
        val label = if (entries.size == 1) "${entries[0].date} ${entries[0].occasionId}" else "${entries.size} days"
        return store.commit("Plan $title for $label", listOfNotNull(drop) + entries.map { Change.UpsertPlanEntry(it) })
    }

    /**
     * Turns one person's day on or off for a recipe, as one undoable batch.
     *
     * Off: drops them from that day's entries of the recipe (deleting an entry left empty).
     * On: joins someone else's entry of the recipe that day, or adds one at the occasion this
     * recipe already uses this week (else [fallbackOccasion]), with the servings they eat it at
     * on other days. Whatever they had in that slot before is replaced.
     */
    fun toggleDay(
        store: Store, recipeId: String, title: String, personId: String,
        date: IsoDate, weekStart: IsoDate, weekEnd: IsoDate, fallbackOccasion: String,
    ): Long? {
        val week = store.planEntries(weekStart, weekEnd)
        fun PlanEntry.isRecipe() = (source as? MealSource.FromRecipe)?.recipeId == recipeId
        fun PlanEntry.has(p: String) = attendees.any { it.personId == p }
        fun without(e: PlanEntry): List<Change> {
            val rest = e.attendees.filter { it.personId != personId }
            return if (rest.isEmpty()) listOf(Change.DeletePlanEntry(e.id))
            else listOf(Change.DeletePlanEntry(e.id), Change.UpsertPlanEntry(e.copy(id = entryId(e.date, e.occasionId, rest.map { it.personId }), attendees = rest)))
        }

        val mine = week.filter { it.isRecipe() && it.has(personId) }
        val today = mine.filter { it.date == date }
        if (today.isNotEmpty()) return store.commit("Remove $title from $date for $personId", today.flatMap(::without))

        val recipeWeek = week.filter { it.isRecipe() }
        val join = recipeWeek.firstOrNull { it.date == date }
        val occasion = join?.occasionId
            ?: mine.groupingBy { it.occasionId }.eachCount().maxByOrNull { it.value }?.key
            ?: recipeWeek.groupingBy { it.occasionId }.eachCount().maxByOrNull { it.value }?.key
            ?: fallbackOccasion
        val servings = mine.firstOrNull()?.attendees?.first { it.personId == personId }?.servings ?: 1.0
        val displaced = week.filter { it.date == date && it.occasionId == occasion && it.has(personId) }
        val people = (join?.attendees.orEmpty() + Attendee(personId, servings))
        val added = (join ?: PlanEntry("", date, occasion, MealSource.FromRecipe(recipeId), emptyList()))
            .copy(id = entryId(date, occasion, people.map { it.personId }), attendees = people)
        val changes = displaced.flatMap(::without) + listOfNotNull(join?.let { Change.DeletePlanEntry(it.id) }) + Change.UpsertPlanEntry(added)
        return store.commit("Plan $title for $date $occasion for $personId", changes)
    }

    fun remove(store: Store, entry: PlanEntry, title: String): Long? =
        store.commit("Remove $title from ${entry.date} ${entry.occasionId}", listOf(Change.DeletePlanEntry(entry.id)))
}
