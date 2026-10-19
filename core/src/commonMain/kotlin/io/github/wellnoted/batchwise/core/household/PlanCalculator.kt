package io.github.wellnoted.batchwise.core.household

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.macros.MacroTarget
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.scaling.PortionSolution
import io.github.wellnoted.batchwise.core.scaling.PortionSolver
import io.github.wellnoted.batchwise.core.scaling.SolverOptions
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.units.Quantity

data class AttendeePortion(val attendee: Attendee, val target: MacroTarget, val solution: PortionSolution)

data class EntryPortions(val entry: PlanEntry, val recipe: Recipe, val portions: List<AttendeePortion>)

sealed interface PlanProblem {
    data class MissingRecipe(val entryId: String, val recipeId: String) : PlanProblem
    data class MissingPerson(val entryId: String, val personId: String) : PlanProblem
    data class Unscalable(val entryId: String, val reason: String) : PlanProblem
}

/** Turns plan entries into per-person portions and shopping demands. */
class PlanCalculator(
    private val household: Household,
    private val recipes: (String) -> Recipe?,
    private val catalog: FoodCatalog,
    private val options: SolverOptions = SolverOptions(),
) {
    /**
     * The person's target for an occasion on a date. An occasion that isn't in
     * that day's template gets an even share of the day, so ad-hoc occasions
     * still produce a sensible portion.
     */
    fun targetFor(personId: String, date: IsoDate, occasionId: String): MacroTarget? {
        val person = household.person(personId) ?: return null
        val template = household.templateFor(personId, date)
        val daily = person.dailyTarget()
        return template.occasionTargets(daily)[occasionId]
            ?: daily * (template.kcalMultiplier / (template.occasions.size + 1).coerceAtLeast(1))
    }

    fun portions(entry: PlanEntry, problems: MutableList<PlanProblem> = mutableListOf()): EntryPortions? {
        val source = entry.source as? MealSource.FromRecipe ?: return null
        val recipe = recipes(source.recipeId) ?: run {
            problems += PlanProblem.MissingRecipe(entry.id, source.recipeId); return null
        }
        val resolved = ResolvedRecipe.resolve(recipe, catalog)
        val portions = entry.attendees.mapNotNull { a ->
            val target = targetFor(a.personId, entry.date, entry.occasionId) ?: run {
                problems += PlanProblem.MissingPerson(entry.id, a.personId); return@mapNotNull null
            }
            runCatching { AttendeePortion(a, target, PortionSolver.solve(resolved, target, options)) }
                .onFailure { problems += PlanProblem.Unscalable(entry.id, it.message ?: "cannot scale") }
                .getOrNull()
        }
        return EntryPortions(entry, recipe, portions)
    }

    /**
     * Shopping demands for the given entries. The caller picks the entries:
     * any date range, past days included.
     */
    fun demands(entries: List<PlanEntry>, problems: MutableList<PlanProblem> = mutableListOf()): List<Demand> =
        entries.flatMap { entry ->
            val ep = portions(entry, problems) ?: return@flatMap emptyList()
            ep.portions.flatMap { p ->
                val quantities = p.solution.quantities()
                ep.recipe.ingredients.mapIndexed { i, ing ->
                    val q = quantities[i]
                    Demand(
                        name = ing.name,
                        foodId = ing.foodId,
                        quantity = if (q != null && ing.unit != null) Quantity(q * p.attendee.servings, ing.unit) else null,
                        sourceRef = entry.id,
                    )
                }
            }
        }
}
