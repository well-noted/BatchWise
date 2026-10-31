package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.recipe.IngredientSwap
import io.github.wellnoted.batchwise.core.recipe.SwapExclusions
import io.github.wellnoted.batchwise.core.recipe.SwapPlan
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Which recipes a swap looks at: all of them, a list of ids, or the ones a search finds. */
sealed interface SwapScope {
    data object All : SwapScope
    data class Ids(val ids: List<String>) : SwapScope
    data class Search(val query: String) : SwapScope
}

@Serializable
data class SwapFoodView(val id: String, val name: String)

@Serializable
data class SwapLineView(
    /** 1-based, as a person counts ingredient lines. */
    val line: Int,
    val was: String,
    val now: String,
    @SerialName("was_food") val wasFood: String? = null,
    @SerialName("now_food") val nowFood: String,
    val amount: String? = null,
)

@Serializable
data class SwapEditView(val where: String, val before: String, val after: String)

@Serializable
data class SwapRecipeView(
    @SerialName("recipe_id") val recipeId: String,
    val title: String,
    @SerialName("new_title") val newTitle: String? = null,
    val lines: List<SwapLineView>,
    @SerialName("text_edits") val textEdits: List<SwapEditView>,
)

@Serializable
data class SwapSkipView(
    @SerialName("recipe_id") val recipeId: String,
    val recipe: String,
    val line: Int? = null,
    val where: String? = null,
    val reason: String,
)

@Serializable
data class SwapReport(
    @SerialName("dry_run") val dryRun: Boolean,
    @SerialName("old_food") val oldFood: SwapFoodView,
    @SerialName("new_food") val newFood: SwapFoodView,
    @SerialName("recipes_changed") val recipesChanged: Int,
    @SerialName("lines_changed") val linesChanged: Int,
    val recipes: List<SwapRecipeView>,
    val skipped: List<SwapSkipView>,
    val note: String,
    val result: SubmitResult? = null,
)

/**
 * A food by id, or by name: an exact (case-insensitive) match among the household's foods and the search results.
 * A name that isn't exact lists what it might have meant, so the caller picks an id and nothing is guessed.
 */
fun BatchWiseService.resolveFoodRef(ref: String, what: String): Food {
    val text = ref.trim()
    require(text.isNotEmpty()) { "$what is empty" }
    catalog().food(text)?.let { return it }
    val own = snapshot.library.foods.filter { f -> f.name.equals(text, true) || f.aliases.any { it.equals(text, true) } }
    if (own.size == 1) return own.single()
    val found = (own.map { it.id to it.name } + searchFoods(text, 8).map { it.foodId to it.name }).distinct()
    val exact = found.filter { it.second.equals(text, true) }
    if (exact.size == 1) return catalog().food(exact.single().first) ?: throw IllegalArgumentException("$what '$text' has no food")
    val list = found.take(6).joinToString("; ") { "${it.first} (${it.second})" }
    throw IllegalArgumentException(
        when {
            exact.size > 1 -> "$what '$text' means more than one food: $list. Pass the food id."
            found.isEmpty() -> "no food called '$text' ($what). Find its id with search_foods, or add it with add_food."
            else -> "$what '$text' isn't an exact food name. Did you mean: $list? Pass the food id."
        },
    )
}

private fun trimAmount(q: Double) = if (q == kotlin.math.floor(q)) q.toLong().toString() else q.toString()

/**
 * Replaces [oldRef] with [newRef] in the recipes of [scope], see [IngredientSwap]. A dry run (the default) only reports;
 * otherwise every recipe change goes in as ONE submit, so a household that reviews assistants' changes sees one proposal.
 */
suspend fun BatchWiseService.swapIngredient(
    p: Principal,
    oldRef: String,
    newRef: String,
    scope: SwapScope,
    exclude: SwapExclusions,
    newName: String?,
    renameText: Boolean,
    dryRun: Boolean,
): SwapReport {
    val old = resolveFoodRef(oldRef, "old_food")
    val new = resolveFoodRef(newRef, "new_food")
    require(old.id != new.id) { "old_food and new_food are the same food (${old.name})" }
    val all = snapshot.library.recipes
    val recipes = when (scope) {
        SwapScope.All -> all
        is SwapScope.Ids -> {
            require(scope.ids.isNotEmpty()) { "recipe_ids is empty" }
            val byId = all.associateBy { it.id }
            val missing = scope.ids.filter { it !in byId }
            require(missing.isEmpty()) { "no such recipe: ${missing.joinToString()}. Nothing was changed." }
            scope.ids.distinct().map { byId.getValue(it) }
        }
        is SwapScope.Search -> searchRecipes(scope.query, null, Int.MAX_VALUE)
    }
    val plan = IngredientSwap.plan(recipes, old, new, exclude, newName, renameText, reportUnused = scope is SwapScope.Ids)
    val view = report(plan, old, new, dryRun)
    if (dryRun || plan.swaps.isEmpty()) {
        return view.copy(
            note = when {
                plan.swaps.isEmpty() -> "Nothing to change."
                else -> "Dry run: nothing was saved. Show this to the user, then call again with dry_run=false to apply it as one change."
            },
        )
    }
    val what = if (plan.recipesChanged == 1) "'${plan.swaps.single().recipe.title}'" else "${plan.recipesChanged} recipes"
    val result = submit(p, "Swap ${old.name} for ${new.name} in $what", plan.swaps.map { Change.UpsertRecipe(it.recipe) })
    return view.copy(
        result = result,
        note = if (result.status == "proposed") "Waiting for a person to approve it in the app: it is one change set for all ${plan.recipesChanged} recipes."
        else "Applied to ${plan.recipesChanged} recipes.",
    )
}

private fun report(plan: SwapPlan, old: Food, new: Food, dryRun: Boolean) = SwapReport(
    dryRun = dryRun,
    oldFood = SwapFoodView(old.id, old.name), newFood = SwapFoodView(new.id, new.name),
    recipesChanged = plan.recipesChanged, linesChanged = plan.linesChanged,
    recipes = plan.swaps.map { s ->
        SwapRecipeView(
            s.original.id, s.original.title, s.recipe.title.takeIf { it != s.original.title },
            s.lines.map { l ->
                SwapLineView(
                    l.index + 1, l.oldName, l.newName, l.oldFoodId, l.newFoodId,
                    l.quantity?.let { q -> trimAmount(q) + (l.unit?.let { " $it" } ?: "") },
                )
            },
            s.edits.map { e -> SwapEditView(e.stepIndex?.let { "step ${it + 1}" } ?: "title", e.before, e.after) },
        )
    },
    skipped = plan.skipped.map { SwapSkipView(it.recipeId, it.recipeTitle, it.lineIndex?.plus(1), it.where, it.reason) },
    note = "",
)
