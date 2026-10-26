package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.recipe.RecipeGroup
import io.github.wellnoted.batchwise.core.recipe.RecipeGroups

/**
 * The browse list and its dishes ([RecipeGroups.of]), worked out once per
 * change to the recipe table rather than by every screen that shows them.
 * Grouping 4,000 recipes takes most of a second on a slow phone.
 */
class RecipeIndex(val summaries: List<RecipeSummary>) {
    val groups: List<RecipeGroup<RecipeSummary>> by lazy { RecipeGroups.of(summaries) }

    private val groupById by lazy { groups.flatMap { g -> g.members.map { it.id to g } }.toMap() }

    /** The dish a recipe belongs to, as [RecipeGroups.groupOf] finds it. */
    fun groupOf(id: String): RecipeGroup<RecipeSummary>? = groupById[id]
}
