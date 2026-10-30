package io.github.wellnoted.batchwise.core.record

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.DrinkCount
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.household.PortionAmounts
import io.github.wellnoted.batchwise.core.household.WaterDay
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.nutrition.Nutrient
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Drinks
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.scaling.NutritionBasis
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.round

/**
 * What one person ate and drank over a range of days, for someone outside
 * the household to read: a doctor, or a doctor's software. Only what the
 * person said they had is in it (see [MealRecords.build]); meals that were
 * only planned are left out and counted in [leftOut].
 *
 * The format is described in docs/meal-record-format.md. Every measured
 * number carries its unit; dates are ISO yyyy-MM-dd.
 */
@Serializable
data class MealRecord(
    val format: String = FORMAT,
    val version: Int = VERSION,
    /** When it was made, ISO-8601 with an offset, or null when the caller didn't say. */
    val generatedAt: String? = null,
    val person: RecordPerson,
    val from: IsoDate,
    val to: IsoDate,
    /** How the record was put together, in sentences for people. */
    val notes: List<String>,
    val leftOut: LeftOut,
    /** Every day from [from] to [to], in order, with or without anything recorded. */
    val days: List<RecordDay>,
    /** All days added up. */
    val totals: NutrientSet,
) {
    companion object {
        const val FORMAT = "batchwise-meal-record"
        const val VERSION = 1
    }
}

@Serializable
data class RecordPerson(val id: String, val name: String)

/** A number and its unit: 31.5 g, 2 servings, 150 ml. */
@Serializable
data class Measure(val value: Double, val unit: String)

/**
 * A nutrient amount. [lowerBound] is true when some of what went into it had
 * no figure for this nutrient, so the real amount is at least [value].
 */
@Serializable
data class NutrientValue(val value: Double, val unit: String, val lowerBound: Boolean = false)

/** The nutrients the food catalog knows, each with its unit. [alcohol] only appears where a drink had some. */
@Serializable
data class NutrientSet(
    val energy: NutrientValue,
    val protein: NutrientValue,
    val fat: NutrientValue,
    val saturatedFat: NutrientValue,
    val carbohydrate: NutrientValue,
    val fiber: NutrientValue,
    val sugar: NutrientValue,
    val sodium: NutrientValue,
    val alcohol: NutrientValue? = null,
) {
    operator fun plus(o: NutrientSet) = NutrientSet(
        energy + o.energy, protein + o.protein, fat + o.fat, saturatedFat + o.saturatedFat,
        carbohydrate + o.carbohydrate, fiber + o.fiber, sugar + o.sugar, sodium + o.sodium,
        when {
            alcohol == null -> o.alcohol
            o.alcohol == null -> alcohol
            else -> alcohol + o.alcohol
        },
    )

    companion object {
        val ZERO = of(Nutrients.ZERO)

        /** [n] rounded to one decimal, with [Nutrients.missing] as lower bounds. */
        fun of(n: Nutrients, alcoholG: Double? = null): NutrientSet {
            fun v(x: Double, unit: String, which: Nutrient) = NutrientValue(round1(x), unit, which in n.missing)
            return NutrientSet(
                v(n.kcal, "kcal", Nutrient.KCAL), v(n.proteinG, "g", Nutrient.PROTEIN), v(n.fatG, "g", Nutrient.FAT),
                v(n.satFatG, "g", Nutrient.SAT_FAT), v(n.carbsTotalG, "g", Nutrient.CARBS), v(n.fiberG, "g", Nutrient.FIBER),
                v(n.sugarG, "g", Nutrient.SUGAR), v(n.sodiumMg, "mg", Nutrient.SODIUM),
                alcoholG?.takeIf { it > 0 }?.let { NutrientValue(round1(it), "g") },
            )
        }
    }
}

private operator fun NutrientValue.plus(o: NutrientValue): NutrientValue {
    require(unit == o.unit) { "can't add $unit to ${o.unit}" }
    return NutrientValue(round1(value + o.value), unit, lowerBound || o.lowerBound)
}

/** Which meal of the day: the day template's occasion id and its label ("lunch", "Lunch"). */
@Serializable
data class Slot(val id: String, val label: String)

@Serializable
data class LeftOut(
    /** Meals on the plan for this person in the range that they didn't mark eaten. */
    val plannedMealsNotEaten: Int,
    /** Meals on the plan marked skipped. */
    val skippedMeals: Int,
    /** Drinks on the plan for this person that they recorded none of. */
    val plannedDrinksNotHad: Int,
    /** Eaten marks whose meal is no longer on the plan, so there's nothing to describe. */
    val eatenMarksWithoutMeal: Int,
    val note: String,
)

@Serializable
data class RecordDay(
    val date: IsoDate,
    val items: List<RecordItem>,
    /** The day's items added up. */
    val totals: NutrientSet,
    /** The person's target for the day, from their plan settings. Null when they have none. */
    val target: DayTarget? = null,
    /** [totals] minus [target], for the four nutrients a target has. Positive is over. */
    val differenceFromTarget: DayTarget? = null,
    /** The plain water the person logged that day, in ml. Null when they logged none. Water has no nutrients, so it's not in [totals]. */
    val water: Measure? = null,
)

@Serializable
data class DayTarget(val energy: Measure, val protein: Measure, val carbohydrate: Measure, val fat: Measure)

/** One meal or drink the person had. */
@Serializable
data class RecordItem(
    /** "meal" or "drink". */
    val kind: String,
    val date: IsoDate,
    val slot: Slot,
    val name: String,
    /** "recipe", "leftover", "eaten_out" or "drink" (see the format doc). */
    val source: String,
    /** How we know they had it: "marked_eaten", "logged_meal" or "drink_count". */
    val recordedAs: String,
    /** For meals: how many of the person's portions they had. For drinks: how many drinks. */
    val quantity: Measure,
    val recipeId: String? = null,
    /** When a recipe meal was cooked, if before the day it was eaten (cooked ahead). */
    val cookedOn: IsoDate? = null,
    /** True when the person recorded amounts of single ingredients that differ from their portion. */
    val amountsChangedByPerson: Boolean = false,
    /** What went into this person's portion. Empty for meals eaten out and drinks without a recipe. */
    val ingredients: List<RecordIngredient> = emptyList(),
    /** For drinks: one drink's volume, as poured. */
    val volumePerDrink: Measure? = null,
    /** For drinks: alcohol by volume. */
    val alcoholByVolume: Measure? = null,
    /** Null when nothing is known about this item's nutrition. */
    val nutrients: NutrientSet?,
    /** Where the numbers come from: "ingredients", "recipe_label", "logged_estimate", "drink_label" or "unknown". */
    val nutritionBasis: String,
    /** True when [nutrients] is an estimate rather than worked out from weighed, linked ingredients. */
    val estimate: Boolean,
    /** Why it's an estimate, in sentences for people. Empty when [estimate] is false. */
    val estimateReasons: List<String> = emptyList(),
)

@Serializable
data class RecordIngredient(
    val name: String,
    /** The amount in the recipe's unit, or null for lines like "pepper, to taste". */
    val amount: Measure? = null,
    /** The amount in grams, when it can be worked out. */
    val weight: Measure? = null,
    val foodId: String? = null,
    val foodName: String? = null,
    /** True when the person recorded this amount themselves, in place of the portion's. */
    val changedByPerson: Boolean = false,
    /** True when this line's nutrition is counted in the item's nutrients. */
    val nutritionCounted: Boolean,
    /** This line's nutrients, when they come from its food. */
    val nutrients: NutrientSet? = null,
)

/** Builds [MealRecord]s and writes them as JSON or CSV. */
object MealRecords {
    /** The longest range one record covers. */
    const val MAX_DAYS = 366

    /** The JSON a record is written as and read back from. */
    val json = Json {
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun toJson(record: MealRecord): String = json.encodeToString(MealRecord.serializer(), record)

    fun fromJson(text: String): MealRecord = json.decodeFromString(MealRecord.serializer(), text).also {
        require(it.format == MealRecord.FORMAT) { "not a meal record: format is '${it.format}'" }
    }

    /** [build] from a whole snapshot. */
    fun build(
        snapshot: Snapshot,
        catalog: FoodCatalog,
        personId: String,
        from: IsoDate,
        to: IsoDate,
        today: IsoDate,
        generatedAt: String? = null,
    ): MealRecord {
        val recipes = snapshot.library.recipes.associateBy { it.id }
        val d = snapshot.data
        return build(personId, from, to, today, d.household, d.plan, d.eaten, d.drinks, d.drinkCounts, d.inventory, recipes::get, catalog, generatedAt, d.water)
    }

    /**
     * What [personId] had from [from] to [to], inclusive.
     *
     * A planned meal is in it when they marked it eaten, or when it's an
     * outside meal logged with its nutrition on or before [today] (the app
     * counts those as eaten without a mark). A drink is in it when they
     * recorded how many they had. Each day has the water they logged
     * ([water]), apart from the items. Nothing else is: planned meals they
     * didn't mark are counted in [MealRecord.leftOut], and whether a meal
     * was cooked doesn't matter.
     */
    fun build(
        personId: String,
        from: IsoDate,
        to: IsoDate,
        today: IsoDate,
        household: Household,
        plan: List<PlanEntry>,
        eaten: List<EatenMark>,
        drinks: List<PlannedDrink>,
        drinkCounts: List<DrinkCount>,
        inventory: List<InventoryItem>,
        recipes: (String) -> Recipe?,
        catalog: FoodCatalog,
        generatedAt: String? = null,
        water: List<WaterDay> = emptyList(),
    ): MealRecord {
        requireIsoDate(from)
        requireIsoDate(to)
        require(from <= to) { "the range ends before it starts" }
        require(IsoDates.daysBetween(from, to) < MAX_DAYS) { "a record covers at most $MAX_DAYS days" }
        val person = household.person(personId) ?: throw IllegalArgumentException("there's no person $personId")
        val calc = PlanCalculator(household, recipes, catalog, plan = plan)

        val marked = eaten.filter { it.personId == personId }.map { it.entryId }.toSet()
        val mine = plan.filter { it.date in from..to && it.attendees.any { a -> a.personId == personId } }
        var notEaten = 0
        var skipped = 0
        val meals = mutableListOf<RecordItem>()
        for (e in mine) {
            val logged = e.source is MealSource.External && (e.source as MealSource.External).nutrients != null && e.date <= today
            when {
                e.source is MealSource.Skip -> skipped++
                e.id in marked -> meals += meal(e, personId, "marked_eaten", household, calc, inventory, recipes, catalog)
                logged -> meals += meal(e, personId, "logged_meal", household, calc, inventory, recipes, catalog)
                else -> notEaten++
            }
        }
        val planIds = plan.map { it.id }.toSet()
        val orphanMarks = eaten.count { it.personId == personId && it.date in from..to && it.entryId !in planIds }

        val myDrinks = drinks.filter { it.date in from..to && (personId in it.people || drinkCounts.any { c -> c.drinkId == it.id && c.personId == personId }) }
        // Being on a drink is having one, for drinks added before that was counted.
        val counts = DrinkCount.withDefaults(drinks, drinkCounts).filter { it.personId == personId }.associate { it.drinkId to it.count }
        val drinkItems = myDrinks.mapNotNull { d -> counts[d.id]?.let { drink(d, it, personId, household, recipes, catalog) } }
        val drinksNotHad = myDrinks.count { it.id !in counts }

        val byDay = (meals + drinkItems).groupBy { it.date }
        val days = IsoDates.range(from, to).map { date ->
            val items = byDay[date].orEmpty().sortedWith(compareBy({ slotOrder(household, personId, date, it.slot.id) }, { it.kind != "meal" }, { it.name }))
            val totals = items.mapNotNull { it.nutrients }.fold(NutrientSet.ZERO) { acc, n -> acc + n }
            val target = (person.dailyTarget() * household.templateFor(personId, date).kcalMultiplier).takeIf { it.kcal > 0 }?.let {
                DayTarget(Measure(round1(it.kcal), "kcal"), Measure(round1(it.proteinG), "g"), Measure(round1(it.carbsG), "g"), Measure(round1(it.fatG), "g"))
            }
            val diff = target?.let {
                DayTarget(
                    Measure(round1(totals.energy.value - it.energy.value), "kcal"), Measure(round1(totals.protein.value - it.protein.value), "g"),
                    Measure(round1(totals.carbohydrate.value - it.carbohydrate.value), "g"), Measure(round1(totals.fat.value - it.fat.value), "g"),
                )
            }
            val ml = water.firstOrNull { it.personId == personId && it.date == date }?.totalMl?.takeIf { it > 0 }
            RecordDay(date, items, totals, target, diff, ml?.let { Measure(round1(it), "ml") })
        }

        val notes = listOf(
            "Only meals and drinks ${person.name} recorded as had are included: meals marked eaten, outside meals logged with their nutrition, and drinks with a count.",
            "Meals that were only planned are left out, whether or not they were cooked.",
            "Amounts are for ${person.name}'s own portion, including any changes they recorded. Nutrition comes from the food catalog (mostly USDA figures) and is rounded to one decimal.",
            "Items marked estimate=true are estimates; estimateReasons says why. A value with lowerBound=true is at least that much.",
            "A day with no items means nothing was recorded that day, not that nothing was eaten.",
            "Water is the plain water ${person.name} logged, in ml, for each day they logged some. It has no nutrients and isn't in the totals.",
        )
        val leftOut = LeftOut(
            plannedMealsNotEaten = notEaten,
            skippedMeals = skipped,
            plannedDrinksNotHad = drinksNotHad,
            eatenMarksWithoutMeal = orphanMarks,
            note = "Planned meals and drinks that ${person.name} didn't record as had are not in this record. These are their counts.",
        )
        return MealRecord(
            generatedAt = generatedAt,
            person = RecordPerson(person.id, person.name),
            from = from, to = to, notes = notes, leftOut = leftOut, days = days,
            totals = days.fold(NutrientSet.ZERO) { acc, d -> acc + d.totals },
        )
    }

    private fun slot(household: Household, personId: String, date: IsoDate, occasionId: String) =
        Slot(
            occasionId,
            household.templateFor(personId, date).occasions.firstOrNull { it.id == occasionId }?.label
                ?: if (occasionId == PlannedDrink.ON_ITS_OWN) PlannedDrink.ON_ITS_OWN_LABEL else occasionId,
        )

    private fun slotOrder(household: Household, personId: String, date: IsoDate, occasionId: String): Int =
        household.templateFor(personId, date).occasions.indexOfFirst { it.id == occasionId }.let { if (it < 0) Int.MAX_VALUE else it }

    private fun meal(
        e: PlanEntry,
        personId: String,
        recordedAs: String,
        household: Household,
        calc: PlanCalculator,
        inventory: List<InventoryItem>,
        recipes: (String) -> Recipe?,
        catalog: FoodCatalog,
    ): RecordItem {
        val a = e.attendees.first { it.personId == personId }
        val base = RecordItem(
            kind = "meal", date = e.date, slot = slot(household, personId, e.date, e.occasionId), name = "", source = "",
            recordedAs = recordedAs, quantity = Measure(round2(a.servings), "servings"), nutrients = null, nutritionBasis = "unknown", estimate = true,
        )
        return when (val src = e.source) {
            is MealSource.External -> base.copy(
                name = src.name, source = "eaten_out",
                // An outside meal's nutrition is per person per serving.
                nutrients = src.nutrients?.let { NutrientSet.of(it * a.servings) },
                nutritionBasis = if (src.nutrients != null) "logged_estimate" else "unknown",
                estimateReasons = listOf(
                    if (src.nutrients != null) "Nutrition is an estimate logged with the meal (for example from a photo or a menu), not worked out from ingredients."
                    else "No nutrition was logged with this meal.",
                ),
            )
            is MealSource.FromRecipe -> {
                val recipe = recipes(src.recipeId)
                val cooked = e.cookedOn?.takeIf { it < e.date }
                if (recipe == null) base.copy(name = "Recipe ${src.recipeId} (no longer in the library)", source = "recipe", recipeId = src.recipeId, cookedOn = cooked,
                    estimateReasons = listOf("The recipe has been deleted, so its ingredients and nutrition aren't known."))
                else recipeItem(base.copy(source = "recipe", cookedOn = cooked), e, personId, recipe, calc, catalog, extraReason = null)
            }
            is MealSource.Leftover -> {
                val item = inventory.firstOrNull { it.id == src.inventoryItemId }
                val recipe = item?.recipeId?.let(recipes)
                val leftover = base.copy(source = "leftover", name = item?.name ?: "Leftovers")
                if (recipe == null) leftover.copy(estimateReasons = listOf("The leftover container is gone or wasn't from a recipe, so its nutrition isn't known."))
                else recipeItem(
                    leftover.copy(name = recipe.title), e.copy(source = MealSource.FromRecipe(recipe.id)), personId, recipe, calc, catalog,
                    extraReason = "Worked out as this person's portion of the recipe the leftovers came from; the container itself wasn't weighed.",
                )
            }
            MealSource.Skip -> error("skipped meals aren't recorded")
        }
    }

    private fun recipeItem(
        base: RecordItem,
        e: PlanEntry,
        personId: String,
        recipe: Recipe,
        calc: PlanCalculator,
        catalog: FoodCatalog,
        extraReason: String?,
    ): RecordItem {
        val a = e.attendees.first { it.personId == personId }
        val ep = runCatching { calc.portions(e) }.getOrNull()
        val portion = ep?.portions?.firstOrNull { it.attendee.personId == personId }
        val resolved = portion?.solution?.resolved ?: ResolvedRecipe.resolve(recipe, catalog)
        // Each reason is something that makes the numbers an estimate.
        val reasons = mutableListOf<String>()
        extraReason?.let { reasons += it }
        val ingredients: List<RecordIngredient>
        val nutrients: Nutrients
        val basis: String
        if (portion != null) {
            val r = portion.rounded()
            val declared = portion.solution.basis.basis == NutritionBasis.DECLARED
            ingredients = resolved.lines.mapIndexed { i, l ->
                val line = r.lines[i]
                val counted = !declared && l.food != null && line.grams != null
                ingredient(line.name, line.quantity, line.grams, l.food?.id, l.food?.name, PortionAmounts.key(i) in a.amounts && line.quantity == a.amounts[PortionAmounts.key(i)],
                    counted, if (counted) l.food!!.nutrientsFor(line.grams!!) else null)
            }
            nutrients = r.nutrients
            basis = if (declared) "recipe_label" else "ingredients"
            if (declared) reasons += "Nutrition is from the recipe's stated figures per serving, scaled to this portion: ${portion.solution.basis.reason}."
            else if (portion.solution.basis.inDoubt) reasons += "The recipe's stated nutrition and its ingredients disagree: ${portion.solution.basis.reason}."
        } else {
            // Not portioned to a target (usually no nutrition data): the recipe as written, by servings.
            val factor = a.servings / recipe.servings
            ingredients = resolved.lines.mapIndexed { i, l ->
                val key = PortionAmounts.key(i)
                val own = a.amounts[key]?.takeIf { PortionAmounts.fits(l.ingredient, l.food, it) }
                val q = own ?: l.ingredient.quantity?.let { qty -> l.ingredient.unit?.let { Quantity(qty * factor, it) } }
                val g = q?.let { l.food?.grams(it) }
                val counted = l.food != null && g != null
                ingredient(l.ingredient.name, q, g, l.food?.id, l.food?.name, own != null, counted, if (counted) l.food!!.nutrientsFor(g!!) else null)
            }
            nutrients = Nutrients.sum(ingredients.mapIndexedNotNull { i, ing -> if (ing.nutritionCounted) resolved.lines[i].food!!.nutrientsFor(ing.weight!!.value) else null })
            basis = if (ingredients.any { it.nutritionCounted }) "ingredients" else "unknown"
        }
        val uncounted = ingredients.filter { !it.nutritionCounted && it.amount != null && basis == "ingredients" }
        if (uncounted.isNotEmpty()) {
            val one = uncounted.size == 1
            reasons += "${uncounted.size} measured ingredient${if (one) "" else "s"} (${uncounted.joinToString { it.name }}) " +
                "${if (one) "isn't" else "aren't"} linked to a food with a known weight, so ${if (one) "it adds" else "they add"} no nutrition."
        }
        val known = basis != "unknown"
        if (!known) reasons += "Nothing in this recipe is linked to a food with nutrition, so its nutrition isn't known."
        return base.copy(
            name = base.name.ifEmpty { recipe.title }, recipeId = recipe.id,
            amountsChangedByPerson = ingredients.any { it.changedByPerson },
            ingredients = ingredients,
            nutrients = if (known) NutrientSet.of(nutrients) else null,
            nutritionBasis = basis,
            estimate = reasons.isNotEmpty(),
            estimateReasons = reasons,
        )
    }

    private fun ingredient(
        name: String, q: Quantity?, grams: Double?, foodId: String?, foodName: String?, changed: Boolean, counted: Boolean, n: Nutrients?,
    ) = RecordIngredient(
        name = name,
        amount = q?.let { Measure(round2(it.amount), it.unit.symbol) },
        weight = grams?.let { Measure(round1(it), "g") },
        foodId = foodId, foodName = foodName, changedByPerson = changed, nutritionCounted = counted,
        nutrients = n?.let { NutrientSet.of(it) },
    )

    private fun drink(d: PlannedDrink, count: Double, personId: String, household: Household, recipes: (String) -> Recipe?, catalog: FoodCatalog): RecordItem {
        val recipe = d.drink.recipeId?.let(recipes)
        val fromRecipe = recipe?.let { ResolvedRecipe.resolve(it, catalog).perServing }?.takeIf { it.kcal > 0 }
        val reasons = mutableListOf<String>()
        val per = when {
            fromRecipe != null -> fromRecipe
            d.drink.kcal != null -> {
                reasons += "Only the drink's calories are known (as labelled or estimated), not its other nutrients."
                Nutrients(kcal = d.drink.kcal, missing = Nutrient.entries.toSet() - Nutrient.KCAL)
            }
            else -> null
        }
        if (fromRecipe != null) reasons += "Nutrition is one serving of the drink's recipe."
        val alcohol = d.drink.alcoholG?.let { it * count }
        if (alcohol != null) reasons += "Alcohol is worked out from the drink's volume and strength (${d.drink.servingMl} ml at ${d.drink.abv}%)."
        else if (Drinks.hasAlcohol(d.drink, recipe, catalog)) reasons += "It has alcohol, but how much isn't known."
        return RecordItem(
            kind = "drink", date = d.date, slot = slot(household, personId, d.date, d.occasionId), name = d.drink.name,
            source = "drink", recordedAs = "drink_count", quantity = Measure(round2(count), "drinks"), recipeId = recipe?.id,
            volumePerDrink = d.drink.servingMl?.let { Measure(it, "ml") }, alcoholByVolume = d.drink.abv?.let { Measure(it, "%") },
            nutrients = per?.let { NutrientSet.of(it * count, alcohol) } ?: alcohol?.let { NutrientSet.of(Nutrients(missing = Nutrient.entries.toSet()), it) },
            nutritionBasis = if (fromRecipe != null) "ingredients" else if (per != null) "drink_label" else "unknown",
            estimate = true,
            estimateReasons = reasons.ifEmpty { listOf("Nothing is known about this drink's nutrition.") },
        )
    }

    /** The CSV columns, in order. One row per item; ingredients aren't in the CSV. */
    val CSV_COLUMNS = listOf(
        "date", "slot", "kind", "name", "source", "recorded_as", "quantity", "quantity_unit",
        "energy_kcal", "protein_g", "fat_g", "saturated_fat_g", "carbohydrate_g", "fiber_g", "sugar_g", "sodium_mg", "alcohol_g",
        "lower_bound_nutrients", "nutrition_basis", "estimate", "estimate_reasons",
    )

    /** [record]'s items as CSV (RFC 4180, comma-separated, a header row first), each day's water after its items. */
    fun toCsv(record: MealRecord): String {
        val rows = record.days.flatMap { d -> d.items.map(::csvRow) + listOfNotNull(d.water?.let { waterRow(d.date, it) }) }
        return (listOf(CSV_COLUMNS) + rows).joinToString("\r\n", postfix = "\r\n") { row -> row.joinToString(",") { csvField(it) } }
    }

    private fun csvRow(i: RecordItem): List<String> {
        val n = i.nutrients
        val vs = n?.let { listOf(it.energy, it.protein, it.fat, it.saturatedFat, it.carbohydrate, it.fiber, it.sugar, it.sodium) }
        val names = listOf("energy", "protein", "fat", "saturated_fat", "carbohydrate", "fiber", "sugar", "sodium")
        return listOf(i.date, i.slot.id, i.kind, i.name, i.source, i.recordedAs, num(i.quantity.value), i.quantity.unit) +
            (vs?.map { num(it.value) } ?: List(8) { "" }) + listOf(n?.alcohol?.value?.let(::num) ?: "") +
            listOf(vs?.let { v -> names.filterIndexed { k, _ -> v[k].lowerBound }.joinToString(";") } ?: "", i.nutritionBasis, i.estimate.toString(), i.estimateReasons.joinToString(" "))
    }

    /** A day's water: a row of its own, with no nutrients. */
    private fun waterRow(date: IsoDate, water: Measure): List<String> =
        listOf(date, "", "water", "Water", "water", "water_log", num(water.value), water.unit) + List(9) { "" } + listOf("", "none", "false", "")

    private fun csvField(s: String) = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    private fun num(x: Double) = if (x % 1.0 == 0.0) x.toLong().toString() else x.toString()
}

private fun round1(x: Double) = round(x * 10) / 10
private fun round2(x: Double) = round(x * 100) / 100
