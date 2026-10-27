package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.Water
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.serialization.Serializable
import kotlin.math.roundToLong

/** One person's water on a day, for agents. Amounts in ml, with the day in words both ways. */
@Serializable
data class WaterView(
    val personId: String,
    val date: IsoDate,
    /** Whether the Day screen shows their water card. Water can be logged either way. */
    val on: Boolean,
    val totalMl: Long,
    val goalMl: Long,
    /** "1.25 of 2.5 L". */
    val metric: String,
    /** "42 of 85 fl oz". */
    val imperial: String,
    /** Each add, in ml, in the order they were logged. */
    val addsMl: List<Long>,
    val glassMl: Long,
    val bottleMl: Long,
)

/** [personId]'s water on [date]. */
fun BatchWiseService.water(personId: String, date: IsoDate): WaterView {
    requireIsoDate(date)
    val s = snapshot
    val person = s.data.household.person(personId) ?: throw NotFoundException("person $personId; get_household lists people")
    val settings = person.water.normalized()
    val adds = s.data.water.firstOrNull { it.personId == personId && it.date == date }?.addsMl.orEmpty()
    val total = adds.sum()
    val goal = settings.goalFor(person)
    return WaterView(
        personId, date, settings.enabled, total.roundToLong(), goal.roundToLong(),
        Water.progress(total, goal, false), Water.progress(total, goal, true),
        adds.map { it.roundToLong() }, settings.glassMl.roundToLong(), settings.bottleMl.roundToLong(),
    )
}

/**
 * Logs water [personId] drank on [date]: [count] of their glass or bottle
 * ([container]), or [amount] in [unit]. Each one is its own add, so the app
 * can take them off one at a time. [removeLast] takes the last add off instead.
 */
suspend fun BatchWiseService.logWater(
    principal: Principal,
    personId: String,
    date: IsoDate,
    container: String?,
    count: Int?,
    amount: Double?,
    unit: String?,
    removeLast: Boolean = false,
): Pair<WaterView, SubmitResult?> {
    requireIsoDate(date)
    val person = snapshot.data.household.person(personId) ?: throw NotFoundException("person $personId; get_household lists people")
    if (removeLast) {
        val last = snapshot.data.water.firstOrNull { it.personId == personId && it.date == date }?.addsMl?.lastOrNull()
            ?: return water(personId, date) to null
        val result = submit(principal, "Take ${Water.format(last, false)} of water off ${person.name}'s $date", listOf(Change.RemoveWater(personId, date, last)))
        return water(personId, date) to result
    }
    val settings = person.water.normalized()
    val n = count ?: 1
    require(n in 1..MOST_AT_ONCE) { "count is 1 to $MOST_AT_ONCE" }
    val each = when {
        amount != null -> {
            require(container == null) { "give a container or an amount, not both" }
            val ml = Water.toMl(amount, unit ?: "ml") ?: throw IllegalArgumentException("unit is ml, l, fl_oz or cup")
            require(Water.validAdd(ml)) { "an amount of water is more than 0 and at most ${Water.MOST_ML.toLong()} ml" }
            ml
        }
        else -> when (container?.trim()?.lowercase() ?: "glass") {
            "glass", "small" -> settings.glassMl
            "bottle", "large", "big" -> settings.bottleMl
            else -> throw IllegalArgumentException("container is glass or bottle; for anything else give amount and unit")
        }
    }
    val summary = "${person.name} drank ${if (n == 1) "" else "$n × "}${Water.format(each, false)} of water"
    val result = submit(principal, summary, List(n) { Change.AddWater(personId, date, each) })
    return water(personId, date) to result
}

/** The most adds one call makes: "I drank 4 glasses" is 4 adds. */
private const val MOST_AT_ONCE = 20

