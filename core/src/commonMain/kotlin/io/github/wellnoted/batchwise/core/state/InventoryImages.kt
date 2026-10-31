package io.github.wellnoted.batchwise.core.state

import io.github.wellnoted.batchwise.core.household.InventoryItem

/**
 * Keys of [HouseholdData.inventoryImages]: a photo belongs to one inventory item (`item:<id>`)
 * or to a food, so every container of it shows the same picture (`food:<id>`).
 */
object InventoryImages {
    fun ofItem(id: String) = "item:$id"
    fun ofFood(id: String) = "food:$id"

    /** The photo hash for [item]: its own, else its food's. Null when it has none. */
    fun hashFor(images: Map<String, String>, item: InventoryItem): String? =
        images[ofItem(item.id)] ?: item.foodId?.let { images[ofFood(it)] }

    /** Where [item]'s photo comes from, "item" or "food", or null without one. */
    fun scopeFor(images: Map<String, String>, item: InventoryItem): String? = when {
        ofItem(item.id) in images -> "item"
        item.foodId != null && ofFood(item.foodId!!) in images -> "food"
        else -> null
    }
}
