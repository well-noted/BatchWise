package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.math.round

/** One ingredient of one recipe, scaled to everyone's portions for the session. */
data class SessionLine(val name: String, val foodId: String?, val quantity: Quantity?, val prep: String?)

/** A recipe cooked once in the session for all its planned servings. */
data class SessionRecipe(
    val recipe: Recipe,
    val entries: List<PlanEntry>,
    val lines: List<SessionLine>,
    /** Each person's portions to fill, for the cooked-batch calculator ([CookedSplit]). */
    val shares: List<CookedSplit.Share>,
    /** True when shares go by calorie targets because the recipe can't be portioned. */
    val sharesByTarget: Boolean,
)

/** The same food prepared for several recipes: chop all the onions at once. */
data class PrepGroup(val name: String, val uses: List<PrepUse>)

data class PrepUse(val recipeTitle: String, val prep: String, val quantity: Quantity?)

/**
 * A multi-recipe cooking session: everything to gather, prep grouped by
 * ingredient, and one interleaved timeline (slow, hands-free steps started
 * first) from [CookScheduler].
 */
data class PrepSession(
    val recipes: List<SessionRecipe>,
    /** Every ingredient across the session, merged by food. */
    val gather: List<ListItem>,
    val prep: List<PrepGroup>,
    val schedule: CookSchedule,
    val notes: List<String>,
) {
    companion object {
        /**
         * A session for these recipes, cooked for all their [plan] entries
         * between [from] and [to]. Recipes with no entries in the range are left out,
         * and so are recipes made fresh ([PrepStyle.FRESH]): they're cooked on
         * the day, not ahead, so a note names them instead. Recipes that are
         * ready to eat ([PrepStyle.READY_TO_EAT]) have nothing to prepare, so
         * they're left out without a word.
         */
        fun build(
            recipeIds: List<String>,
            from: IsoDate,
            to: IsoDate,
            plan: List<PlanEntry>,
            load: (String) -> Recipe?,
            household: Household,
            catalog: FoodCatalog,
            /** The cook's chosen order of steps ([PlanOrder.key]), best first; empty lets the scheduler decide. */
            order: List<String> = emptyList(),
        ): PrepSession {
            val calc = PlanCalculator(household, load, catalog, plan = plan)
            val problems = mutableListOf<PlanProblem>()
            val onTheDay = recipeIds.distinct().mapNotNull(load).filter { it.prep.onTheDay }
            val fresh = onTheDay.filter { it.prep == PrepStyle.FRESH }
            val freshIds = onTheDay.map { it.id }.toSet()
            val inRange = plan.filter { it.date in from..to && (it.source as? MealSource.FromRecipe)?.recipeId in recipeIds }
            val freshNote = fresh.filter { r -> inRange.any { (it.source as MealSource.FromRecipe).recipeId == r.id } }
                .takeIf { it.isNotEmpty() }?.let { listOf("Made fresh on the day: ${it.joinToString { r -> r.title }}.") }.orEmpty()
            val planned = inRange.filter { (it.source as MealSource.FromRecipe).recipeId !in freshIds }
            // Meals already cooked (e.g. in an earlier session) aren't cooked again.
            val entries = planned.filter { it.cookedOn == null }
            val alreadyCooked = planned.size - entries.size
            val demands = calc.demands(entries, problems)

            val recipes = recipeIds.distinct().filter { it !in freshIds }.mapNotNull { id ->
                val recipe = load(id) ?: return@mapNotNull null
                val mine = entries.filter { (it.source as MealSource.FromRecipe).recipeId == id }.sortedBy { it.date }
                if (mine.isEmpty()) return@mapNotNull null
                val refs = mine.map { it.id }.toSet()
                val lines = demands.filter { it.sourceRef in refs }
                    .groupBy { it.foodId ?: ("name:" + ShoppingListBuilder.normalizeName(it.name)) }
                    .map { (_, ds) ->
                        val first = ds.first()
                        val prep = recipe.ingredients.firstOrNull { ShoppingListBuilder.normalizeName(it.name) == ShoppingListBuilder.normalizeName(first.name) }?.prep
                        SessionLine(first.name, first.foodId, sum(ds, catalog), prep)
                    }
                // One share per person: their servings across the session, weighed by their portion (or target) calories.
                val people = mine.flatMap { e -> e.attendees.map { it.personId } }.distinct()
                var byTarget = false
                val shares = people.map { pid ->
                    val servings = mine.sumOf { e -> e.attendees.firstOrNull { it.personId == pid }?.servings ?: 0.0 }
                    val firstEntry = mine.first { e -> e.attendees.any { it.personId == pid } }
                    val portion = runCatching { calc.portions(firstEntry.copy(attendees = firstEntry.attendees.filter { it.personId == pid }))?.portions?.firstOrNull() }.getOrNull()
                    val kcal = portion?.solution?.rounded()?.nutrients?.kcal?.takeIf { it > 0 }
                        ?: (calc.targetFor(pid, firstEntry.date, firstEntry.occasionId)?.kcal ?: 1.0).also { byTarget = true }
                    CookedSplit.Share(pid, round(servings).toInt().coerceAtLeast(1), kcal)
                }
                SessionRecipe(recipe, mine, lines, shares, byTarget)
            }

            val gather = ShoppingListBuilder(catalog).build(demands, household.routing).items
                .sortedWith(compareBy({ it.section }, { it.name.lowercase() }))

            val prep = recipes.flatMap { r -> r.lines.filter { !it.prep.isNullOrBlank() }.map { l -> l to r } }
                .groupBy { (l, _) -> l.foodId ?: ("name:" + ShoppingListBuilder.normalizeName(l.name)) }
                .map { (_, uses) ->
                    val (l0, _) = uses.first()
                    PrepGroup(l0.foodId?.let { catalog.food(it)?.name } ?: l0.name, uses.map { (l, r) -> PrepUse(r.recipe.title, l.prep!!.trim(), l.quantity) })
                }
                .sortedWith(compareByDescending<PrepGroup> { g -> g.uses.size }.thenBy { it.name.lowercase() })

            val schedule = CookScheduler.schedule(recipes.map { it.recipe }, household.kitchenSetup(), order)
            val cookedNote = if (alreadyCooked > 0) listOf("$alreadyCooked planned meal${if (alreadyCooked == 1) " was" else "s were"} already cooked, so ${if (alreadyCooked == 1) "it's" else "they're"} left out.") else emptyList()
            return PrepSession(recipes, gather, prep, schedule, problems.map(::describe).distinct() + cookedNote + freshNote)
        }

        /** A problem in the words the shopping list uses. */
        fun describe(p: PlanProblem): String = when (p) {
            is PlanProblem.MissingRecipe -> "A planned recipe (${p.recipeId}) is missing."
            is PlanProblem.MissingPerson -> "A plan entry names an unknown person (${p.personId})."
            is PlanProblem.ScaledByServings -> "${p.recipeTitle} has no nutrition to portion by, so it's bought as written for the servings planned."
            is PlanProblem.NutritionInDoubt -> "Check ${p.recipeTitle}'s ingredient links: ${p.reason}."
            else -> p.describe()
        }

        /** Adds up one ingredient's amounts, in grams when units differ and the food can convert them. */
        private fun sum(ds: List<Demand>, catalog: FoodCatalog): Quantity? {
            val qs = ds.mapNotNull { it.quantity }
            if (qs.isEmpty()) return null
            if (qs.all { it.unit == qs[0].unit }) return Quantity(qs.sumOf { it.amount }, qs[0].unit)
            val food = ds.first().foodId?.let(catalog::food)
            val grams = qs.map { q -> food?.grams(q) ?: (if (q.unit.dimension == Dimension.MASS) q.amount * q.unit.toBase else null) }
            return if (grams.all { it != null }) Quantity(grams.sumOf { it!! }, MeasureUnit.G) else qs.first()
        }
    }
}
