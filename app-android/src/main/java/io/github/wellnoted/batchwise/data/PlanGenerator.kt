package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.scaling.PortionSolver
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.time.LocalDate
import kotlin.random.Random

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
data class PlannedChunk(
    val occasionId: String,
    val days: List<String>,
    val people: List<String>,
    val recipeId: String,
    val title: String,
    /** Other recipes that fit, best first, for swapping in the preview. */
    val alternatives: List<String>,
)

class GeneratedPlan(val chunks: List<PlannedChunk>, val notes: List<String>) {
    fun entries(): List<PlanEntry> = chunks.flatMap { c -> c.days.map { d -> Planning.entry(d, c.occasionId, c.recipeId, c.people.map { Attendee(it) }) } }
}

/**
 * Fills chosen days and meals with recipes, the way the other app's Create plan
 * does, plus: it respects each eater's diet and allergies and the household's
 * dislikes, prefers favourites and recipes that can be portioned, avoids
 * repeats (including last week's meals), and keeps what's already planned.
 */
object PlanGenerator {
    /** Household dislikes: words that rule a recipe out ("mushroom", "olives"). TODO(core): no synced field for these yet. */
    private const val META_DISLIKES = "plan_dislikes"
    private const val META_LAST = "plan_last_request"

    fun dislikes(store: Store): List<String> =
        store.meta(META_DISLIKES)?.takeIf { it.isNotBlank() }?.let { runCatching { AppJson.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull() }.orEmpty()

    fun setDislikes(store: Store, words: List<String>) =
        store.setMeta(META_DISLIKES, AppJson.encodeToString(ListSerializer(String.serializer()), words.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()))

    /** The last request, so the wizard starts where it left off. */
    fun lastRequest(store: Store): PlanRequest? = store.meta(META_LAST)?.let { runCatching { AppJson.decodeFromString(PlanRequest.serializer(), it) }.getOrNull() }

    fun categoryFor(occasionId: String): MealCategory = when {
        occasionId == "breakfast" -> MealCategory.BREAKFAST
        occasionId.startsWith("snack") -> MealCategory.SNACK
        else -> MealCategory.MAIN
    }

    fun generate(store: Store, catalog: AppCatalog, req: PlanRequest): GeneratedPlan {
        store.setMeta(META_LAST, AppJson.encodeToString(PlanRequest.serializer(), req))
        val household = store.household() ?: Household()
        val days = req.days.sorted()
        if (days.isEmpty()) return GeneratedPlan(emptyList(), listOf("Pick at least one day."))
        val existing = store.planEntries(days.first(), days.last())
        val recent = store.planEntries(LocalDate.parse(days.first()).minusDays(7).toString(), LocalDate.parse(days.first()).minusDays(1).toString())
            .mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.toSet()
        val favorites = store.favorites()
        val dislikes = dislikes(store)
        val groups = RecipeGroups.of(store.summaries())
        val random = Random(req.seed)
        val used = mutableSetOf<String>()
        val notes = mutableListOf<String>()
        val chunks = mutableListOf<PlannedChunk>()
        val checked = HashMap<Pair<String, Set<String>>, Boolean>()

        /** Whether everyone eating can have it: no forbidden foods for their restrictions. */
        fun fits(recipeId: String, people: Set<String>): Boolean = checked.getOrPut(recipeId to people) {
            val r = store.recipe(recipeId) ?: return@getOrPut false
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
            if (open.size < days.size) notes += "Kept ${days.size - open.size} ${occasion} meal${if (days.size - open.size == 1) "" else "s"} already planned."
            if (open.isEmpty()) continue

            // Cheap scoring from the list first; the full diet check runs only on the best few.
            val pool = groups.filter { it.category == category }.map { it.canonical }
                .filter { s -> dislikes.none { w -> w in s.searchText } }
                .filter { s -> req.maxPrepMinutes == null || (s.prepMinutes ?: Int.MAX_VALUE) <= req.maxPrepMinutes }
                .map { s ->
                    var score = random.nextDouble()
                    if (req.favoritesFirst && s.id in favorites) score += 5
                    if (s.unmatchedCount == 0) score += 1
                    if (s.id in recent) score -= 3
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
                notes += "No ${category.label.lowercase()} recipes fit everyone eating ${occasion}. Check diets, dislikes and the prep-time limit."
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

    /** Saves the plan as one undoable change. */
    fun save(store: Store, plan: GeneratedPlan): Long? {
        val entries = plan.entries()
        if (entries.isEmpty()) return null
        return store.commit("Create plan: ${plan.chunks.size} recipe${if (plan.chunks.size == 1) "" else "s"} over ${entries.map { it.date }.distinct().size} days",
            entries.map { io.github.wellnoted.batchwise.core.state.Change.UpsertPlanEntry(it) })
    }
}
