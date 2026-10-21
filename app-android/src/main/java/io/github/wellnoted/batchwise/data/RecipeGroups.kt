package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.recipe.MealCategory
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups

/** Filing dishes under a [MealCategory] on this phone. The grouping and tagging rules are core's. */
object Categories {
    /**
     * Sets the category on recipes and every other version of the same dish, as
     * undoable batches. Null removes the tag, so the title guess applies again.
     * Returns the change ids, one per batch.
     */
    fun set(store: Store, recipeIds: Collection<String>, category: MealCategory?): List<Long> {
        val changes = MealCategory.changes(RecipeGroups.of(store.summaries()), recipeIds, category, store::recipe)
        val title = if (recipeIds.size == 1) store.recipe(recipeIds.first())?.title ?: recipeIds.first() else "${recipeIds.size} dishes"
        return changes.chunked(Matching.BATCH).mapNotNull { store.commit("Categorize $title as ${category?.label ?: "guessed"}", it) }
    }
}
