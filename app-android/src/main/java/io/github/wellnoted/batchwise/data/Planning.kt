package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.household.PortionAmounts
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.units.Quantity

object Planning {
    /** The id scheme agents use too, so re-adding the same people to the same slot replaces the entry. */
    fun entryId(date: IsoDate, occasionId: String, people: List<String>) = PlanEntry.idFor(date, occasionId, people)

    fun entry(date: IsoDate, occasionId: String, recipeId: String, attendees: List<Attendee>) = PlanEntry.ofRecipe(date, occasionId, recipeId, attendees)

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

    /**
     * What [personId] actually had of a meal, as a multiple of their portion:
     * 1.0 is the portion sized to their targets, 1.5 half as much again.
     * Calories eaten follow it, so a day of eating off plan is still counted
     * right. The rest of the meal's people keep theirs.
     */
    fun setPortion(store: Store, entry: PlanEntry, personId: String, scale: Double, title: String): Long? =
        setPortion(store, null, entry, personId, scale, null, title)

    /**
     * As above, and with [amounts] (ingredient key → what they had in total,
     * see [PortionAmounts]) for single lines: 4 eggs where the portion had 3.
     * Null leaves recorded amounts as they are; empty clears them. Both go in
     * one undoable batch. [catalog] checks the amounts fit their lines.
     */
    fun setPortion(
        store: Store, catalog: io.github.wellnoted.batchwise.core.food.FoodCatalog?, entry: PlanEntry, personId: String,
        scale: Double, amounts: Map<String, Quantity>?, title: String,
    ): Long? {
        require(scale > 0) { "a portion must be more than nothing" }
        val current = store.planEntry(entry.id) ?: entry
        val me = current.attendees.firstOrNull { it.personId == personId } ?: return null
        val changes = mutableListOf<Change>()
        if (me.servings != scale) changes += Change.UpsertPlanEntry(current.copy(attendees = current.attendees.map { if (it.personId == personId) it.copy(servings = scale) else it }))
        if (amounts != null && amounts != me.amounts) {
            val recipe = (current.source as? MealSource.FromRecipe)?.recipeId?.let(store::recipe)
            if (amounts.isNotEmpty()) {
                require(recipe != null) { "only a meal from a recipe has ingredients to change" }
                catalog?.let { PortionAmounts.check(recipe, it, amounts) }
            }
            changes += Change.SetAttendeeAmounts(current.id, personId, amounts)
        }
        if (changes.isEmpty()) return null
        val what = listOfNotNull(portionText(scale).takeIf { me.servings != scale }, "changed amounts".takeIf { !amounts.isNullOrEmpty() && amounts != me.amounts }, "planned amounts".takeIf { amounts != null && amounts.isEmpty() && me.amounts.isNotEmpty() })
        return store.commit("$title: ${what.joinToString()} for $personId", changes)
    }

    /** A line of someone's portion: what was planned (times their servings) and what they had, when it differs. */
    data class PortionLine(val key: String, val name: String, val planned: Quantity?, val had: Quantity?)

    /** [personId]'s portion of [entry], line by line, or null when it can't be portioned. */
    fun portionLines(store: Store, catalog: io.github.wellnoted.batchwise.core.food.FoodCatalog, entry: PlanEntry, personId: String): List<PortionLine>? {
        val household = store.household() ?: return null
        val me = entry.attendees.firstOrNull { it.personId == personId } ?: return null
        val portion = runCatching {
            io.github.wellnoted.batchwise.core.household.PlanCalculator(household, store::recipe, catalog).portions(entry.copy(attendees = listOf(me)))
        }.getOrNull()?.portions?.firstOrNull() ?: return null
        return portion.solution.rounded(servings = me.servings).lines.mapIndexed { i, l ->
            PortionLine(PortionAmounts.key(i), l.name, l.quantity, me.amounts[PortionAmounts.key(i)])
        }
    }

    /** "1¼ portions", "half a portion", "1 portion". */
    fun portionText(scale: Double): String {
        val quarters = Math.round(scale * 4).toInt()
        if (Math.abs(quarters / 4.0 - scale) > 0.01) return "${"%.2f".format(scale).trimEnd('0').trimEnd('.')}× portion"
        val whole = quarters / 4
        val frac = when (quarters % 4) { 1 -> "¼"; 2 -> "½"; 3 -> "¾"; else -> "" }
        return when {
            whole == 0 && frac == "½" -> "half a portion"
            whole == 0 -> "$frac portion"
            whole == 1 && frac.isEmpty() -> "1 portion"
            else -> "$whole$frac portions"
        }
    }

    fun remove(store: Store, entry: PlanEntry, title: String): Long? =
        store.commit("Remove $title from ${entry.date} ${entry.occasionId}", listOf(Change.DeletePlanEntry(entry.id)))
}
