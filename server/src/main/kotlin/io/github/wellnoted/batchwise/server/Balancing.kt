package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.planning.BalanceResult
import io.github.wellnoted.batchwise.core.planning.BalanceSettings
import io.github.wellnoted.batchwise.core.planning.Balancing
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** One person's calorie balancing, for agents: the settings, today's target and what's coming. */
@Serializable
data class BalanceView(
    val personId: String,
    val on: Boolean,
    val spreadDays: Int,
    val lowestPercent: Int,
    val highestPercent: Int,
    /** Their normal daily calories (before the day template). */
    val normalKcal: Int,
    /** Today's target after balancing and the day template. */
    val todayKcal: Int,
    /** Today's target before balancing. */
    val todayNormalKcal: Int,
    /** What balancing does from today on, in words ("−150 kcal a day for 3 days"), or null when nothing. */
    val ahead: String? = null,
    /** With balancing off: what it would do if they turned it on. */
    val wouldBe: String? = null,
    /** The next days balancing changes: date, normal and balanced target. */
    val days: List<BalanceDayView> = emptyList(),
    /** They've eaten well over their normal target for most of two weeks: suggest working their calories out again. */
    val runningOver: Boolean = false,
    /** Calories worked out from their body details, when they have them. */
    val suggestedKcal: Int? = null,
    val note: String,
)

@Serializable
data class BalanceDayView(val date: IsoDate, val normalKcal: Int, val kcal: Int)

/** Each household member's balancing today, for those who have it on. */
fun BatchWiseService.balances(s: Snapshot = snapshot): Map<String, BalanceResult> = Balancing.forHousehold(s, catalog(s), today())

/**
 * The calculator for the portions people are shown and eat: targets follow
 * calorie balancing. Shopping, cooking and prep use the plain one, so
 * batches are made for the normal targets.
 */
fun BatchWiseService.plateCalculator(s: Snapshot = snapshot, withPlan: Boolean = true): PlanCalculator =
    Balancing.calculator(s.data.household, { id -> s.library.recipes.firstOrNull { it.id == id } }, catalog(s), balances(s), if (withPlan) s.data.plan else emptyList())

/**
 * How much of a container each person's serving of [entry] is: their
 * balancing factor for a meal eaten from a box (cooked ahead, or leftovers),
 * else 1.
 */
fun containerShares(entry: PlanEntry, balances: Map<String, BalanceResult>): (String) -> Double = { pid ->
    if (entry.fromContainer || entry.source is MealSource.Leftover) balances[pid]?.factor(entry.date) ?: 1.0 else 1.0
}

fun BatchWiseService.balanceView(personId: String, s: Snapshot = snapshot): BalanceView {
    val person = s.data.household.person(personId) ?: throw NotFoundException("person $personId; get_household lists people")
    val today = today()
    val settings = person.balancing.normalized()
    val r = Balancing.forPerson(s, catalog(s), personId, today)!!
    val preview = if (settings.enabled) null else Balancing.forPerson(s, catalog(s), personId, today, settings.copy(enabled = true))
    val day = r.day(today)!!
    val until = IsoDates.plusDays(today, settings.spread)
    val days = r.days.filter { it.date in today..until && (it.kcal - it.baseKcal).let { c -> c >= Balancing.SHOW_FROM_KCAL || c <= -Balancing.SHOW_FROM_KCAL } }
        .map { BalanceDayView(it.date, it.baseKcal.roundToInt(), it.kcal.roundToInt()) }
    val note = buildString {
        append(
            if (settings.enabled) "Balancing is on: a day over or under target is evened out over the next ${settings.spread} days, no lower than ${settings.lowestPercent}% and no higher than ${BalanceSettings.HIGHEST_PERCENT}% of the normal target. "
            else "Balancing is off, so every day has the normal target. ",
        )
        append("Only the size of ${person.name}'s portions changes; recipes and batches stay the same.")
        if (r.runningOver) append(" ${person.name} has been eating well over target on most recorded days for two weeks: suggest working their calories out again.")
    }
    return BalanceView(
        personId = person.id, on = settings.enabled, spreadDays = settings.spread, lowestPercent = settings.lowestPercent,
        highestPercent = BalanceSettings.HIGHEST_PERCENT, normalKcal = person.dailyKcal().roundToInt(),
        todayKcal = (if (settings.enabled) day.kcal else day.baseKcal).roundToInt(), todayNormalKcal = day.baseKcal.roundToInt(),
        ahead = r.ahead?.text()?.takeIf { settings.enabled }, wouldBe = preview?.ahead?.text(),
        days = if (settings.enabled) days else emptyList(), runningOver = r.runningOver,
        suggestedKcal = person.suggestedKcal()?.roundToInt(), note = note,
    )
}

/** Turns [personId]'s balancing on or off and sets its spread and lowest day; values left null stay as they are. */
suspend fun BatchWiseService.setBalancing(principal: Principal, personId: String, on: Boolean?, spreadDays: Int?, lowestPercent: Int?): Pair<BalanceView, SubmitResult?> {
    val person = snapshot.data.household.person(personId) ?: throw NotFoundException("person $personId; get_household lists people")
    spreadDays?.let { require(it in BalanceSettings.MIN_SPREAD..BalanceSettings.MAX_SPREAD) { "spread_days is ${BalanceSettings.MIN_SPREAD} to ${BalanceSettings.MAX_SPREAD}" } }
    lowestPercent?.let { require(it in 0..BalanceSettings.MAX_LOWEST) { "lowest_percent is 0 to ${BalanceSettings.MAX_LOWEST}" } }
    val was = person.balancing
    val next = was.copy(enabled = on ?: was.enabled, spreadDays = spreadDays ?: was.spreadDays, lowestPercent = lowestPercent ?: was.lowestPercent).normalized()
    if (next == was) return balanceView(personId) to null
    val summary = when {
        next.enabled && !was.enabled -> "Turn on calorie balancing for ${person.name}"
        !next.enabled && was.enabled -> "Turn off calorie balancing for ${person.name}"
        else -> "Change calorie balancing for ${person.name}"
    }
    val result = submit(principal, summary, listOf(Change.UpsertPerson(person.copy(balancing = next))))
    return balanceView(personId) to result
}
