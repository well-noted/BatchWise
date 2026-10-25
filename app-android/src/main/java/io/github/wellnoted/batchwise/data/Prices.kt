package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** A price someone saw on a receipt, price tag or shelf label, as the assistant read it. */
data class PriceSeen(
    val foodId: String,
    val storeId: String,
    /** The product as sold, e.g. "Mae Ploy Red Curry Paste 14 oz". */
    val name: String,
    val priceCents: Long,
    val packageQuantity: Quantity? = null,
    val sku: String? = null,
    val seen: String? = null,
    val source: String = "receipt",
)

/** One line waiting for the person to approve: the product it would save, and what it replaces. */
data class PriceLine(val foodName: String, val storeName: String, val product: Product, val previousCents: Long?)

/**
 * Prices from receipts, price tags and shelf labels, for stores without a
 * price API. The server's `recordPrices`: nothing is saved until a person
 * approves, and a price for a food already mapped at that store keeps that
 * product's package size and SKU when they aren't given.
 */
object Prices {
    /** How old a price is before the list calls it out. */
    const val STALE_DAYS = 60L

    /** Checks and prepares each line. Commits nothing. */
    fun prepare(store: Store, catalog: AppCatalog, seen: List<PriceSeen>, today: LocalDate = LocalDate.now()): List<PriceLine> {
        require(seen.isNotEmpty()) { "no prices given" }
        val household = store.household() ?: Household()
        val stores = Stores.all(household).associate { it.id to it.name }
        return seen.map { p ->
            val food = catalog.food(p.foodId) ?: throw IllegalArgumentException("no food ${p.foodId} (for '${p.name}'); search_foods or add_food first")
            require(p.storeId in stores) { "no store '${p.storeId}'; list_stores shows the household's stores, add_store adds one" }
            require(p.priceCents > 0) { "price for '${p.name}' must be positive" }
            p.seen?.let(::requireIsoDate)
            val existing = household.products.firstOrNull { it.foodId == food.id && it.storeId == p.storeId }
            PriceLine(
                food.name, stores.getValue(p.storeId),
                Product(
                    foodId = food.id, storeId = p.storeId,
                    name = p.name.trim().ifEmpty { existing?.name ?: food.name },
                    packageQuantity = p.packageQuantity ?: existing?.packageQuantity ?: Quantity(1.0, MeasureUnit.ITEM),
                    sku = p.sku ?: existing?.sku,
                    priceCents = p.priceCents,
                    priceSeen = p.seen ?: today.toString(),
                    priceSource = p.source,
                ),
                existing?.priceCents,
            )
        }
    }

    /** Saves the approved lines as one undoable change. */
    fun save(store: Store, lines: List<PriceLine>): Long? {
        if (lines.isEmpty()) return null
        val where = lines.map { it.storeName }.distinct().singleOrNull()?.let { " at $it" } ?: ""
        return store.commit("Update ${lines.size} price${if (lines.size == 1) "" else "s"}$where", lines.map { Change.UpsertProduct(it.product) })
    }

    /** True when the item's price was seen more than [STALE_DAYS] ago. Prices with no date (older mappings) aren't counted. */
    fun isStale(i: ListItem, today: LocalDate = LocalDate.now()): Boolean {
        val seen = i.product?.takeIf { it.priceCents != null }?.priceSeen ?: return false
        val date = runCatching { LocalDate.parse(seen) }.getOrNull() ?: return false
        return ChronoUnit.DAYS.between(date, today) > STALE_DAYS
    }
}
