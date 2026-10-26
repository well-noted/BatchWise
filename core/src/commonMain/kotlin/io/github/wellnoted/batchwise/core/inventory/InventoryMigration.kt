package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.state.Change

/**
 * Brings inventory saved by earlier versions up to date. Old items still load
 * as they are (every new field has a default); this fills in what they're
 * missing so shelf-life estimates and levels work for them too:
 *
 * - [InventoryItem.added]: when the item was first recorded, from the change
 *   history ([firstSeen]: item id → the date of its first change). Items with
 *   no history keep no date, so the inventory check asks about them instead.
 * - A counted item at zero is [StockLevel.OUT].
 *
 * The result is ordinary whole-item upserts, so it syncs and can be undone.
 * It's empty once everything is up to date, so running it again is harmless.
 */
object InventoryMigration {
    fun changes(items: List<InventoryItem>, firstSeen: (String) -> IsoDate?): List<Change> = items.mapNotNull { item ->
        var next = item
        if (next.added == null) firstSeen(item.id)?.let { next = next.copy(added = it) }
        if (next.quantity?.amount == 0.0 && next.level == StockLevel.IN_STOCK) next = next.copy(level = StockLevel.OUT)
        if (next == item) null else Change.UpsertInventoryItem(next)
    }
}
