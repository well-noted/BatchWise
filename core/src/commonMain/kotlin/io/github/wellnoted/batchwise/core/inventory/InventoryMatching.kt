package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.matching.IngredientMatch
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.matching.MatchSource
import io.github.wellnoted.batchwise.core.state.Change

/**
 * Links inventory items to foods, the way recipe lines are linked. A shared
 * food id is what lets "Black beans" in the pantry, "1 can black beans,
 * drained" in a recipe and the black beans on the list be the same thing, so
 * this is what makes offsets, cooking and "what can I cook" find each other.
 */
object InventoryMatching {
    data class Result(
        /** Whole-item upserts for the items linked, to apply as one batch. */
        val changes: List<Change>,
        val linked: Int,
        /** Names that need a person or an agent to choose, once each, with candidates. Confirming one remembers it for recipes too. */
        val review: List<IngredientMatch>,
    )

    /**
     * Links items with no food: a remembered choice for the name, or a match
     * the matcher is sure of. Leftovers and items already linked are left
     * alone; ambiguous names come back in [Result.review].
     */
    fun link(items: List<InventoryItem>, matcher: IngredientMatcher): Result {
        val open = items.filter { it.foodId == null && !it.isLeftover }
        val byName = open.map { it.name }.distinctBy(IngredientMatcher::normalizeName)
            .associate { IngredientMatcher.normalizeName(it) to matcher.match(it) }
        val changes = mutableListOf<Change>()
        for (item in open) {
            val m = byName.getValue(IngredientMatcher.normalizeName(item.name))
            m.foodId?.let { changes += Change.UpsertInventoryItem(item.copy(foodId = it)) }
        }
        val review = byName.values.filter { it.foodId == null && it.source != MatchSource.NOT_FOOD }
        return Result(changes, changes.size, review)
    }

    /** [item] with its food filled in when the name has a remembered or confident match. */
    fun linked(item: InventoryItem, matcher: IngredientMatcher): InventoryItem =
        if (item.foodId != null || item.isLeftover) item else matcher.match(item.name).foodId?.let { item.copy(foodId = it) } ?: item
}
