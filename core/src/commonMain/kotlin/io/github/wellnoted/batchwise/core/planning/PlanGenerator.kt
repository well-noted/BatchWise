package io.github.wellnoted.batchwise.core.planning

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import io.github.wellnoted.batchwise.core.recipe.RecipeRef
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.scaling.PortionSolver
import io.github.wellnoted.batchwise.core.state.Change
import kotlinx.serialization.Serializable
import kotlin.random.Random

/** What the plan generator needs to know about a recipe without loading it. A phone's list row can be one. */
interface PlanCandidate : RecipeRef {
    val prepMinutes: Int?

    /** The title and ingredient names, each normalised like [IngredientMatcher.normalizeName]. Dislikes are matched against it. */
    val searchText: String

    /** Ingredients not linked to a food. */
    val unmatchedCount: Int

    companion object {
        fun searchText(r: Recipe): String =
            (listOf(r.title) + r.ingredients.map { it.name }).joinToString(" ") { IngredientMatcher.normalizeName(it) }
    }
}

/** A [PlanCandidate] made from a full recipe, for callers that hold the whole library. */
data class RecipeCandidate(
    override val id: String,
    override val title: String,
    override val parentId: String?,
    override val tags: Set<String>,
    override val prepMinutes: Int?,
    override val searchText: String,
    override val unmatchedCount: Int,
) : PlanCandidate {
    companion object {
        fun of(r: Recipe) = RecipeCandidate(r.id, r.title, r.parentId, r.tags, r.prepMinutes, PlanCandidate.searchText(r), r.ingredients.count { it.foodId == null })
    }
}

/** What to plan: the Create plan wizard's answers. */
@Serializable
data class PlanRequest(
    /** ISO dates. */
    val days: List<String>,
    /** Occasion ids, e.g. lunch and dinner. */
    val occasions: List<String>,
    /** Person id → the occasions they eat. */
    val people: Map<String, List<String>>,
    /** Cook once, eat this many days: each recipe covers this many of the chosen days in a row. */
    val portionsPerCook: Int = 3,
    /** Leave meals already planned alone; only empty slots are filled. */
    val keepExisting: Boolean = true,
    val favoritesFirst: Boolean = true,
    /** Only recipes this quick (prep minutes), or any when null. */
    val maxPrepMinutes: Int? = null,
    val seed: Long = 0,
)

/** One recipe cooked once and eaten over [days] at one occasion. */
@Serializable
data class PlannedChunk(
    val occasionId: String,
    val days: List<String>,
    val people: List<String>,
    val recipeId: String,
    val title: String,
    /** Other recipes that fit, best first, for swapping in the preview. */
    val alternatives: List<String>,
)

@Serializable
data class GeneratedPlan(val chunks: List<PlannedChunk>, val notes: List<String>) {
    fun entries(): List<PlanEntry> =
        chunks.flatMap { c -> c.days.map { d -> PlanEntry.ofRecipe(d, c.occasionId, c.recipeId, c.people.map { Attendee(it) }) } }

    /** Saving the plan: one change per entry, to submit or commit as one undoable batch. */
    fun changes(): List<Change> = entries().map { Change.UpsertPlanEntry(it) }

    /** The batch's description, e.g. "Create plan: 4 recipes over 6 days". */
    fun summary(): String =
        "Create plan: ${chunks.size} recipe${if (chunks.size == 1) "" else "s"} over ${entries().map { it.date }.distinct().size} days"
}

/**
 * Fills chosen days and meals with recipes. It respects each eater's diet and
 * allergies and the household's dislikes, prefers favourites and recipes that
 * can be portioned, avoids repeats (including last week's meals), and keeps
 * what's already planned. The same inputs and [PlanRequest.seed] always give
 * the same plan.
 */
object PlanGenerator {
    fun categoryFor(occasionId: String): MealCategory = when {
        occasionId == "breakfast" -> MealCategory.BREAKFAST
        occasionId.startsWith("snack") -> MealCategory.SNACK
        else -> MealCategory.MAIN
    }

    /** The week before [days], whose meals count as recently eaten. Null when [days] is empty. */
    fun recentWindow(days: List<IsoDate>): Pair<IsoDate, IsoDate>? {
        val first = days.minOrNull() ?: return null
        return IsoDates.plusDays(first, -7) to IsoDates.plusDays(first, -1)
    }

    /**
     * @param recipes the library, as summaries; grouped into dishes so each dish is a candidate once.
     * @param load the full recipe, for the diet and portioning checks.
     * @param existing entries already planned on the request's days.
     * @param recent entries in the week before (see [recentWindow]); their recipes score lower.
     */
    fun <T : PlanCandidate> generate(
        recipes: List<T>,
        load: (String) -> Recipe?,
        catalog: FoodCatalog,
        household: Household,
        favorites: Set<String>,
        existing: List<PlanEntry>,
        recent: List<PlanEntry>,
        req: PlanRequest,
    ): GeneratedPlan {
        val days = req.days.map(::requireIsoDate).distinct().sorted()
        if (days.isEmpty()) return GeneratedPlan(emptyList(), listOf("Pick at least one day."))
        val recentIds = recent.mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.toSet()
        val dislikes = household.dislikes
        val groups = RecipeGroups.of(recipes)
        val random = Random(req.seed)
        val used = mutableSetOf<String>()
        val notes = mutableListOf<String>()
        val chunks = mutableListOf<PlannedChunk>()
        val checked = HashMap<Pair<String, Set<String>>, Boolean>()

        /** Whether everyone eating can have it: no forbidden foods for their restrictions. */
        fun fits(recipeId: String, people: Set<String>): Boolean = checked.getOrPut(recipeId to people) {
            val r = load(recipeId) ?: return@getOrPut false
            val resolved = ResolvedRecipe.resolve(r, catalog)
            if (PortionSolver.chooseBasis(resolved) == null) return@getOrPut false
            val rules = people.mapNotNull { household.person(it) }.flatMap { it.restrictions }.map { it.rule }
            rules.none { rule -> resolved.lines.any { l -> l.food?.let { !rule.allows(it) } == true } }
        }

        for (occasion in req.occasions) {
            val people = req.people.filterValues { occasion in it }.keys.toList().sorted()
            if (people.isEmpty()) continue
            val category = categoryFor(occasion)
            val open = days.filter { d ->
                !req.keepExisting || existing.none { e -> e.date == d && e.occasionId == occasion && e.attendees.any { it.personId in people } }
            }
            if (open.size < days.size) notes += "Kept ${days.size - open.size} $occasion meal${if (days.size - open.size == 1) "" else "s"} already planned."
            if (open.isEmpty()) continue

            // Cheap scoring from the summaries first; the full diet check runs only on the best few.
            val pool = groups.filter { it.category == category }.map { it.canonical }
                .filter { s -> dislikes.none { w -> w in s.searchText } }
                .filter { s -> req.maxPrepMinutes == null || (s.prepMinutes ?: Int.MAX_VALUE) <= req.maxPrepMinutes }
                .map { s ->
                    var score = random.nextDouble()
                    if (req.favoritesFirst && s.id in favorites) score += 5
                    if (s.unmatchedCount == 0) score += 1
                    if (s.id in recentIds) score -= 3
                    s to score
                }
                .sortedByDescending { it.second }.map { it.first }
            val peopleSet = people.toSet()
            val usedBefore = used.toSet()
            val chunkDays = open.chunked(req.portionsPerCook.coerceIn(1, 7))
            // Unused recipes first; if they run out, repeat rather than leave days empty.
            val fitting = pool.asSequence().filter { fits(it.id, peopleSet) }
                .take(chunkDays.size + used.size + 6).toList().sortedBy { it.id in used }
            if (fitting.isEmpty()) {
                notes += "No ${category.label.lowercase()} recipes fit everyone eating $occasion. Check diets, dislikes and the prep-time limit."
                continue
            }
            chunkDays.forEachIndexed { i, ds ->
                // Not the same recipe as another meal on these days, if that can be helped.
                val sameDays = chunks.filter { c -> c.days.any { it in ds } }.map { it.recipeId }.toSet()
                val pick = fitting.firstOrNull { it.id !in used } ?: fitting.firstOrNull { it.id !in sameDays } ?: fitting[i % fitting.size]
                used += pick.id
                chunks += PlannedChunk(occasion, ds, people, pick.id, pick.title, fitting.map { it.id }.filter { it != pick.id })
            }
            if (fitting.count { it.id !in usedBefore } < chunkDays.size) notes += "Not enough different ${category.label.lowercase()} recipes fit everyone, so some repeat."
        }
        return GeneratedPlan(chunks.sortedWith(compareBy({ it.days.first() }, { req.occasions.indexOf(it.occasionId) })), notes.distinct())
    }
}
