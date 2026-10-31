package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.max

/** A local date and time to the minute, `2026-10-26T20:00`. Like [IsoDate], these strings sort chronologically. */
typealias IsoDateTime = String

/** A planned meal something is thawed for. */
@Serializable
data class ThawMeal(
    val entryId: String,
    val date: IsoDate,
    val occasionId: String,
    /** The recipe's title, or the leftover's name. */
    val title: String,
    val people: List<String>,
)

/**
 * One frozen item to move out of the freezer, for one or more planned meals.
 * Acting on it is `move_inventory` with [itemId], [to] and [count].
 */
@Serializable
data class ThawStep(
    val itemId: String,
    val name: String,
    /** "ingredient" (raw food a recipe uses) or "leftover" (a frozen container planned as a meal). */
    val kind: String,
    val meals: List<ThawMeal>,
    /** Where it thaws: the fridge, or the pantry for bread. */
    val to: StorageLocation,
    /** Units to move when only some of the item is needed. Null moves the whole item. */
    val count: Double? = null,
    /** How much, in words: "all of it", "2 of 4 cans", "1 of 3 containers". */
    val amount: String,
    /** When to move it: the evening before, or an earlier evening for something that takes longer. */
    val moveBy: IsoDateTime,
    /** The last moment it can go in and still thaw in time. */
    val latest: IsoDateTime,
    /** When it has to be thawed: the meal, less cooking time for an ingredient. */
    val neededBy: IsoDateTime,
    val thawHours: Int,
    /** Where [thawHours] comes from: "food" (the food's own thaw time) or the kind of food, e.g. "whole poultry". */
    val thawBasis: String,
    /** "planned" (moveBy is still ahead), "due" (move it now) or "too_late" (it won't thaw in the fridge in time). */
    val status: String,
    /** For [status] too_late: a quicker way to get it ready. */
    val quickThaw: String? = null,
    /** One line for a list or a reminder. */
    val summary: String,
)

/** Frozen food a planned recipe uses that goes in straight from the freezer (peas, berries): nothing to move. */
@Serializable
data class FromFrozen(val itemId: String, val name: String, val meals: List<ThawMeal>)

/** What to take out of the freezer, and when, for the planned meals from [from] to [to]. */
@Serializable
data class ThawSchedule(
    val from: IsoDate,
    val to: IsoDate,
    /** The time the plan was worked out for; [ThawStep.status] is relative to it. */
    val now: IsoDateTime,
    /** Soonest to move first. */
    val steps: List<ThawStep>,
    val fromFrozen: List<FromFrozen>,
    val notes: List<String>,
)

/**
 * Thaw planning: which frozen items planned meals need, and when to move them
 * to the fridge so they're thawed in time. Raw ingredients are matched to
 * freezer items the way [InventoryStock] matches stock (the food, or the name
 * for unlinked items), after what's already in the fridge or pantry; frozen
 * leftover containers are found the way [Leftovers] finds them. Thawing
 * itself is a move ([io.github.wellnoted.batchwise.core.state.Change.MoveInventory]),
 * so the plan only reads.
 */
object ThawPlan {
    private const val EPS = 1e-6

    /** Things go in in the evening, so they thaw overnight. */
    const val EVENING_MINUTE = 20 * 60

    /** A meal's usual time of day, from its occasion id, in minutes after midnight. */
    fun mealMinute(occasionId: String): Int {
        val id = occasionId.lowercase()
        return when {
            id.startsWith("breakfast") -> 8 * 60
            id.startsWith("brunch") -> 10 * 60 + 30
            id.startsWith("lunch") -> 12 * 60
            id.startsWith("snack") -> 15 * 60
            id.startsWith("dinner") || id.startsWith("supper") || id == "meal" -> 18 * 60
            else -> 12 * 60
        }
    }

    /** Hours a frozen thing takes in the fridge, and what that figure comes from. */
    data class ThawTime(val hours: Int, val basis: String, val to: StorageLocation = StorageLocation.FRIDGE)

    private fun words(vararg w: String) = Regex("""\b(${w.joinToString("|")})\b""", RegexOption.IGNORE_CASE)
    private val WHOLE = words("whole", "turkey", "hen", "capon", "goose")
    private val CUTS = words(
        "breasts?", "thighs?", "legs?", "wings?", "drumsticks?", "tenders?", "tenderloins?", "mince", "minced", "ground",
        "cutlets?", "fillets?", "strips?", "pieces?", "diced", "cubed", "sausages?",
    )
    private val ROAST = words("roast", "joint", "shoulder", "brisket", "leg of", "rack of", "whole", "pork belly")

    /**
     * How long [item] takes to thaw in the fridge. The food's own
     * [Food.thawHours] wins (0 means it goes in frozen); otherwise it's by
     * kind: whole birds and roasts longest (a day per 2 kg when the weight is
     * known, never less than a day), raw cuts and mince overnight and the
     * next morning (16 hours, so the evening before works for dinner), fish,
     * sausages and cooked portions overnight. Null means it's used straight from frozen
     * (vegetables, fruit, frozen meals). [grams] is one unit's weight, when
     * known: units thaw side by side.
     */
    fun thawTime(item: InventoryItem, food: Food?, category: ShelfCategory, grams: Double? = null): ThawTime? {
        food?.thawHours?.let { return if (it <= 0) null else ThawTime(it, "food", if (category == ShelfCategory.BREAD) StorageLocation.PANTRY else StorageLocation.FRIDGE) }
        val name = item.name + " " + (food?.name ?: "")
        val byWeight = grams?.let { ceil(it / 2000.0 * 24).toInt() } ?: 0
        return when (category) {
            ShelfCategory.RAW_POULTRY ->
                if (WHOLE.containsMatchIn(name) && !CUTS.containsMatchIn(name)) {
                    val guess = if (grams != null) 24 else if (Regex("""\bturkey\b""", RegexOption.IGNORE_CASE).containsMatchIn(name)) 72 else 48
                    ThawTime(max(max(byWeight, guess), 24), "whole poultry")
                } else ThawTime(max(16, byWeight), "raw poultry")
            ShelfCategory.RAW_MEAT ->
                if (ROAST.containsMatchIn(name)) ThawTime(max(if (grams != null) byWeight else 36, 24), "a roast or joint")
                else ThawTime(max(16, byWeight), "raw meat")
            ShelfCategory.GROUND_MEAT -> ThawTime(max(16, byWeight), "ground meat")
            ShelfCategory.RAW_FISH -> ThawTime(max(12, byWeight), "fish and seafood")
            ShelfCategory.CURED_MEAT -> ThawTime(12, "bacon and sausages")
            ShelfCategory.LEFTOVERS, ShelfCategory.COOKED ->
                if ((grams ?: 0.0) > 1500) ThawTime(24, "a large cooked batch") else ThawTime(12, "a cooked portion")
            ShelfCategory.BREAD -> ThawTime(3, "bread", StorageLocation.PANTRY)
            ShelfCategory.MILK, ShelfCategory.YOGURT, ShelfCategory.CULTURED_DAIRY, ShelfCategory.SOFT_CHEESE, ShelfCategory.HARD_CHEESE, ShelfCategory.BUTTER -> ThawTime(24, "dairy")
            ShelfCategory.EGGS, ShelfCategory.TOFU -> ThawTime(12, category.label)
            ShelfCategory.CONDIMENTS -> ThawTime(24, "stock and sauces")
            ShelfCategory.OTHER -> ThawTime(24, "food")
            else -> null
        }
    }

    /** A frozen item a meal (or a batch) draws on: [units] of it, or all that's left of an uncounted one. */
    private class Need(
        val item: InventoryItem,
        val kind: String,
        val units: Double,
        val meals: List<ThawMeal>,
        val neededBy: Long,
        val food: Food?,
        val recipe: Recipe?,
    )

    /**
     * What to move out of the freezer for planned meals from [from] to [to],
     * as of [now] (the household's local time). Meals already eaten, cooked
     * or past are left out. Earlier meals from today on are served first, so
     * a container or pack two meals could use is only counted once.
     *
     * Each item gets one step, unless its meals are too far apart to thaw
     * together (a thawed item keeps for its fridge days); then one per thaw.
     * A step moves the whole item, or [ThawStep.count] units when only some
     * are needed. It's due the evening before ([EVENING_MINUTE]), or an
     * earlier evening for slow things like a whole turkey; too_late steps
     * suggest a cold-water or microwave thaw.
     */
    fun forRange(from: IsoDate, to: IsoDate, s: Snapshot, catalog: FoodCatalog, now: IsoDateTime): ThawSchedule {
        requireIsoDate(from)
        requireIsoDate(to)
        require(from <= to) { "from must not be after to" }
        val nowAt = parse(now)
        val today = dateOf(nowAt)
        val notes = mutableListOf<String>()
        val recipes = s.library.recipes.associateBy { it.id }
        val eaten = s.data.eaten.map { it.entryId to it.personId }.toSet()
        val start = minOf(today, from)
        val entries = s.data.plan
            .filter { it.date in start..to && it.date >= today && at(it.date, mealMinute(it.occasionId)) > nowAt }
            .sortedWith(compareBy({ it.date }, { mealMinute(it.occasionId) }, { it.id }))
        val needs = mutableListOf<Need>()
        val fromFrozen = linkedMapOf<String, Pair<InventoryItem, MutableList<ThawMeal>>>()
        val inventory = s.data.inventory.filter { !it.inProgress }
        fun reported(date: IsoDate) = date >= from

        // Leftovers: containers planned as meals, and meals cooked ahead, served in date order.
        val containers = inventory.filter { it.isLeftover && (it.quantity?.amount ?: 0.0) > 0 }
        val left = containers.associate { it.id to it.quantity!!.amount }.toMutableMap()
        for (e in entries) {
            for (a in e.attendees) {
                if ((e.id to a.personId) in eaten) continue
                val target = when (val src = e.source) {
                    is MealSource.Leftover -> containers.firstOrNull { it.id == src.inventoryItemId }
                    is MealSource.FromRecipe -> if (!e.fromContainer) null
                    else Leftovers.candidates(src.recipeId, a.personId, containers).firstOrNull { (left[it.id] ?: 0.0) > EPS }
                    else -> null
                } ?: continue
                if ((left[target.id] ?: 0.0) <= EPS) continue
                val take = minOf(a.servings, left[target.id]!!)
                left[target.id] = left[target.id]!! - take
                if (target.location != StorageLocation.FREEZER || !reported(e.date)) continue
                val recipe = target.recipeId?.let(recipes::get)
                needs += Need(
                    target, "leftover", take, listOf(ThawMeal(e.id, e.date, e.occasionId, recipe?.title ?: target.name, listOf(a.personId))),
                    at(e.date, mealMinute(e.occasionId)), null, recipe,
                )
            }
        }

        // Raw ingredients: meals still to be cooked, one batch per run of days with the same recipe, cooked on the first.
        // A recipe made fresh is cooked on each day it's eaten, so each day is a batch of its own.
        val calc = PlanCalculator(s.data.household, recipes::get, catalog, plan = s.data.plan)
        val stock = inventory.filter { !it.isLeftover && it.level != StockLevel.OUT }
        val fridgeLeft = mutableMapOf<String, Double>()
        val frozenLeft = mutableMapOf<String, Double>()
        // Ready to eat: nothing to cook, so nothing to thaw for it.
        val toCook = entries.filter { e ->
            e.cookedOn == null && e.source is MealSource.FromRecipe && e.attendees.any { (e.id to it.personId) !in eaten } &&
                recipes[e.source.recipeId]?.prep != PrepStyle.READY_TO_EAT
        }
        val batches = toCook.groupBy { (it.source as MealSource.FromRecipe).recipeId }.flatMap { (id, list) ->
            val fresh = recipes[id]?.prep == PrepStyle.FRESH
            list.fold(mutableListOf<MutableList<PlanEntry>>()) { acc, e ->
                val last = acc.lastOrNull()?.last()
                val joins = last != null && if (fresh) last.date == e.date else IsoDates.daysBetween(last.date, e.date) <= 1
                if (joins) acc.last() += e else acc += mutableListOf(e)
                acc
            }
        }.sortedWith(compareBy({ it.first().date }, { mealMinute(it.first().occasionId) }))
        for (batch in batches) {
            val first = batch.first()
            val recipe = recipes[(first.source as MealSource.FromRecipe).recipeId]
            val problems = mutableListOf<PlanProblem>()
            val demands = calc.demands(batch, problems)
            problems.filter { it is PlanProblem.MissingRecipe || it is PlanProblem.MissingPerson }.mapTo(notes) { it.describe() }
            if (recipe == null) continue
            val cookMinutes = (recipe.prepMinutes ?: 60).coerceAtLeast(15)
            val neededBy = at(first.date, mealMinute(first.occasionId)) - cookMinutes
            val meals = batch.map { e -> ThawMeal(e.id, e.date, e.occasionId, recipe.title, e.attendees.map { it.personId }) }
            demands.filter { it.quantity != null }.groupBy { it.foodId ?: ("name:" + InventoryStock.nameKey(it.name)) }.forEach { (_, group) ->
                val foodId = group.first().foodId
                val food = foodId?.let(catalog::food)
                val names = group.map { InventoryStock.nameKey(it.name) }.toSet()
                val matching = stock.filter { item ->
                    foodId != null && InventoryStock.foodIdOf(item, s.data.ingredientMatches) == foodId ||
                        item.foodId == null && InventoryStock.nameKey(item.name) in names
                }
                if (matching.none { it.location == StorageLocation.FREEZER }) return@forEach
                val needGrams = food?.let { f -> group.map { f.grams(it.quantity!!) }.takeIf { gs -> gs.all { it != null } }?.sumOf { it!! } }

                // What's already out of the freezer goes first. Some of an unknown amount is taken to be enough.
                var remaining = needGrams ?: 1.0
                for (item in matching.filter { it.location != StorageLocation.FREEZER }) {
                    if (remaining <= EPS) break
                    if (item.level == StockLevel.LOW) continue
                    val perUnit = InventoryStock.gramsPerUnit(item, food)
                    val q = item.quantity
                    if (needGrams == null || q == null || perUnit == null) { remaining = 0.0; break }
                    val have = fridgeLeft[item.id] ?: (q.amount * perUnit)
                    val take = minOf(have, remaining)
                    fridgeLeft[item.id] = have - take
                    remaining -= take
                }
                if (remaining <= EPS) return@forEach

                val frozen = matching.filter { it.location == StorageLocation.FREEZER }
                    .sortedBy { ShelfLife.useBy(it, catalog.food(it.foodId ?: "")).date ?: "9999-12-31" }
                for (item in frozen) {
                    if (remaining <= EPS) break
                    val q = item.quantity
                    val have = frozenLeft[item.id] ?: q?.amount ?: 1.0
                    if (have <= EPS) continue
                    val perUnit = InventoryStock.gramsPerUnit(item, food)
                    val units = when {
                        q == null || needGrams == null || perUnit == null -> have
                        q.unit.dimension == Dimension.COUNT -> minOf(ceil(remaining / perUnit - EPS), have)
                        else -> have // a measured block thaws whole
                    }
                    frozenLeft[item.id] = have - units
                    remaining = if (q == null || needGrams == null || perUnit == null) 0.0 else remaining - units * perUnit
                    if (!reported(first.date)) continue
                    val itemFood = catalog.food(InventoryStock.foodIdOf(item, s.data.ingredientMatches) ?: "") ?: food
                    val category = ShelfLife.categoryFor(item, itemFood)
                    if (thawTime(item, itemFood, category, unitGrams(item, itemFood)) == null) {
                        fromFrozen.getOrPut(item.id) { item to mutableListOf() }.second += meals
                    } else {
                        needs += Need(item, "ingredient", units, meals, neededBy, itemFood, null)
                    }
                }
            }
        }

        val steps = needs.groupBy { it.item.id }.flatMap { (_, mine) -> stepsFor(mine.sortedBy { it.neededBy }, nowAt) }
            .sortedWith(compareBy({ it.moveBy }, { it.name.lowercase() }))
        val frozenList = fromFrozen.values.map { (item, meals) -> FromFrozen(item.id, item.name, mergeMeals(meals)) }
        return ThawSchedule(from, to, stamp(nowAt), steps, frozenList, notes.distinct())
    }

    /** One step per thaw: needs join the first while they're within its thawed keeping time. */
    private fun stepsFor(needs: List<Need>, nowAt: Long): List<ThawStep> {
        val item = needs.first().item
        val food = needs.first().food
        val category = ShelfLife.categoryFor(item, food)
        val time = thawTime(item, food, category, unitGrams(item, food)) ?: ThawTime(12, "food")
        val keeps = ShelfLife.keepDays(category, food, needs.first().recipe).fridge ?: 2
        val groups = mutableListOf<MutableList<Need>>()
        for (n in needs) {
            val g = groups.lastOrNull()
            if (g != null && IsoDates.daysBetween(dateOf(moveBy(g.first().neededBy, time.hours)), dateOf(n.neededBy)) <= keeps) g += n else groups += mutableListOf(n)
        }
        return groups.map { g ->
            val neededBy = g.first().neededBy
            val latest = neededBy - time.hours * 60L
            val moveBy = moveBy(neededBy, time.hours)
            val units = g.sumOf { it.units }
            val q = item.quantity
            val whole = q == null || q.unit.dimension != Dimension.COUNT || units >= q.amount - EPS
            val leftover = g.first().kind == "leftover"
            val amount = when {
                whole && q != null && q.unit.dimension == Dimension.COUNT && q.amount > 1 + EPS -> "all ${countWords(q.amount, q.unit, leftover)}"
                whole -> "all of it"
                else -> "${InventoryStock.fmt(units)} of ${countWords(q!!.amount, q.unit, leftover)}"
            }
            val status = when {
                nowAt < moveBy -> "planned"
                nowAt < latest -> "due"
                else -> "too_late"
            }
            val meals = mergeMeals(g.flatMap { it.meals })
            val place = time.to.name.lowercase()
            val firstMeal = meals.first()
            val summary = when (status) {
                "too_late" -> "${item.name}: too late to thaw in the $place for ${firstMeal.date} ${firstMeal.occasionId}"
                else -> "Move ${if (whole) "the " + item.name.lowercase() else "$amount of the " + item.name.lowercase()} to the $place by ${pretty(moveBy)} for ${firstMeal.date} ${firstMeal.occasionId}"
            }
            ThawStep(
                item.id, item.name, g.first().kind, meals, time.to, if (whole) null else units, amount,
                stamp(moveBy), stamp(latest), stamp(neededBy), time.hours, time.basis, status,
                if (status == "too_late") quickThaw(item, category, leftover, thawGrams(item, food, if (whole) q?.amount ?: 1.0 else units), nowAt, neededBy) else null,
                summary,
            )
        }
    }

    /** The latest evening that still leaves [hours] before [neededBy]. */
    private fun moveBy(neededBy: Long, hours: Int): Long {
        val latest = neededBy - hours * 60L
        val day = latest.floorDiv(MINUTES_PER_DAY)
        val evening = day * MINUTES_PER_DAY + EVENING_MINUTE
        return if (evening <= latest) evening else evening - MINUTES_PER_DAY
    }

    private fun quickThaw(item: InventoryItem, category: ShelfCategory, leftover: Boolean, grams: Double?, nowAt: Long, neededBy: Long): String = when {
        leftover || category == ShelfCategory.COOKED || category == ShelfCategory.LEFTOVERS ->
            "Reheat it from frozen: in the microwave or a covered pan, until it's hot right through."
        category == ShelfCategory.BREAD -> "Toast it from frozen, or warm it in the oven for a few minutes."
        else -> {
            val minutes = grams?.let { ceil(it / 450.0 * 30).toLong().coerceAtLeast(30) }
            val enough = minutes == null || nowAt + minutes <= neededBy
            val howLong = minutes?.let { m -> if (m < 90) "about $m minutes" else "about ${InventoryStock.fmt(ceil(m / 30.0) / 2)} hours" } ?: "about 30 minutes per 450 g (1 lb)"
            if (enough) "Thaw the ${item.name.lowercase()} in cold water instead: sealed in a bag, under cold water changed every 30 minutes, $howLong. Cook it as soon as it's thawed, or use the microwave's defrost setting and cook it straight away."
            else "There isn't time for a cold-water thaw ($howLong): use the microwave's defrost setting and cook the ${item.name.lowercase()} straight away."
        }
    }

    /** Grams in one unit of [item], or all of it when it's measured. */
    private fun unitGrams(item: InventoryItem, food: Food?): Double? {
        val q = item.quantity
        if (item.isLeftover) return item.portionGrams
        val per = InventoryStock.gramsPerUnit(item, food) ?: return null
        return if (q != null && q.unit.dimension != Dimension.COUNT) per * q.amount else per
    }

    /** The weight of [units] of [item] (all of it when it's measured), when known. */
    private fun thawGrams(item: InventoryItem, food: Food?, units: Double): Double? {
        val q = item.quantity
        val one = unitGrams(item, food) ?: return null
        return if (q == null || q.unit.dimension != Dimension.COUNT) one else one * units
    }

    private fun countWords(n: Double, unit: MeasureUnit, leftover: Boolean): String {
        val word = when {
            leftover -> "container"
            unit == MeasureUnit.ITEM -> ""
            else -> unit.symbol
        }
        if (word.isEmpty()) return InventoryStock.fmt(n)
        return "${InventoryStock.fmt(n)} $word" + if (n != 1.0 && word.all { it.isLetter() }) "s" else ""
    }

    private fun mergeMeals(meals: List<ThawMeal>): List<ThawMeal> =
        meals.groupBy { it.entryId }.map { (_, same) -> same.first().copy(people = same.flatMap { it.people }.distinct()) }
            .sortedWith(compareBy({ it.date }, { mealMinute(it.occasionId) }))

    // ---- Minutes since 1970-01-01 00:00, local time ----

    private const val MINUTES_PER_DAY = 24 * 60L
    private const val EPOCH = "1970-01-01"

    private fun at(date: IsoDate, minute: Int): Long = IsoDates.daysBetween(EPOCH, date) * MINUTES_PER_DAY + minute

    private fun dateOf(t: Long): IsoDate = IsoDates.plusDays(EPOCH, t.floorDiv(MINUTES_PER_DAY).toInt())

    /** `2026-10-26T20:00`, or with seconds; a bare date means midnight. */
    fun parse(t: IsoDateTime): Long {
        val date = runCatching { requireIsoDate(t.take(10)) }.getOrElse { throw IllegalArgumentException("expected yyyy-MM-ddTHH:mm, got '$t'") }
        if (t.length == 10) return at(date, 0)
        val m = Regex("""^T(\d{2}):(\d{2})(:\d{2}(\.\d+)?)?$""").matchEntire(t.substring(10))
            ?: throw IllegalArgumentException("expected yyyy-MM-ddTHH:mm, got '$t'")
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        require(h in 0..23 && min in 0..59) { "not a time: '$t'" }
        return at(date, h * 60 + min)
    }

    fun stamp(t: Long): IsoDateTime {
        val m = t.mod(MINUTES_PER_DAY)
        return "${dateOf(t)}T${(m / 60).toString().padStart(2, '0')}:${(m % 60).toString().padStart(2, '0')}"
    }

    private fun pretty(t: Long): String = stamp(t).replace('T', ' ')
}
