package io.github.wellnoted.batchwise.core.shopping

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable
import kotlin.math.ceil

/**
 * Something the plan needs. Where a demand comes from (any date, past or
 * future, or a manual add) is the caller's business. The builder never
 * filters by date.
 */
data class Demand(
    val name: String,
    val foodId: String? = null,
    /** Null for unmeasured needs ("salt, to taste"). These are listed once for a pantry check. */
    val quantity: Quantity? = null,
    val sourceRef: String? = null,
)

data class Stock(val foodId: String, val grams: Double)

@Serializable
data class Store(val id: String, val name: String, val cartProviderId: String? = null) {
    companion object {
        /** A store id from its name, the same on every device: "H Mart" → "h-mart". */
        fun idFor(name: String) = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "store" }
    }
}

/** A specific product that satisfies a food at a store. Used for package rounding and carts. */
@Serializable
data class Product(
    val foodId: String,
    val storeId: String,
    val name: String,
    val packageQuantity: Quantity,
    /** The store's item id or SKU, e.g. the Walmart item id. */
    val sku: String? = null,
    val priceCents: Long? = null,
)

@Serializable
data class RoutingRules(
    val defaultStoreId: String,
    /** foodId → storeId, e.g. gochujang → H Mart. */
    val byFood: Map<String, String> = emptyMap(),
)

data class ListItem(
    /** Stable key for overrides and checkoff: the food id, or the normalised name when unmatched. */
    val key: String,
    val name: String,
    val foodId: String?,
    val storeId: String,
    val section: String,
    /** How much is still needed after inventory, in grams when the food converts. */
    val neededGrams: Double?,
    /** The need in a human unit. Uses the demand's unit when all demands agreed on one. */
    val needed: Quantity?,
    val product: Product? = null,
    val packages: Int? = null,
    val sources: List<String> = emptyList(),
    /** No quantity known. The user should check the pantry. */
    val pantryCheck: Boolean = false,
)

data class ShoppingList(
    val items: List<ListItem>,
    val coveredByInventory: List<String>,
    /** Staples kept on hand (routed or mapped to [HOME_STORE]), which are never bought. */
    val onHand: List<String> = emptyList(),
) {
    /** Items grouped by store, then by section, both in a stable order. */
    fun grouped(): Map<String, Map<String, List<ListItem>>> =
        items.groupBy { it.storeId }.toSortedMap().mapValues { (_, xs) ->
            xs.groupBy { it.section }.toSortedMap().mapValues { (_, ys) -> ys.sortedBy { it.name.lowercase() } }
        }
}

class ShoppingListBuilder(private val catalog: FoodCatalog) {

    fun build(
        demands: List<Demand>,
        rules: RoutingRules,
        inventory: List<Stock> = emptyList(),
        products: List<Product> = emptyList(),
        /** item key → storeId, from the user moving an item. */
        storeOverrides: Map<String, String> = emptyMap(),
        subtractInventory: Boolean = true,
    ): ShoppingList {
        val stock = if (subtractInventory) inventory.groupBy { it.foodId }.mapValues { (_, s) -> s.sumOf { it.grams } } else emptyMap()
        val covered = mutableListOf<String>()
        val onHand = mutableListOf<String>()
        val items = mutableListOf<ListItem>()
        val homeFoods = products.filter { it.storeId == HOME_STORE }.map { it.foodId }.toSet()

        demands.groupBy { it.foodId ?: "name:" + normalizeName(it.name) }.forEach { (key, group) ->
            val first = group.first()
            val food = first.foodId?.let(catalog::food)
            // A move by the user wins, then a routing rule, then an on-hand mapping, then the default store.
            val storeId = storeOverrides[key] ?: first.foodId?.let { rules.byFood[it] }
                ?: first.foodId?.takeIf { it in homeFoods }?.let { HOME_STORE } ?: rules.defaultStoreId
            val section = food?.storeSection ?: "Other"
            val name = food?.name ?: first.name
            if (storeId == HOME_STORE) {
                onHand += name
                return@forEach
            }
            val sources = group.mapNotNull { it.sourceRef }.distinct()
            val measured = group.mapNotNull { it.quantity }

            if (measured.isEmpty()) {
                items += ListItem(key, name, first.foodId, storeId, section, null, null, sources = sources, pantryCheck = true)
                return@forEach
            }

            val grams = food?.let { f -> measured.map { f.grams(it) } }
            if (food == null || grams == null || grams.any { it == null }) {
                // Can't convert to a common base: sum within each unit dimension when possible.
                val units = measured.map { it.unit }.toSet()
                val needed = if (units.size == 1) Quantity(measured.sumOf { it.amount }, units.first()) else null
                items += ListItem(key, name, first.foodId, storeId, section, null, needed, sources = sources, pantryCheck = needed == null)
                return@forEach
            }

            val total = grams.sumOf { it!! }
            val need = total - (stock[food.id] ?: 0.0)
            if (need <= 1e-6) {
                covered += name
                return@forEach
            }

            val unit = measured.map { it.unit }.toSet().singleOrNull()
            val needed = unit?.let { u -> food.amountIn(need, u)?.let { Quantity(it, u) } } ?: Quantity(need, MeasureUnit.G)

            val product = products.firstOrNull { it.foodId == food.id && it.storeId == storeId }
            val packages = product?.let { p ->
                food.grams(p.packageQuantity)?.takeIf { it > 0 }?.let { pkg -> ceil(need / pkg - 1e-9).toInt() }
                    ?: p.packageQuantity.takeIf { it.unit.dimension == Dimension.COUNT && unit == it.unit }
                        ?.let { pq -> ceil(needed.amount / pq.amount - 1e-9).toInt() }
            }
            items += ListItem(key, name, food.id, storeId, section, need, needed, product, packages, sources)
        }
        return ShoppingList(items, covered, onHand)
    }

    companion object {
        /**
         * A pseudo-store meaning "always have it, never buy it", for staples like
         * salt or oil. Route a food here, or map a product here, to keep it off lists.
         */
        const val HOME_STORE = "home"

        fun normalizeName(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")
    }
}
