package io.github.wellnoted.batchwise.core.export

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.units.UnitSystem

/** One person's share of one planned meal. */
data class MealRow(
    val entryId: String,
    val date: IsoDate,
    val occasionId: String,
    /** The occasion as people name it ("Dinner", "Snack"). */
    val occasion: String,
    val meal: String,
    val recipeId: String,
    val personId: String,
    val person: String,
    /** Calories and macros of their portion; null for a leftover or a meal with nothing known. */
    val nutrients: Nutrients?,
    val servings: Double,
    val cookedOn: String?,
    val eaten: Boolean,
    val note: String?,
)

/** One ingredient of one person's portion of one meal. */
data class LineRow(
    val entryId: String,
    val date: IsoDate,
    val occasionId: String,
    val occasion: String,
    val meal: String,
    val recipeId: String,
    val personId: String,
    val person: String,
    val ingredient: String,
    val prep: String?,
    /** What the portion holds in the recipe's own unit, or null for something unmeasured ("to taste"). */
    val quantity: Quantity?,
    /** Grams of it when they can be worked out, else null. */
    val grams: Double?,
)

/**
 * The meals and ingredients of a date range as the export tables are made from: one row per meal and person, and one per
 * ingredient in each person's portion. Everything an export shows (the CSV tables and the workbook) comes from here, so
 * they agree. See [MealsCsv] and [MealsWorkbook].
 */
class MealsData(
    val household: Household,
    val scope: PlanScope,
    val from: IsoDate,
    val to: IsoDate,
    val system: UnitSystem,
    val scopeLabel: String,
    /** Who is in scope: the household's members at home, or a trip's party. */
    val people: List<Person>,
    val meals: List<MealRow>,
    val lines: List<LineRow>,
) {
    companion object {
        /**
         * The data for [from]..[to] as [scope] sees it. [plan] is every planned meal (filtered here); [calc] works out each
         * person's portion; [recipe] and [leftoverName] give titles; [eaten] maps a meal's id to the people who marked it eaten.
         */
        fun collect(
            household: Household,
            plan: List<PlanEntry>,
            scope: PlanScope,
            from: IsoDate,
            to: IsoDate,
            calc: PlanCalculator,
            recipe: (String) -> Recipe?,
            system: UnitSystem = UnitSystem.US,
            eaten: Map<String, Set<String>> = emptyMap(),
            leftoverName: (String) -> String? = { null },
        ): MealsData {
            val order = household.dayTemplates.flatMap { it.occasions }.map { it.id }.distinct()
            val labels = household.dayTemplates.flatMap { it.occasions }.associate { it.id to it.label }
            fun label(id: String) = labels[id] ?: id.replaceFirstChar { it.uppercase() }
            val entries = Trips.inScope(household, plan.filter { it.date in from..to }, scope)
                .sortedWith(compareBy({ it.date }, { order.indexOf(it.occasionId).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it.occasionId }, { it.id }))
            val meals = mutableListOf<MealRow>()
            val lines = mutableListOf<LineRow>()
            for (e in entries) {
                val title = when (val s = e.source) {
                    is MealSource.FromRecipe -> recipe(s.recipeId)?.title ?: "Missing recipe"
                    is MealSource.External -> s.name
                    is MealSource.Leftover -> leftoverName(s.inventoryItemId) ?: "Leftovers"
                    MealSource.Skip -> "Skipped"
                }
                val recipeId = (e.source as? MealSource.FromRecipe)?.recipeId.orEmpty()
                val ate = eaten[e.id].orEmpty()
                val portions = runCatching { calc.portions(e) }.getOrNull()
                for (a in e.attendees) {
                    val name = household.person(a.personId)?.name ?: a.personId
                    val rounded = portions?.portions?.firstOrNull { it.attendee.personId == a.personId }?.rounded()
                    val external = (e.source as? MealSource.External)?.nutrients?.let { it * a.servings }
                    meals += MealRow(
                        e.id, e.date, e.occasionId, label(e.occasionId), title, recipeId, a.personId, name, rounded?.nutrients ?: external,
                        a.servings, e.cookedOn, a.personId in ate, e.note,
                    )
                    // This person's lines: sized to their target, or as the recipe is written for a meal made by servings.
                    val own: List<Triple<String, String?, Pair<Quantity?, Double?>>> = when {
                        rounded != null -> rounded.lines.map { Triple(it.name, it.prep, it.quantity to it.grams) }
                        portions != null && portions.byServings.any { it.personId == a.personId } -> {
                            val written = portions.asWritten(a)
                            portions.recipe.ingredients.mapIndexed { i, ing -> Triple(ing.name, ing.prep, written[i] to null) }
                        }
                        else -> emptyList()
                    }
                    own.forEach { (ingredient, prep, amount) ->
                        val (q, grams) = amount
                        val g = grams ?: q?.takeIf { it.unit.dimension == Dimension.MASS }?.let { it.amount * it.unit.toBase }
                        lines += LineRow(e.id, e.date, e.occasionId, label(e.occasionId), title, recipeId, a.personId, name, ingredient, prep, q, g)
                    }
                }
            }
            return MealsData(
                household, scope, from, to, system, MealsCsv.scopeLabel(household, scope), Trips.people(household, scope), meals, lines,
            )
        }
    }
}
