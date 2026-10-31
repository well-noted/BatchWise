package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.scaling.PersonPortions
import kotlin.math.roundToInt

/** One person's planned meals of a recipe and the portion each is, as the recipe screen shows them. */
class WeekPortions(
    val personId: String,
    /** Every day this week they eat it. */
    val days: List<IsoDate>,
    /** The meals the amounts and calories come from: the shown day's when made fresh, all of them for a batch. */
    val entries: List<PlanEntry>,
    /** [entries]' portions, in the same order, with the servings and amounts recorded on each. */
    val portions: List<AttendeePortion>,
) {
    /** The portion the calories and the ingredient list lead with. */
    val shown: AttendeePortion? get() = portions.firstOrNull()

    /** [portions] as what a batch plan sums. Never empty when [shown] isn't, so a row with a portion can always be planned. */
    val parts: List<PersonPortions> get() = portions.map { ap ->
        PersonPortions(personId, ap.solution, ap.attendee.servings.roundToInt().coerceAtLeast(1), ap.attendee.servings, ap.attendee.amounts)
    }
}

/**
 * The one place the recipe screen gets a person's portion from, so the calories
 * at the top, the "eats N cal a portion" line and the ingredient list can't
 * disagree. Each is read from the plan entry itself: its servings, its set
 * ingredient amounts and its fixed share.
 */
object RecipeWeek {
    /** A recipe that isn't planned this week: one portion each, as it would be sized for the occasion. */
    fun unplanned(portions: List<AttendeePortion>): List<WeekPortions> =
        portions.map { WeekPortions(it.attendee.personId, emptyList(), emptyList(), listOf(it)) }

    /**
     * The household [members], then anyone else on [planned]'s meals (guests) in the order they appear, so a
     * guest's portion is cooked, bought and shown like anyone's.
     */
    fun eating(members: List<String>, planned: List<PlanEntry>): List<String> =
        (members + planned.flatMap { e -> e.attendees.map { it.personId } }).distinct()

    /** "1 person", "4 people (2 guests)": how many the quantities are for. */
    fun headcount(total: Int, guests: Int): String =
        "$total ${if (total == 1) "person" else "people"}" + if (guests > 0) " ($guests ${if (guests == 1) "guest" else "guests"})" else ""

    /**
     * [planned] is this recipe's meals for the week. [viewed] is the meal the
     * screen was opened on, if any.
     *
     * A recipe made fresh is cooked each day, so a person's amounts are the
     * viewed day's (their first day when they aren't eating it that day), and
     * they're sized as they are on the plate: [plate] follows calorie
     * balancing. A batch is cooked once for all their days at their normal
     * targets, so [batch] sizes it and every meal counts.
     */
    fun of(
        planned: List<PlanEntry>,
        people: List<String>,
        viewed: PlanEntry?,
        fresh: Boolean,
        plate: PlanCalculator,
        batch: PlanCalculator,
        portionable: Boolean = true,
    ): List<WeekPortions> = people.mapNotNull { id ->
        val mine = planned.filter { e -> e.attendees.any { it.personId == id } }.sortedBy { it.date }
        if (mine.isEmpty()) return@mapNotNull null
        val used = if (!fresh) mine else listOf(mine.firstOrNull { it.id == viewed?.id } ?: mine.firstOrNull { it.date == viewed?.date } ?: mine.first())
        val calc = if (fresh) plate else batch
        val portions = if (!portionable) emptyList() else used.mapNotNull { e ->
            val a = e.attendees.first { it.personId == id }
            runCatching { calc.portions(e.copy(attendees = listOf(a)))?.portions?.firstOrNull() }.getOrNull()
        }
        WeekPortions(id, mine.map { it.date }.distinct(), used, portions)
    }
}
