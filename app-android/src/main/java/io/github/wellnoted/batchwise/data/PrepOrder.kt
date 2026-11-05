package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.cooking.PlanOrder
import io.github.wellnoted.batchwise.core.state.Change

/**
 * The order the cook chose for a prep session's steps, kept on this phone (it is a way of working, not household data)
 * so the Prep Session screen and Cooking Mode follow the same plan. Cleared with "Suggested order".
 */
object PrepOrder {
    private fun key(recipeIds: List<String>, from: String) = "prep_order/" + recipeIds.sorted().joinToString(",") + "/" + from

    fun load(store: Store, recipeIds: List<String>, from: String): List<String> =
        store.meta(key(recipeIds, from))?.split('|')?.filter { it.isNotBlank() }.orEmpty()

    fun save(store: Store, recipeIds: List<String>, from: String, order: List<String>) =
        store.setMeta(key(recipeIds, from), order.joinToString("|"))

    fun clear(store: Store, recipeIds: List<String>, from: String) = store.setMeta(key(recipeIds, from), "")

    /** Moves one step in the shown order, and keeps the result. Returns the new full order. */
    fun move(store: Store, recipeIds: List<String>, from: String, shown: List<String>, fromIndex: Int, toIndex: Int): List<String> =
        PlanOrder.move(shown, fromIndex, toIndex).also { save(store, recipeIds, from, it) }

    /** The household's oven and burner count, as a change that syncs. */
    fun setKitchen(store: Store, ovens: Int, burners: Int): Long? {
        val change = Change.SetKitchenEquipment(ovens, burners)
        return store.commit(change.describe(), listOf(change))
    }
}
