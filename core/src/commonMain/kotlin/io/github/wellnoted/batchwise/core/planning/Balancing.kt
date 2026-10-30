package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.DrinkIntake
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One person's calorie balancing: whether it's on, how many days a day's
 * difference is spread over, and how low a day may go. See [Balancing] for
 * the rule. Values outside the ranges are read as the nearest allowed one.
 */
@Serializable
data class BalanceSettings(
    val enabled: Boolean = false,
    /** How many coming days share a day's difference: 4 to 14. */
    val spreadDays: Int = DEFAULT_SPREAD,
    /** The lowest a day's target goes, as a percentage of the normal target: 0 to 80. 0 allows a fast. */
    val lowestPercent: Int = DEFAULT_LOWEST,
) {
    val spread: Int get() = spreadDays.coerceIn(MIN_SPREAD, MAX_SPREAD)
    val lowest: Double get() = lowestPercent.coerceIn(0, MAX_LOWEST) / 100.0
    val highest: Double get() = HIGHEST_PERCENT / 100.0

    /** These settings with every value inside its range. */
    fun normalized() = copy(spreadDays = spread, lowestPercent = lowestPercent.coerceIn(0, MAX_LOWEST))

    companion object {
        const val MIN_SPREAD = 4
        const val MAX_SPREAD = 14
        const val DEFAULT_SPREAD = 7
        const val MAX_LOWEST = 80
        const val DEFAULT_LOWEST = 75

        /** The highest a day's target goes, as a percentage of the normal target. Fixed. */
        const val HIGHEST_PERCENT = 125
    }
}

/** A day [Balancing.run] works on: its date and the person's normal target for it (0 on a fast day). */
data class BalanceDay(val date: IsoDate, val baseKcal: Double)

data class BalancedDay(
    val date: IsoDate,
    /** The normal target, from the person's calories and the day's template. */
    val baseKcal: Double,
    /** The target after balancing. Portions are scaled to this. */
    val kcal: Double,
    /** For a finished day with something recorded: what was eaten minus [kcal]. Positive is over. Null otherwise. */
    val difference: Double? = null,
    /** The part of [difference] the coming days couldn't take within their limits. It's let go. */
    val unplaced: Double = 0.0,
) {
    /** How far balancing moved the target: negative lowers it. */
    val change: Double get() = kcal - baseKcal

    /** [kcal] over [baseKcal]: what a portion's target is multiplied by. */
    val factor: Double get() = if (baseKcal > 0) kcal / baseKcal else 1.0
}

/** What balancing does to one person's days. */
data class BalanceResult(
    val settings: BalanceSettings,
    val today: IsoDate,
    val days: List<BalancedDay>,
) {
    fun day(date: IsoDate): BalancedDay? = days.firstOrNull { it.date == date }

    /** What a portion's target is multiplied by on [date]: 1 when balancing leaves the day alone. */
    fun factor(date: IsoDate): Double = if (settings.enabled) day(date)?.factor ?: 1.0 else 1.0

    /**
     * The days from [today] on that balancing changes, in a row, all the same
     * way (lower or higher), with the average change: "−150 kcal a day for 3
     * days". Null when today and the next days are left alone.
     */
    val ahead: Ahead?
        get() {
            val coming = days.filter { it.date >= today }
            val first = coming.firstOrNull { abs(it.change) >= Balancing.SHOW_FROM_KCAL } ?: return null
            val run = coming.dropWhile { it !== first }.takeWhile { abs(it.change) >= Balancing.SHOW_FROM_KCAL && (it.change > 0) == (first.change > 0) }
            return Ahead(run.sumOf { it.change } / run.size, run.size, first.date)
        }

    /**
     * Over the last [Balancing.OVER_WINDOW] finished days, at least
     * [Balancing.OVER_MIN_DAYS] had something recorded, and on those days the
     * person ate, on average, at least [Balancing.OVER_KCAL] kcal and
     * [Balancing.OVER_FRACTION] above their normal target. Their calorie
     * target may be too low for them, so it's worth working out again.
     */
    val runningOver: Boolean
        get() {
            val from = IsoDates.plusDays(today, -Balancing.OVER_WINDOW)
            val counted = days.filter { it.date >= from && it.date < today && it.difference != null }
            if (counted.size < Balancing.OVER_MIN_DAYS) return false
            val over = counted.sumOf { it.difference!! + it.change } / counted.size
            val base = counted.sumOf { it.baseKcal } / counted.size
            return over >= max(Balancing.OVER_KCAL, base * Balancing.OVER_FRACTION)
        }

    /** The average a day went over the normal target on recorded days in the last [Balancing.OVER_WINDOW], or null with none. */
    val recentAverageOver: Double?
        get() {
            val from = IsoDates.plusDays(today, -Balancing.OVER_WINDOW)
            val counted = days.filter { it.date >= from && it.date < today && it.difference != null }
            return counted.takeIf { it.isNotEmpty() }?.let { c -> c.sumOf { it.difference!! + it.change } / c.size }
        }

    data class Ahead(val kcalPerDay: Double, val days: Int, val from: IsoDate) {
        /** "−150 kcal a day for 3 days", "+80 kcal today". */
        fun text(): String {
            val n = kcalPerDay.roundToInt()
            val amount = (if (n < 0) "−" else "+") + abs(n) + " kcal"
            return if (days == 1) "$amount for 1 day" else "$amount a day for $days days"
        }
    }
}

/**
 * Calorie balancing: going over (or under) on one day is evened out over the
 * coming days, so the average stays on target. It changes only the calorie
 * target a person's portions are scaled from; recipes, steps and how much a
 * batch makes stay as they are.
 *
 * The rule, for one person with balancing on, going through the days in order:
 *
 * 1. A day's target starts at its normal target (the person's calories times
 *    the day template's multiplier) plus whatever earlier days passed on to it.
 * 2. Once a day is over (before today), its difference is what was recorded
 *    as eaten minus that day's target ([Balancing.difference] says what
 *    counts). A day with nothing recorded has no difference: it's taken as
 *    eaten as planned, never as a shortfall. Differences under
 *    [IGNORE_BELOW_KCAL] are left alone.
 * 3. The difference, with its sign turned (over lowers, under raises), is
 *    shared equally among the next [BalanceSettings.spread] days. Fast days
 *    (a normal target of 0) take no share.
 * 4. No day goes below [BalanceSettings.lowest] or above
 *    [BalanceSettings.highest] of its normal target. A share that doesn't fit
 *    goes to the other days in the spread that still have room; what still
 *    doesn't fit is let go ([BalancedDay.unplaced]), so one big day never
 *    reaches further than the spread.
 *
 * Because a day's difference is measured against its balanced target, eating
 * exactly the lowered portions passes nothing new on. With balancing off,
 * every target is the normal one, but differences are still worked out
 * (against the normal target) for [BalanceResult.runningOver].
 */
object Balancing {
    /** Differences smaller than this are rounding, not eating. */
    const val IGNORE_BELOW_KCAL = 25.0

    /** Changes smaller than this aren't worth showing. */
    const val SHOW_FROM_KCAL = 10.0

    /** How far back the days are worked through: enough for the longest spread to settle. */
    const val LOOK_BACK_DAYS = 28

    const val OVER_WINDOW = 14
    const val OVER_MIN_DAYS = 7
    const val OVER_KCAL = 150.0
    const val OVER_FRACTION = 0.10

    /**
     * Runs the rule over [days] (consecutive, oldest first). Days before
     * [today] are finished: [difference] is asked for each, with the target
     * the day ended up with, and returns eaten minus that target, or null when
     * nothing was recorded.
     */
    fun run(days: List<BalanceDay>, today: IsoDate, settings: BalanceSettings, difference: (date: IsoDate, targetKcal: Double) -> Double?): BalanceResult {
        val on = settings.enabled
        val kcal = days.map { it.baseKcal }.toDoubleArray()
        val diffs = arrayOfNulls<Double>(days.size)
        val unplaced = DoubleArray(days.size)
        for (i in days.indices) {
            if (days[i].date >= today) break
            val d = difference(days[i].date, kcal[i]) ?: continue
            diffs[i] = d
            if (!on || abs(d) < IGNORE_BELOW_KCAL) continue
            val window = ((i + 1)..min(i + settings.spread, days.lastIndex)).filter { days[it].baseKcal > 0 }
            unplaced[i] = place(-d, window, kcal, days, settings)
        }
        return BalanceResult(settings, today, days.mapIndexed { i, d -> BalancedDay(d.date, d.baseKcal, kcal[i], diffs[i], unplaced[i]) })
    }

    /** Shares [amount] among [window] within each day's limits; returns what didn't fit (with [amount]'s sign as a difference, so over stays positive). */
    private fun place(amount: Double, window: List<Int>, kcal: DoubleArray, days: List<BalanceDay>, s: BalanceSettings): Double {
        fun room(j: Int) = if (amount < 0) kcal[j] - days[j].baseKcal * s.lowest else days[j].baseKcal * s.highest - kcal[j]
        var left = abs(amount)
        var open = window.filter { room(it) > 1e-9 }
        while (left > 1e-9 && open.isNotEmpty()) {
            val share = left / open.size
            for (j in open) {
                val take = min(share, room(j))
                kcal[j] += if (amount < 0) -take else take
                left -= take
            }
            open = open.filter { room(it) > 1e-9 }
        }
        return if (amount < 0) left else -left
    }

    /**
     * [personId]'s balancing from the household's records, worked through
     * [LOOK_BACK_DAYS] before [today] up to [BalanceSettings.MAX_SPREAD] days
     * after. [settings] defaults to the person's own; pass them turned on to
     * see what balancing would do.
     */
    fun forPerson(
        personId: String,
        today: IsoDate,
        household: Household,
        plan: List<PlanEntry>,
        eaten: List<EatenMark>,
        drinks: List<PlannedDrink>,
        drinkCounts: List<DrinkCount>,
        inventory: List<InventoryItem>,
        recipes: (String) -> Recipe?,
        catalog: FoodCatalog,
        settings: BalanceSettings? = null,
    ): BalanceResult? {
        val person = household.person(personId) ?: return null
        val s = (settings ?: person.balancing).normalized()
        val dates = IsoDates.range(IsoDates.plusDays(today, -LOOK_BACK_DAYS), IsoDates.plusDays(today, BalanceSettings.MAX_SPREAD))
        val days = dates.map { BalanceDay(it, person.dailyKcal() * household.templateFor(personId, it).kcalMultiplier) }
        val base = days.associate { it.date to it.baseKcal }
        // Filled in as the days are worked through, so each day's portions use its balanced target.
        val factors = mutableMapOf<IsoDate, Double>()
        val calc = PlanCalculator(household, recipes, catalog, kcalFactor = { pid, date -> if (pid == personId) factors[date] ?: 1.0 else 1.0 }, plan = plan)
        val from = dates.first()
        val mine = plan.filter { it.date >= from && it.date < today && it.attendees.any { a -> a.personId == personId } }.groupBy { it.date }
        val marked = eaten.filter { it.personId == personId }.map { it.entryId }.toSet()
        val myDrinks = drinks.filter { it.date >= from && it.date < today }
        val myCounts = drinkCounts.filter { it.personId == personId }
        return run(days, today, s) { date, target ->
            base[date]?.takeIf { it > 0 }?.let { factors[date] = target / it }
            difference(personId, date, mine[date].orEmpty(), marked, myDrinks, myCounts, inventory, recipes, catalog, calc)
        }
    }

    /** [forPerson] from a whole snapshot. */
    fun forPerson(snapshot: Snapshot, catalog: FoodCatalog, personId: String, today: IsoDate, settings: BalanceSettings? = null): BalanceResult? {
        val recipes = snapshot.library.recipes.associateBy { it.id }
        val d = snapshot.data
        return forPerson(personId, today, d.household, d.plan, d.eaten, d.drinks, d.drinkCounts, d.inventory, recipes::get, catalog, settings)
    }

    /**
     * How far [personId]'s recorded eating on [date] was from what [calc]
     * gave them, in kcal, or null when nothing was recorded that day:
     *
     * - A meal marked eaten counts its servings and any amounts they recorded
     *   (set_portion) against the plain portion: 1.5 servings is half a
     *   portion over. Recorded amounts count even without the mark.
     * - An outside meal logged with its nutrition counts what it had against
     *   that meal's share of the day's target.
     * - A meal eaten as a fixed share (set_meal split/share) counts what that share
     *   really holds, as planned. At an occasion with no other meal it replaces the
     *   occasion's target; beside other meals it all counts as over, because it takes
     *   nothing from them.
     * - A skipped meal counts as nothing eaten at that meal.
     * - Drinks they gave a count for count in full: drinks aren't part of the target.
     * - Meals not marked, and outside meals logged without nutrition, count as planned.
     */
    fun difference(
        personId: String,
        date: IsoDate,
        entries: List<PlanEntry>,
        marked: Set<String>,
        drinks: List<PlannedDrink>,
        drinkCounts: List<DrinkCount>,
        inventory: List<InventoryItem>,
        recipes: (String) -> Recipe?,
        catalog: FoodCatalog,
        calc: PlanCalculator,
    ): Double? {
        var recorded = false
        var diff = 0.0
        // Fixed shares take nothing from the occasion's other meals: their calories sit on top of what those
        // are sized to. With no other meal at the occasion, the share is the occasion and replaces its target.
        val shareKcal = linkedMapOf<String, Double>()
        val covered = mutableSetOf<String>()
        for (e in entries.filter { it.date == date }) {
            val a = e.attendees.firstOrNull { it.personId == personId } ?: continue
            fun share() = calc.targetFor(personId, date, e.occasionId)?.kcal ?: 0.0
            val src = e.source
            if (a.share == null) covered += e.occasionId
            when (src) {
                MealSource.Skip -> { recorded = true; diff -= share() }
                is MealSource.External -> src.nutrients?.let { n -> recorded = true; diff += n.kcal * a.servings - share() }
                is MealSource.FromRecipe, is MealSource.Leftover -> {
                    val eatenIt = e.id in marked
                    val fixed = a.share != null
                    if (eatenIt || a.amounts.isNotEmpty() || fixed) recorded = true
                    if (!(eatenIt || a.amounts.isNotEmpty() || fixed) || (a.servings == 1.0 && a.amounts.isEmpty() && !fixed)) continue
                    val recipeId = when (src) {
                        is MealSource.FromRecipe -> src.recipeId
                        is MealSource.Leftover -> inventory.firstOrNull { it.id == src.inventoryItemId }?.recipeId
                        else -> null
                    } ?: continue
                    val one = e.copy(source = MealSource.FromRecipe(recipeId), attendees = listOf(a))
                    val p = runCatching { calc.portions(one) }.getOrNull()?.portions?.firstOrNull() ?: continue
                    if (fixed) shareKcal[e.occasionId] = (shareKcal[e.occasionId] ?: 0.0) + p.rounded().nutrients.kcal
                    else diff += p.rounded().nutrients.kcal - p.solution.rounded().nutrients.kcal
                }
            }
        }
        for ((occasion, kcal) in shareKcal) {
            diff += kcal - if (occasion in covered) 0.0 else calc.targetFor(personId, date, occasion)?.kcal ?: 0.0
        }
        val drunk = DrinkIntake.of(personId, date, drinks, drinkCounts, recipes, catalog)
        if (drunk.drinks > 0) { recorded = true; diff += drunk.nutrients.kcal }
        return if (recorded) diff else null
    }

    /**
     * Balancing for every household member who has it on (or [everyone]),
     * keyed by person id.
     */
    fun forHousehold(snapshot: Snapshot, catalog: FoodCatalog, today: IsoDate, everyone: Boolean = false): Map<String, BalanceResult> =
        snapshot.data.household.people.filter { it.kind == PersonKind.MEMBER && (everyone || it.balancing.enabled) }
            .mapNotNull { p -> forPerson(snapshot, catalog, p.id, today)?.let { p.id to it } }.toMap()

    /** A calculator whose targets follow [balances]: what each person's portions are on the plate. */
    fun calculator(household: Household, recipes: (String) -> Recipe?, catalog: FoodCatalog, balances: Map<String, BalanceResult>, plan: List<PlanEntry> = emptyList()): PlanCalculator =
        PlanCalculator(household, recipes, catalog, kcalFactor = { pid, date -> balances[pid]?.factor(date) ?: 1.0 }, plan = plan)
}
