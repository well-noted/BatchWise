package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.macros.MacroTarget
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.scaling.PortionSolution
import io.github.wellnoted.batchwise.core.scaling.PortionSolver
import io.github.wellnoted.batchwise.core.scaling.RoundedPortion
import io.github.wellnoted.batchwise.core.scaling.amountFor
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.scaling.SolverOptions
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.units.Quantity

data class AttendeePortion(val attendee: Attendee, val target: MacroTarget, val solution: PortionSolution) {
    /**
     * What this person has: the solved portion times their servings, with any
     * ingredient amounts they recorded in place of those lines, and the
     * nutrients of that. This is the portion to show and to count in a day's totals.
     */
    fun rounded(precise: Boolean = false): RoundedPortion =
        solution.rounded(precise, attendee.servings, attendee.amounts)

    /** Each line's unrounded amount for this person, or null for unmeasured lines. Recorded amounts win. */
    fun quantities(): List<Quantity?> {
        val solved = solution.quantities()
        return solution.resolved.lines.mapIndexed { i, l ->
            solution.amountFor(i, attendee.amounts)
                ?: solved[i]?.let { q -> l.ingredient.unit?.let { Quantity(q * attendee.servings, it) } }
        }
    }
}

data class EntryPortions(
    val entry: PlanEntry,
    val recipe: Recipe,
    val portions: List<AttendeePortion>,
    /**
     * Attendees who get the recipe as written, scaled by servings, because it
     * can't be portioned to a target (usually no nutrition data yet).
     */
    val byServings: List<Attendee> = emptyList(),
) {
    /** The multiplier on the recipe's listed quantities for an attendee in [byServings]. */
    fun servingsFactor(a: Attendee) = a.servings / recipe.servings

    /**
     * Each line's amount for an attendee in [byServings]: the recipe as
     * written times [servingsFactor], with their recorded amounts in place.
     */
    fun asWritten(a: Attendee): List<Quantity?> {
        val factor = servingsFactor(a)
        return recipe.ingredients.mapIndexed { i, ing ->
            a.amounts[PortionAmounts.key(i)]?.takeIf { it.amount >= 0 }
                ?: if (ing.quantity != null && ing.unit != null) Quantity(ing.quantity * factor, ing.unit) else null
        }
    }
}

sealed interface PlanProblem {
    val entryId: String

    /** A sentence for people and agents. */
    fun describe(): String

    data class MissingRecipe(override val entryId: String, val recipeId: String) : PlanProblem {
        override fun describe() = "Plan entry $entryId uses recipe $recipeId, which doesn't exist"
    }

    data class MissingPerson(override val entryId: String, val personId: String) : PlanProblem {
        override fun describe() = "Plan entry $entryId includes $personId, who isn't in the household"
    }

    /**
     * The recipe couldn't be portioned to targets, so it was scaled by
     * servings instead: quantities as written × attendee servings ÷ recipe
     * servings. Amounts are still right for shopping; macros aren't balanced.
     */
    data class ScaledByServings(override val entryId: String, val recipeTitle: String, val reason: String) : PlanProblem {
        override fun describe() = "'$recipeTitle' was scaled by servings, not portioned to targets ($reason)"
    }

    /**
     * The recipe's linked ingredients and its stated nutrition disagree, or
     * the stated numbers don't add up. Portions used the more trustworthy
     * side ([reason] says which); the links are worth checking.
     */
    data class NutritionInDoubt(override val entryId: String, val recipeTitle: String, val reason: String) : PlanProblem {
        override fun describe() = "'$recipeTitle': $reason"
    }

    @Deprecated("No longer produced: unportionable recipes are scaled by servings (ScaledByServings).")
    data class Unscalable(override val entryId: String, val reason: String) : PlanProblem {
        override fun describe() = "Plan entry $entryId can't be scaled: $reason"
    }
}

/**
 * Turns plan entries into per-person portions and shopping demands.
 *
 * [kcalFactor] scales a person's daily calories on a date before portions are
 * worked out: calorie balancing ([io.github.wellnoted.batchwise.core.planning.Balancing])
 * passes it for the portions people are shown. Shopping, cooking and prep
 * keep the default (1), so batches are bought and made for the normal
 * targets and balancing only changes how much of it each person has.
 *
 * [plan] is the entries around the one being portioned. It's how an occasion
 * with several meals for the same person shares its target out (see
 * [PlanEntry.weight]); without it every meal is sized to the whole target.
 */
class PlanCalculator(
    private val household: Household,
    private val recipes: (String) -> Recipe?,
    private val catalog: FoodCatalog,
    private val options: SolverOptions = SolverOptions(),
    private val kcalFactor: (personId: String, date: IsoDate) -> Double = { _, _ -> 1.0 },
    private val plan: List<PlanEntry> = emptyList(),
) {
    /**
     * The person's target for an occasion on a date. An occasion that isn't in
     * that day's template gets an even share of the day, so ad-hoc occasions
     * still produce a sensible portion.
     */
    fun targetFor(personId: String, date: IsoDate, occasionId: String): MacroTarget? {
        val person = household.person(personId) ?: return null
        val template = household.templateFor(personId, date)
        val f = kcalFactor(personId, date)
        val daily = if (f == 1.0) person.dailyTarget() else person.macroProfile.target(person.dailyKcal() * f, person.body?.weightKg)
        return template.occasionTargets(daily)[occasionId]
            ?: daily * (template.kcalMultiplier / (template.occasions.size + 1).coerceAtLeast(1))
    }

    /**
     * The part of the occasion's target that [entry] gets [personId]: its
     * weight over the weights of every meal they have at that occasion that is
     * sized to the target (a recipe or leftover meal that isn't a fixed share).
     * 1 when it's their only one.
     */
    fun mealFraction(entry: PlanEntry, personId: String): Double {
        fun sized(e: PlanEntry) = (e.source is MealSource.FromRecipe || e.source is MealSource.Leftover) &&
            e.attendees.any { it.personId == personId && it.share == null }
        val others = plan.filter { it.id != entry.id && it.date == entry.date && it.occasionId == entry.occasionId && sized(it) }
        if (others.isEmpty()) return 1.0
        return entry.weight / (entry.weight + others.sumOf { it.weight })
    }

    /** [targetFor] for one meal: its part of the occasion's target when there are several. */
    fun targetFor(entry: PlanEntry, personId: String): MacroTarget? =
        targetFor(personId, entry.date, entry.occasionId)?.let { t -> mealFraction(entry, personId).let { f -> if (f == 1.0) t else t * f } }

    fun portions(entry: PlanEntry, problems: MutableList<PlanProblem> = mutableListOf()): EntryPortions? {
        val source = entry.source as? MealSource.FromRecipe ?: return null
        val recipe = recipes(source.recipeId) ?: run {
            problems += PlanProblem.MissingRecipe(entry.id, source.recipeId); return null
        }
        val resolved = ResolvedRecipe.resolve(recipe, catalog)
        val byServings = mutableListOf<Attendee>()
        var fallbackReason: String? = null
        val portions = entry.attendees.mapNotNull { a ->
            val target = targetFor(entry, a.personId) ?: run {
                problems += PlanProblem.MissingPerson(entry.id, a.personId); return@mapNotNull null
            }
            val share = a.share
            runCatching {
                AttendeePortion(a, target, if (share != null) PortionSolver.fixed(resolved, share * recipe.servings, target) else PortionSolver.solve(resolved, target, options))
            }
                .onFailure {
                    // A share that can't be worked out in nutrients is still that much of the recipe.
                    byServings += if (share != null) a.copy(servings = a.servings * share * recipe.servings, share = null) else a
                    if (share == null) fallbackReason = fallbackReason ?: it.message ?: "can't be portioned"
                }
                .getOrNull()
        }
        fallbackReason?.let { problems += PlanProblem.ScaledByServings(entry.id, recipe.title, it) }
        portions.firstOrNull()?.solution?.basis?.takeIf { it.inDoubt }?.let { problems += PlanProblem.NutritionInDoubt(entry.id, recipe.title, it.reason) }
        return EntryPortions(entry, recipe, portions, byServings)
    }

    /**
     * Shopping demands for the given entries. The caller picks the entries:
     * any date range, past days included.
     */
    fun demands(entries: List<PlanEntry>, problems: MutableList<PlanProblem> = mutableListOf()): List<Demand> =
        entries.flatMap { entry ->
            val ep = portions(entry, problems) ?: return@flatMap emptyList()
            val portioned = ep.portions.flatMap { p ->
                val quantities = p.quantities()
                ep.recipe.ingredients.mapIndexed { i, ing ->
                    Demand(name = ing.name, foodId = ing.foodId, quantity = quantities[i], sourceRef = entry.id, date = entry.date)
                }
            }
            val asWritten = ep.byServings.flatMap { a ->
                val quantities = ep.asWritten(a)
                ep.recipe.ingredients.mapIndexed { i, ing ->
                    Demand(name = ing.name, foodId = ing.foodId, quantity = quantities[i], sourceRef = entry.id, date = entry.date)
                }
            }
            portioned + asWritten
        }
}
