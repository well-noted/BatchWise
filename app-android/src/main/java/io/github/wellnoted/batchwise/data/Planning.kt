package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.household.PortionAmounts
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.planning.MealMoves
import io.github.wellnoted.batchwise.core.scaling.AmountFormat
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

object Planning {
    /** The id scheme agents use too, so re-adding the same people to the same slot replaces the entry. */
    fun entryId(date: IsoDate, occasionId: String, people: List<String>) = PlanEntry.idFor(date, occasionId, people)

    fun entry(date: IsoDate, occasionId: String, recipeId: String, attendees: List<Attendee>) = PlanEntry.ofRecipe(date, occasionId, recipeId, attendees)

    /** Saves [entry], replacing [replacing] when it was a different slot. One logged batch. */
    fun save(store: Store, entry: PlanEntry, title: String, replacing: String? = null): Long? = store.commit(
        "Plan $title for ${entry.date} ${entry.occasionId}",
        listOfNotNull(replacing?.takeIf { it != entry.id }?.let(Change::DeletePlanEntry), Change.UpsertPlanEntry(entry)),
    )

    /** What [saveAll] and [setMeal] did: the logged batch, and the planned meals pushed to later days. */
    data class Placed(val id: Long?, val moved: List<MealMoves.Moved>)

    /**
     * Plans one recipe on several days at once (cook once, eat over N days), as one undoable batch.
     * A different recipe meal in a slot it takes, or the one it's [replacing], moves to a later
     * day in the same batch rather than leaving the plan (see core's [MealMoves]).
     */
    fun saveAll(store: Store, planned: List<PlanEntry>, title: String, replacing: String? = null, today: IsoDate = LocalDate.now().toString()): Placed {
        if (planned.isEmpty()) return Placed(null, emptyList())
        val entries = withFreeIds(store, planned, replacing)
        val label = if (entries.size == 1) "${entries[0].date} ${entries[0].occasionId}" else "${entries.size} days"
        return place(store, entries, "Plan $title for $label", replacing, today)
    }

    /**
     * [entries] with ids that are free in the plan, so a meal planned where there already is one
     * sits beside it. The entry [replacing] gives up its id, so a swap in the same slot keeps it.
     */
    fun withFreeIds(store: Store, entries: List<PlanEntry>, replacing: String? = null): List<PlanEntry> {
        if (entries.isEmpty()) return entries
        val taken = store.planEntries(entries.minOf { it.date }, entries.maxOf { it.date }).mapTo(mutableSetOf()) { it.id }
        replacing?.let { taken -= it }
        return entries.map { e -> PlanEntry.freeId(e.id, taken).also { taken += it }.let { id -> if (id == e.id) e else e.copy(id = id) } }
    }

    /** [entries] placed as one logged batch, moving what they push out. */
    fun place(store: Store, entries: List<PlanEntry>, summary: String, replacing: String? = null, today: IsoDate, then: List<Change> = emptyList()): Placed {
        val p = MealMoves.place(movesSnapshot(store, entries, replacing), entries, today, replacing)
        val moving = p.moved.joinToString("") { ", moving ${it.from.date} ${it.from.occasionId} to ${it.to.date} ${it.to.occasionId}" }
        return Placed(store.commit(summary + moving, p.changes + then), p.moved)
    }

    /**
     * What [MealMoves] needs to know, without loading every recipe: the plan from the earliest
     * slot involved on, what's been eaten there, the inventory (for containers' use-by) and the
     * recipes of the meals in those slots.
     */
    private fun movesSnapshot(store: Store, entries: List<PlanEntry>, replacing: String?): Snapshot {
        val from = (entries.map { it.date } + listOfNotNull(replacing?.let(store::planEntry)?.date)).min()
        val plan = store.planEntries(from, "9999-12-31")
        val slots = entries.map { it.date to it.occasionId }.toSet()
        val recipes = plan.filter { it.id == replacing || (it.date to it.occasionId) in slots }
            .mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.distinct().mapNotNull(store::recipe)
        return Snapshot(
            BatchWiseDocument(recipes = recipes),
            HouseholdData(
                household = store.household() ?: Household(), plan = plan, inventory = store.inventory(),
                eaten = store.eaten(from, "9999-12-31").map { (entry, person) -> EatenMark(entry, person, from) },
            ),
        )
    }

    /** "Rice bowls moved to Thursday lunch", for each meal that moved; null when none did. */
    fun movedText(store: Store, moved: List<MealMoves.Moved>, today: LocalDate = LocalDate.now()): String? {
        if (moved.isEmpty()) return null
        val household = store.household()
        fun day(iso: IsoDate): String {
            val d = LocalDate.parse(iso)
            val days = java.time.temporal.ChronoUnit.DAYS.between(today, d)
            return when {
                days == 0L -> "today"
                days == 1L -> "tomorrow"
                days in 2..6 -> d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
                else -> DateTimeFormatter.ofPattern("EEE d MMM").format(d)
            }
        }
        return moved.joinToString(". ") { m ->
            val title = (m.to.source as? MealSource.FromRecipe)?.recipeId?.let(store::recipe)?.title ?: "The meal"
            val occasion = household?.templateFor(m.to.attendees.first().personId, m.to.date)?.occasions?.firstOrNull { it.id == m.to.occasionId }?.label ?: m.to.occasionId
            val day = day(m.to.date)
            val slot = if (day == "today" || day == "tomorrow") "$occasion ${day}".lowercase() else "$day ${occasion.lowercase()}"
            "$title moved to $slot" + (m.useBy?.let { ", but it's best eaten by ${day(it)}" } ?: "")
        }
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
        val displaced = emptyList<PlanEntry>() // a recipe added where they already have a meal sits beside it
        val people = (join?.attendees.orEmpty() + Attendee(personId, servings))
        val added = (join ?: PlanEntry("", date, occasion, MealSource.FromRecipe(recipeId), emptyList()))
            .copy(id = PlanEntry.freeId(entryId(date, occasion, people.map { it.personId }), week.map { it.id } - listOfNotNull(join?.id)), attendees = people)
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

    /** The portion as a fixed part of the whole recipe (0.5 is half of it), or back to one sized to their targets with null. One undoable batch. */
    fun setShare(store: Store, entry: PlanEntry, personId: String, share: Double?, title: String): Long? {
        require(share == null || (share > 0 && share <= 20)) { "a share of a recipe is more than 0" }
        val current = store.planEntry(entry.id) ?: entry
        val me = current.attendees.firstOrNull { it.personId == personId } ?: return null
        require((current.source as? MealSource.FromRecipe) != null || share == null) { "only a meal from a recipe can be a share of it" }
        if (me.share == share) return null
        val next = current.copy(attendees = current.attendees.map { if (it.personId == personId) it.copy(share = share) else it })
        return store.commit(if (share == null) "$title: sized to $personId's targets again" else "$title: ${shareText(share)} for $personId", listOf(Change.UpsertPlanEntry(next)))
    }

    /** Everyone at [entry] gets [share] of the recipe (1 / N for "split in N shares"), or null for portions sized to targets again. */
    fun setShareForAll(store: Store, entry: PlanEntry, share: Double?, title: String): Long? {
        require(share == null || (share > 0 && share <= 20)) { "a share of a recipe is more than 0" }
        val current = store.planEntry(entry.id) ?: entry
        val next = current.copy(attendees = current.attendees.map { it.copy(share = share) })
        if (next == current) return null
        return store.commit(if (share == null) "$title: sized to everyone's targets again" else "$title: ${shareText(share)} each", listOf(Change.UpsertPlanEntry(next)))
    }

    /** How big a part of the occasion's calories [entry] is against the other meals there (weight 1 is equal). */
    fun setWeight(store: Store, entry: PlanEntry, weight: Double, title: String): Long? {
        require(weight > 0 && weight <= 100) { "a weight is above 0" }
        val current = store.planEntry(entry.id) ?: entry
        if (current.weight == weight) return null
        return store.commit("$title: weight ${AmountFormat.number(weight, false)}", listOf(Change.UpsertPlanEntry(current.copy(weight = weight))))
    }

    /**
     * Puts [entry] at another food occasion (on [date] when given), as the same meal: cooked state,
     * eaten marks, containers and drinks go with it. Never to or from drinks. One undoable batch;
     * null when it's already there.
     */
    fun moveToOccasion(store: Store, entry: PlanEntry, occasionId: String, title: String, date: IsoDate? = null): Long? {
        val day = date ?: entry.date
        val lastDay = maxOf(day, entry.date)
        val firstDay = minOf(day, entry.date)
        val marks = store.eaten(firstDay, lastDay).filter { it.first == entry.id }.map { (id, person) -> EatenMark(id, person, entry.date) }
        val snapshot = Snapshot(
            BatchWiseDocument(),
            HouseholdData(
                household = store.household() ?: Household(), plan = store.planEntries(firstDay, lastDay), eaten = marks,
                drinks = store.plannedDrinks(firstDay, lastDay), drinkCounts = store.drinkCounts(firstDay, lastDay),
            ),
        )
        val changes = MealMoves.moveToOccasion(snapshot, entry.id, occasionId, date)
        if (changes.isEmpty()) return null
        return store.commit("$title: moved to $occasionId", changes)
    }

    /** "Half of the recipe", "A third of the recipe", "75% of the recipe": a part of the whole recipe, for a heading. */
    fun shareLabel(share: Double): String = shareText(share).replace(" of it", " of the recipe").replaceFirstChar { it.uppercase() }

    /** "half of it", "a third of it", "¾ of it": a part of the whole recipe. */
    fun shareText(share: Double): String {
        val fractions = mapOf(0.25 to "a quarter", 1.0 / 3 to "a third", 0.5 to "half", 2.0 / 3 to "two thirds", 0.75 to "three quarters", 1.0 to "all")
        fractions.entries.firstOrNull { Math.abs(it.key - share) < 0.005 }?.let { return if (it.key == 1.0) "all of it" else "${it.value} of it" }
        return "${Math.round(share * 100)}% of it"
    }

    /** The calories in the whole recipe as written (all its servings), or null when it can't be worked out. */
    fun wholeRecipeKcal(store: Store, catalog: io.github.wellnoted.batchwise.core.food.FoodCatalog, entry: PlanEntry): Double? {
        val recipe = (entry.source as? MealSource.FromRecipe)?.recipeId?.let(store::recipe) ?: return null
        val resolved = io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe.resolve(recipe, catalog)
        return runCatching {
            io.github.wellnoted.batchwise.core.scaling.PortionSolver.fixed(resolved, recipe.servings, io.github.wellnoted.batchwise.core.macros.MacroTarget(0.0, 0.0, 0.0, 0.0)).nutrients.kcal
        }.getOrNull()
    }

    /**
     * A line of someone's portion at 1× (the portion sized to their targets, before any scale or change): [planned]
     * is its amount, [kcal] what that holds, and [had] what they recorded having of it instead, when they did.
     */
    data class PortionLine(val key: String, val name: String, val planned: Quantity?, val had: Quantity?, val kcal: Double = 0.0)

    /** The lines of a portion and the calories of the whole portion at 1×, which may be more than the lines hold. */
    data class PortionLines(val lines: List<PortionLine>, val baseKcal: Double)

    /** [personId]'s portion of [entry], line by line, or null when it can't be portioned. */
    fun portionLines(store: Store, catalog: io.github.wellnoted.batchwise.core.food.FoodCatalog, entry: PlanEntry, personId: String): PortionLines? {
        val household = store.household() ?: return null
        val me = entry.attendees.firstOrNull { it.personId == personId } ?: return null
        // Sized as it is planned, but with no scale and no changes: the ring is a multiple of this.
        val portion = runCatching {
            Balance.calculator(store, catalog, household, plan = store.planEntries(entry.date, entry.date)).portions(entry.copy(attendees = listOf(me.copy(servings = 1.0, amounts = emptyMap()))))
        }.getOrNull()?.portions?.firstOrNull() ?: return null
        val rounded = portion.solution.rounded()
        val lines = rounded.lines.mapIndexed { i, l ->
            val kcal = l.grams?.let { g -> portion.solution.resolved.lines[i].food?.nutrientsFor(g)?.kcal } ?: 0.0
            PortionLine(PortionAmounts.key(i), l.name, l.quantity, me.amounts[PortionAmounts.key(i)], kcal)
        }
        return PortionLines(lines, rounded.nutrients.kcal)
    }

    /** A short chip label for a portion multiple: "½", "¾", "1", "1½", "2". */
    fun portionChip(x: Double): String {
        val whole = x.toInt()
        val frac = when (Math.round((x - whole) * 4).toInt()) { 1 -> "¼"; 2 -> "½"; 3 -> "¾"; else -> "" }
        return if (whole == 0) frac.ifEmpty { "0" } else "$whole$frac"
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

    /**
     * Takes a meal off the plan for good; nothing moves into its place. A meal already
     * cooked leaves its containers in the inventory as leftovers; one not cooked just
     * leaves the plan, and so the shopping list.
     */
    fun remove(store: Store, entry: PlanEntry, title: String): Long? =
        store.commit("Remove $title from ${entry.date} ${entry.occasionId}", listOf(Change.DeletePlanEntry(entry.id)))

    /** "Removed Rice bowls", and that its leftovers stay when it was cooked. */
    fun removedText(entry: PlanEntry, title: String): String =
        "Removed $title" + if (entry.cookedOn != null && entry.source is MealSource.FromRecipe) ". Its leftovers stay in the kitchen" else ""
}
