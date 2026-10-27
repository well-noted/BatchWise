package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import kotlin.math.floor

/** Leftover containers: which one a planned meal is eaten from, and which are still free to plan. */
object Leftovers {
    /**
     * The container [personId] eats [entry] from: a leftover entry's own item,
     * or for a meal cooked ahead, their container of that recipe (their own
     * before anyone's, the fridge before the freezer, oldest first). Null for
     * a meal eaten fresh.
     */
    fun containerFor(entry: PlanEntry, personId: String, inventory: List<InventoryItem>): InventoryItem? = when (val src = entry.source) {
        is MealSource.Leftover -> inventory.firstOrNull { it.id == src.inventoryItemId }
        is MealSource.FromRecipe -> if (!entry.fromContainer) null else candidates(src.recipeId, personId, inventory).firstOrNull()
        else -> null
    }

    /** [personId]'s containers of [recipeId] in the order they're eaten from: their own first, the fridge before the freezer, oldest first. */
    internal fun candidates(recipeId: String, personId: String, inventory: List<InventoryItem>) =
        inventory.filter { it.recipeId == recipeId && (it.personId == personId || it.personId == null) && (it.quantity?.amount ?: 0.0) > 0 }
            .sortedWith(compareBy<InventoryItem>({ it.personId == null }, { it.location == StorageLocation.FREEZER }, { it.added ?: "" }, { it.id }))

    /**
     * What marking [entry] eaten by [personId] (or not, with [eaten] false)
     * does, as one batch: the mark, and a container out of the fridge or back
     * in. Eating the last container of a batch removes its item; unmarking
     * then only clears the mark (undo brings the container back).
     *
     * A recipe meal eaten before anyone cooked it through the app (logged
     * afterwards, or made on the spot) also counts as cooked on its own day,
     * so its ingredients come off the shopping list and it stays out of prep
     * and thawing. Unmarking leaves the cook date; undo reverts both.
     */
    fun eatenChanges(entry: PlanEntry, personId: String, eaten: Boolean, s: Snapshot): List<Change> {
        val mark = Change.SetEaten(entry.id, personId, entry.date, eaten)
        val made = listOfNotNull(mark, if (eaten && entry.source is MealSource.FromRecipe && entry.cookedOn == null) Change.SetCooked(listOf(entry.id), entry.date) else null)
        val was = s.data.eaten.any { it.entryId == entry.id && it.personId == personId }
        if (was == eaten) return made
        val item = containerFor(entry, personId, s.data.inventory)
            ?: if (!eaten) unmarkTarget(entry, personId, s.data.inventory) else null
        item ?: return made
        val servings = entry.attendees.firstOrNull { it.personId == personId }?.servings ?: 1.0
        val left = item.quantity?.amount ?: 0.0
        return made + when {
            !eaten -> Change.AdjustInventory(item.id, servings, item.name)
            left - servings <= 1e-9 -> Change.DeleteInventoryItem(item.id)
            else -> Change.AdjustInventory(item.id, -servings, item.name)
        }
    }

    // Unmarking after the item went to zero can still find an emptied (but kept) container.
    private fun unmarkTarget(entry: PlanEntry, personId: String, inventory: List<InventoryItem>): InventoryItem? {
        val recipeId = (entry.source as? MealSource.FromRecipe)?.recipeId ?: return null
        if (!entry.fromContainer) return null
        return inventory.firstOrNull { it.recipeId == recipeId && (it.personId == personId || it.personId == null) }
    }

    /** A container item with how many of its portions aren't spoken for yet. */
    data class Free(val item: InventoryItem, val portions: Int)

    /**
     * Leftover containers with portions nobody has planned yet: what's left
     * after meals cooked ahead and planned leftovers from [today] on that
     * haven't been eaten.
     */
    fun free(s: Snapshot, today: IsoDate): List<Free> {
        val items = s.data.inventory.filter { it.isLeftover && (it.quantity?.amount ?: 0.0) > 0 }
        if (items.isEmpty()) return emptyList()
        val left = items.associate { it.id to (it.quantity?.amount ?: 0.0) }.toMutableMap()
        val ate = s.data.eaten.map { it.entryId to it.personId }.toSet()
        for (e in s.data.plan.filter { it.date >= today }.sortedBy { it.date }) {
            for (a in e.attendees) {
                if ((e.id to a.personId) in ate) continue
                val target = when (val src = e.source) {
                    is MealSource.Leftover -> src.inventoryItemId
                    is MealSource.FromRecipe -> if (!e.fromContainer) null
                    else candidates(src.recipeId, a.personId, items).firstOrNull { (left[it.id] ?: 0.0) > 1e-9 }?.id
                    else -> null
                } ?: continue
                left[target] = (left[target] ?: 0.0) - a.servings
            }
        }
        return items.mapNotNull { item -> floor((left[item.id] ?: 0.0) + 1e-9).toInt().takeIf { it > 0 }?.let { Free(item, it) } }
    }
}
