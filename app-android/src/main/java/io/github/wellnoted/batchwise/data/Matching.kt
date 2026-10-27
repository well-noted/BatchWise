package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.matching.MatchSource
import io.github.wellnoted.batchwise.core.matching.RecipeMatching
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable

@Serializable
data class MatchSummary(
    val distinctNames: Int,
    val automatic: Int,
    val remembered: Int,
    val needsReview: Int,
    val noCandidates: Int,
    val recipesChanged: Int,
    val linesMatched: Int,
    val unitProblemNames: Int,
    val portionable: Int,
    val recipes: Int,
    val millis: Long,
)

/**
 * Ingredient matching over the whole library. Matches names, not lines:
 * about 350 distinct names cover 47K lines, so each name is looked up once and
 * then every recipe is matched from memory in one fast pass.
 */
class Matching(private val store: Store, private val catalog: AppCatalog) {

    fun matcher(extra: Map<String, String> = emptyMap()) = IngredientMatcher(catalog, store.confirmedMatches() + extra)

    /**
     * 1. Collect the distinct unmatched names. 2. Match each once; automatic
     * picks go into an in-memory map, never into `ingredient_match` (that's for
     * people's confirmations). 3. Apply to every recipe and save the changed
     * ones as [Change.UpsertRecipe] batches. 4. Refresh the review queue.
     */
    fun runFullPass(progress: (done: Int, total: Int) -> Unit = { _, _ -> }): MatchSummary {
        val started = System.currentTimeMillis()
        val occurrences = linkedMapOf<String, Int>()
        val display = hashMapOf<String, String>()
        store.forEachRecipe { r ->
            r.ingredients.filter { it.foodId == null }.forEach {
                val key = IngredientMatcher.normalizeName(it.name)
                occurrences[key] = (occurrences[key] ?: 0) + 1
                display.getOrPut(key) { it.name.trim() }
            }
        }

        val base = matcher()
        val results = HashMap<String, io.github.wellnoted.batchwise.core.matching.IngredientMatch>()
        val autoPicks = hashMapOf<String, String>()
        val review = mutableListOf<ReviewItem>()
        var remembered = 0
        var noCandidates = 0
        occurrences.keys.forEachIndexed { i, key ->
            val m = base.match(display.getValue(key)).also { results[key] = it }
            when (m.source) {
                MatchSource.AUTOMATIC -> autoPicks[key] = m.foodId!!
                MatchSource.REMEMBERED -> remembered++
                MatchSource.NOT_FOOD -> Unit
                MatchSource.NEEDS_REVIEW, MatchSource.NO_CANDIDATES -> {
                    if (m.source == MatchSource.NO_CANDIDATES) noCandidates++
                    review += ReviewItem(key, display.getValue(key), occurrences.getValue(key), m.source.name, Store.candidates(m.candidates), false)
                }
            }
            progress(i + 1, occurrences.size * 2)
        }

        val pending = mutableListOf<Change>()
        var recipesChanged = 0
        var lines = 0
        var portionable = 0
        var recipes = 0
        val unitCounts = linkedMapOf<Pair<String, String>, Int>()
        val ids = store.summaries().map { it.id }
        ids.forEachIndexed { i, id ->
            val r = store.recipe(id) ?: return@forEachIndexed
            recipes++
            val result = if (r.ingredients.any { it.foodId == null }) RecipeMatching.apply(r, catalog) { name ->
                // Each distinct name was matched once above; recipes stream through without holding the library in memory.
                results.getValue(IngredientMatcher.normalizeName(name))
            } else null
            val after = result?.recipe ?: r
            if (result != null && result.matched > 0) {
                recipesChanged++
                lines += result.matched
                pending += Change.UpsertRecipe(after)
                if (pending.size >= BATCH) {
                    store.commit("Match ingredients automatically", pending.toList()); pending.clear()
                }
            }
            unitProblemsOf(after).forEach { unitCounts[it] = (unitCounts[it] ?: 0) + 1 }
            if (isPortionable(after)) portionable++
            if (i % 50 == 0) progress(occurrences.size + i * occurrences.size / ids.size.coerceAtLeast(1), occurrences.size * 2)
        }
        if (pending.isNotEmpty()) store.commit("Match ingredients automatically", pending.toList())
        store.replaceReview(review, unitCounts.map { (k, n) -> UnitProblem(k.first, k.second, n) })

        return MatchSummary(
            distinctNames = occurrences.size, automatic = autoPicks.size, remembered = remembered,
            needsReview = review.size - noCandidates, noCandidates = noCandidates,
            recipesChanged = recipesChanged, linesMatched = lines,
            unitProblemNames = unitCounts.keys.map { it.first }.distinct().size,
            portionable = portionable, recipes = recipes, millis = System.currentTimeMillis() - started,
        )
    }

    /**
     * Matches the unlinked lines of [recipes] that aren't saved yet, the way
     * [runFullPass] does, without going through the library. Returns the
     * recipes with what was matched, and the names a person has to decide,
     * for [addToReview] once they're saved.
     */
    fun matchNew(recipes: List<Recipe>): Pair<List<Recipe>, List<ReviewItem>> {
        if (recipes.none { r -> r.ingredients.any { it.foodId == null } }) return recipes to emptyList()
        val results = RecipeMatching.applyAll(recipes, matcher(), catalog)
        val review = linkedMapOf<String, ReviewItem>()
        results.forEach { res ->
            res.review.forEach { m ->
                val key = IngredientMatcher.normalizeName(m.name)
                val prev = review[key]
                review[key] = prev?.copy(occurrences = prev.occurrences + 1)
                    ?: ReviewItem(key, m.name.trim(), 1, m.source.name, Store.candidates(m.candidates), false)
            }
        }
        return results.map { it.recipe } to review.values.toList()
    }

    /** Adds [items] to the review queue, counting names already in it once more. Unit problems stay. */
    fun addToReview(items: List<ReviewItem>) {
        if (items.isEmpty()) return
        val queue = store.reviewQueue().associateByTo(LinkedHashMap()) { it.name }
        items.forEach { i -> queue[i.name] = queue[i.name]?.let { it.copy(occurrences = it.occurrences + i.occurrences) } ?: i }
        store.replaceReview(queue.values.toList(), store.unitProblems())
    }

    /**
     * Confirms what a name means: saved to `ingredient_match` and applied to
     * every line with that name that has no food yet, as one logged change.
     */
    fun confirm(name: String, foodId: String): Long? {
        val food = catalog.food(foodId) ?: error("unknown food $foodId")
        val id = store.commit("Match '${name.trim()}' → ${food.name}", listOf(Change.RememberMatch(name, food.id, food.name, food.defaultRole)))
        refreshUnitProblems(name)
        return id
    }

    /**
     * Says a name isn't food (foil, "garnish of choice"): remembered as
     * [IngredientMatcher.NOT_FOOD], so it leaves the review queue for good and syncs.
     */
    fun markNotFood(names: List<String>): Long? {
        val clean = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        require(clean.isNotEmpty()) { "no names given" }
        return store.commit(
            if (clean.size == 1) "'${clean[0]}' isn't food" else "${clean.size} names aren't food",
            clean.map { Change.SetMatchMemory(it, IngredientMatcher.NOT_FOOD) },
        )
    }

    /** Confirms many names as one logged change, e.g. from the assistant. */
    fun confirmAll(pairs: List<Pair<String, String>>): Long? {
        val changes = pairs.map { (name, foodId) ->
            val food = catalog.food(foodId) ?: error("unknown food $foodId")
            Change.RememberMatch(name, food.id, food.name, food.defaultRole)
        }
        val id = store.commit(if (pairs.size == 1) "Match '${pairs[0].first.trim()}'" else "Match ${pairs.size} ingredient names", changes)
        pairs.forEach { refreshUnitProblems(it.first) }
        return id
    }

    /** An ingredient name that's already matched, with what it's matched to and how often. */
    data class MatchedName(val name: String, val displayName: String, val foodId: String, val foodName: String, val lines: Int)

    /** Every matched ingredient name, most-used first, for fixing wrong matches. */
    fun matchedNames(): List<MatchedName> {
        val seen = HashMap<Pair<String, String>, Pair<String, Int>>()
        store.forEachRecipe { r ->
            r.ingredients.forEach { ing ->
                val f = ing.foodId ?: return@forEach
                val key = IngredientMatcher.normalizeName(ing.name) to f
                val prev = seen[key]
                seen[key] = (prev?.first ?: ing.name.trim()) to ((prev?.second ?: 0) + 1)
            }
        }
        return seen.map { (k, v) -> MatchedName(k.first, v.first, k.second, catalog.food(k.second)?.name ?: k.second, v.second) }
            .sortedByDescending { it.lines }
    }

    /**
     * Points an ingredient name at a different food in every recipe, including
     * lines already matched (e.g. "Water" auto-matched to water spinach), and
     * remembers it for future imports. Saved as undoable [Change.UpsertRecipe]
     * batches plus the match memory.
     *
     * TODO(core): RememberMatch only fills unmatched lines. A core "Rematch"
     * change would make this one atomic, syncable step.
     */
    fun rematch(name: String, foodId: String): Int {
        val food = catalog.food(foodId) ?: error("unknown food $foodId")
        val key = IngredientMatcher.normalizeName(name)
        val changed = mutableListOf<Change>()
        store.forEachRecipeMentioning(key) { r ->
            var touched = false
            val ingredients = r.ingredients.map { ing ->
                if (IngredientMatcher.normalizeName(ing.name) == key && ing.foodId != food.id) {
                    touched = true
                    ing.copy(foodId = food.id, role = food.defaultRole)
                } else ing
            }
            if (touched) changed += Change.UpsertRecipe(r.copy(ingredients = ingredients))
        }
        val label = "Rematch '${name.trim()}' → ${food.name}"
        store.commit(label, listOf(Change.SetMatchMemory(name, food.id)))
        changed.chunked(BATCH).forEach { store.commit(label, it) }
        refreshUnitProblems(name)
        return changed.size
    }

    /** Recounts unit problems for one name after it was matched. */
    private fun refreshUnitProblems(name: String) {
        val key = IngredientMatcher.normalizeName(name)
        val counts = linkedMapOf<Pair<String, String>, Int>()
        store.forEachRecipeMentioning(key) { r ->
            unitProblemsOf(r).filter { IngredientMatcher.normalizeName(it.first) == key }.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        store.putUnitProblems(counts.map { (k, n) -> UnitProblem(k.first, k.second, n) })
    }

    /** Matched lines whose unit the food can't convert, as (name, unit). Those lines contribute nothing. */
    private fun unitProblemsOf(r: Recipe): List<Pair<String, String>> = r.ingredients.mapNotNull { ing ->
        val food = ing.foodId?.let(catalog::food) ?: return@mapNotNull null
        if (ing.quantity != null && ing.unit != null && food.grams(Quantity(ing.quantity!!, ing.unit!!)) == null) ing.name.trim() to ing.unit!!.symbol else null
    }.distinct()

    /** Linked ingredients or the recipe's stated nutrition give it calories to size portions from. */
    fun isPortionable(r: Recipe): Boolean = io.github.wellnoted.batchwise.core.scaling.PortionSolver.chooseBasis(ResolvedRecipe.resolve(r, catalog)) != null

    companion object {
        /** Recipes per logged batch. Keeps each change_log row well under Android's 2 MB cursor window. */
        const val BATCH = 25
    }
}
