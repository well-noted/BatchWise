package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageArea
import io.github.wellnoted.batchwise.core.household.StorageAreas
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable

/** Something just bought (or scanned, or given), on its way into the inventory. */
@Serializable
data class Purchase(
    val name: String,
    val foodId: String? = null,
    /** How many: 2 CAN, 1 ITEM. Defaults to one item. */
    val quantity: Quantity? = null,
    /** One unit's size, e.g. 15 OZ per can. */
    val unitSize: Quantity? = null,
    /** Where it goes; null picks the usual place for its kind of food. */
    val location: StorageLocation? = null,
    /** The storage area it goes in (an id), whose type is [location]. Null: the default area of the location. */
    val areaId: String? = null,
    /** A use-by printed on the pack, if someone read it out. Never asked for. */
    val expires: IsoDate? = null,
    val barcode: String? = null,
    val note: String? = null,
)

/** Putting purchases away: into an item that's already there, or as new items dated today. */
object Purchases {
    /**
     * Kinds that keep this long where they're put can share one item: a new
     * can joins the cans. Fresher things get their own item, so the old
     * milk's date doesn't stick to the new carton.
     */
    const val MERGE_KEEP_DAYS = 60

    /**
     * Changes that put [purchases] away on [on]. A purchase joins an existing
     * item with the same barcode, or the same food (or name) counted the same
     * way in the same place, when it keeps for [MERGE_KEEP_DAYS] there or the
     * item was added today. Joining brings an out or low item back. Everything
     * else becomes a new item, stamped [on], in the usual place for its kind.
     */
    fun changes(
        purchases: List<Purchase>,
        inventory: List<InventoryItem>,
        catalog: FoodCatalog,
        on: IsoDate,
        newId: () -> String,
        matches: Map<String, String> = emptyMap(),
        areas: List<StorageArea> = StorageAreas.DEFAULTS,
    ): List<Change> {
        requireIsoDate(on)
        val changes = mutableListOf<Change>()
        val added = mutableListOf<InventoryItem>()
        for (p in purchases) {
            require(p.name.isNotBlank()) { "every purchase needs a name" }
            p.expires?.let(::requireIsoDate)
            val foodId = p.foodId ?: matches[IngredientMatcher.normalizeName(p.name)]?.takeIf { it != IngredientMatcher.NOT_FOOD }
            val food = foodId?.let(catalog::food)
            val quantity = p.quantity?.takeIf { it.amount > 0 } ?: Quantity(1.0, MeasureUnit.ITEM)
            val draft = InventoryItem(
                id = "", name = p.name.trim(), foodId = foodId, quantity = quantity, unitSize = p.unitSize,
                expires = p.expires, added = on, barcode = p.barcode, note = p.note,
            )
            val location = p.location ?: ShelfLife.defaultLocation(draft, food)
            val kind = ShelfLife.categoryFor(draft, food)
            val keeps = kind.keeps || (ShelfLife.keepDays(kind, food, null).at(location) ?: 0) >= MERGE_KEEP_DAYS
            val same = (inventory + added).firstOrNull { item ->
                !item.isLeftover && item.process == null && item.location == location && item.quantity?.unit == quantity.unit &&
                    (p.areaId == null || StorageAreas.areaOf(areas, item).id == p.areaId) &&
                    (p.barcode != null && item.barcode == p.barcode ||
                        p.barcode == null && (foodId != null && InventoryStock.foodIdOf(item, matches) == foodId ||
                            foodId == null && InventoryStock.nameKey(item.name) == InventoryStock.nameKey(p.name))) &&
                    (keeps || item.added == on) && p.expires == null
            }
            if (same != null) {
                changes += Change.AdjustInventory(same.id, quantity.amount, same.name)
                // A low or opened one is still there; the new units are what made it plenty again.
                if (same.level == StockLevel.LOW) changes += Change.SetInventoryLevel(same.id, StockLevel.OPENED, on, same.name)
                continue
            }
            val restock = inventory.any { it.restock && (foodId != null && InventoryStock.foodIdOf(it, matches) == foodId || InventoryStock.nameKey(it.name) == InventoryStock.nameKey(p.name)) }
            val item = draft.copy(id = newId(), location = location, areaId = p.areaId, restock = restock)
            added += item
            changes += Change.UpsertInventoryItem(item)
        }
        return changes
    }

    /**
     * A shopping-list line, bought: [packages] of its product (each one unit
     * of the product's size), or what the list needed.
     */
    fun fromListItem(item: ListItem, packages: Int? = item.packages): Purchase {
        val product = item.product
        return when {
            product != null && packages != null && packages > 0 ->
                Purchase(item.name, item.foodId, Quantity(packages.toDouble(), MeasureUnit.ITEM), unitSize = product.packageQuantity)
            item.needed != null && item.needed.unit.dimension == Dimension.COUNT -> Purchase(item.name, item.foodId, item.needed)
            item.needed != null -> Purchase(item.name, item.foodId, Quantity(1.0, MeasureUnit.ITEM), unitSize = item.needed)
            else -> Purchase(item.name, item.foodId)
        }
    }
}
