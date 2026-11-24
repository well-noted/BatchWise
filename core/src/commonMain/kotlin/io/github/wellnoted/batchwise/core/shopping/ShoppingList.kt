package io.github.wellnoted.batchwise.core.shopping

import io.github.wellnoted.batchwise.core.cart.PackageCount
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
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
    /**
     * Asked for directly (an [ExtraItem]) rather than worked out from a
     * recipe: inventory doesn't cancel it, and with no quantity it means
     * "buy some", not "check the pantry".
     */
    val explicit: Boolean = false,
    /** Where to buy it, when the request says (ahead of routing rules). */
    val storeId: String? = null,
    /** Aisle, for items with no food to take it from. */
    val section: String? = null,
    val note: String? = null,
    /** The day it's eaten, when it's for a planned meal. Food at home that goes off before then doesn't count toward it. */
    val date: String? = null,
)

/**
 * Something to buy that no recipe asks for: decaf coffee, toilet paper,
 * birthday candles. Synced like the rest of the household's data.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ExtraItem(
    val id: String,
    val name: String,
    /** A household or USDA food, so it merges with recipe needs and gets the food's products and routing. */
    val foodId: String? = null,
    val quantity: Quantity? = null,
    /** Where to buy it; null follows the food's routing, then the default store. */
    val storeId: String? = null,
    /** Aisle when there's no food to take it from, e.g. "Household". */
    val section: String? = null,
    val note: String? = null,
    /** Stays on the list after it's bought, for regulars like weekly coffee. */
    val keep: Boolean = false,
    /** Only on lists whose dates include this day. Null puts it on every list until it's bought. */
    val forDate: String? = null,
    val addedBy: String? = null,
    /**
     * The trip whose list this is on (a traveller's own hand-added item), or null for the household's list.
     * A trip's list and the household's never share items. Left out of the JSON while null, so older apps see no change.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val tripId: String? = null,
) {
    /** Whether a list for [from]..[to] (ISO dates) includes it. */
    fun appliesTo(from: String, to: String) = forDate == null || forDate in from..to

    /** Whether it's on the list of [scope]: the household's at home, or the one trip's. */
    fun isOn(scope: io.github.wellnoted.batchwise.core.household.PlanScope) = tripId == scope.tripId

    fun toDemand() = Demand(name, foodId, quantity, "extra:$id", explicit = true, storeId = storeId, section = section, note = note)
}

/** Some of a food at home. [io.github.wellnoted.batchwise.core.inventory.InventoryStock.of] makes these from inventory items. */
data class Stock(
    val foodId: String,
    /** Grams that count toward recipe needs. */
    val grams: Double,
    /** Its use-by date (ISO): it doesn't count toward meals after this day. Null keeps. */
    val useBy: String? = null,
    /** Units that can't be weighed (2 cans of a food with no can weight). They offset needs in the same unit. */
    val counted: Quantity? = null,
    /** Some is there but nobody knows how much, like an opened jar: a small need becomes a check at home. */
    val partial: Boolean = false,
    /** The most a [partial] pack can hold, in grams, when its size is known. */
    val partialGrams: Double? = null,
    /** What the list says about it, e.g. "1 opened at home". */
    val note: String? = null,
)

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
    /** When [priceCents] was seen (yyyy-MM-dd), e.g. the receipt's date. */
    val priceSeen: String? = null,
    /** Where it came from: "receipt", "price tag", "shelf", "api" or "manual". */
    val priceSource: String? = null,
    /** The retailer's picture of this product (an https link), kept as a reference; the picture itself is cached on the server. */
    val imageUrl: String? = null,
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
    /** Notes from items added by hand, e.g. "the big pack". */
    val notes: List<String> = emptyList(),
    /** What's at home that didn't cover it: "1 opened at home", "running low at home", or some that goes off first. */
    val atHome: List<String> = emptyList(),
    /** Why [packages] couldn't be worked out for a mapped product (carts then send 1 and flag the line). */
    val packagesUncertain: String? = null,
)

data class ShoppingList(
    val items: List<ListItem>,
    val coveredByInventory: List<String>,
    /** Staples kept on hand (routed or mapped to [HOME_STORE]), which are never bought. */
    val onHand: List<String> = emptyList(),
    /** Canned bean lines a home-cooked batch covers, so they aren't bought ([io.github.wellnoted.batchwise.core.inventory.HomemadeBeans]). */
    val homeCooked: List<io.github.wellnoted.batchwise.core.inventory.HomemadeBeans.Line> = emptyList(),
) {
    /** Items grouped by store, then by section, both in a stable order. */
    fun grouped(): Map<String, Map<String, List<ListItem>>> =
        items.groupBy { it.storeId }.sortedByKey().mapValues { (_, xs) ->
            xs.groupBy { it.section }.sortedByKey().mapValues { (_, ys) -> ys.sortedBy { it.name.lowercase() } }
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
        val stock = if (subtractInventory) inventory.groupBy { it.foodId } else emptyMap()
        val covered = mutableListOf<String>()
        val onHand = mutableListOf<String>()
        val items = mutableListOf<ListItem>()
        val homeFoods = products.filter { it.storeId == HOME_STORE }.map { it.foodId }.toSet()

        demands.groupBy { it.foodId ?: "name:" + normalizeName(it.name) }.forEach { (key, group) ->
            val first = group.first()
            val food = first.foodId?.let(catalog::food)
            // A move by the user wins, then a store asked for when adding by hand, then a routing rule,
            // then an on-hand mapping, then the default store.
            val storeId = storeOverrides[key] ?: group.firstNotNullOfOrNull { it.storeId } ?: first.foodId?.let { rules.byFood[it] }
                ?: first.foodId?.takeIf { it in homeFoods }?.let { HOME_STORE } ?: rules.defaultStoreId
            val section = food?.storeSection ?: group.firstNotNullOfOrNull { it.section } ?: "Other"
            val notes = group.mapNotNull { it.note?.trim()?.takeIf(String::isNotEmpty) }.distinct()
            val explicitOnly = group.any { it.explicit } && group.none { !it.explicit && it.quantity != null }
            val name = food?.name ?: first.name
            if (storeId == HOME_STORE) {
                onHand += name
                return@forEach
            }
            val sources = group.mapNotNull { it.sourceRef }.distinct()
            val measured = group.mapNotNull { it.quantity }
            val stocks = first.foodId?.let { stock[it] }.orEmpty()
            val stockNotes = stocks.mapNotNull { it.note }.distinct()

            if (measured.isEmpty()) {
                // "Salt, to taste": anything at home covers it, unless it's running low.
                if (!group.any { it.explicit } && stocks.any { it.grams > 0 || it.counted != null || it.partial }) {
                    covered += name
                    return@forEach
                }
                items += ListItem(key, name, first.foodId, storeId, section, null, null, sources = sources, pantryCheck = !group.any { it.explicit }, notes = notes, atHome = stockNotes)
                return@forEach
            }

            val grams = food?.let { f -> measured.map { f.grams(it) } }
            if (food == null || grams == null || grams.any { it == null }) {
                // Can't convert to a common base: sum within each unit dimension when possible.
                val unit = measured.map { it.unit }.toSet().singleOrNull()
                if (unit == null) {
                    items += ListItem(key, name, first.foodId, storeId, section, null, null, sources = sources, pantryCheck = !explicitOnly, notes = notes, atHome = stockNotes)
                    return@forEach
                }
                // What's at home in the same unit (or by weight, for weights) offsets what recipes need.
                val recipeAmount = group.filter { !it.explicit }.mapNotNull { it.quantity?.amount }.sum()
                val explicitAmount = group.filter { it.explicit }.mapNotNull { it.quantity?.amount }.sum()
                val atHome = stocks.sumOf { st ->
                    when {
                        st.counted?.unit == unit -> st.counted!!.amount
                        unit.dimension == Dimension.MASS -> st.grams / unit.toBase
                        else -> 0.0
                    }
                }
                val left = (recipeAmount - atHome).coerceAtLeast(0.0) + explicitAmount
                if (left <= 1e-9) {
                    covered += name
                    return@forEach
                }
                val product = first.foodId?.let { fid -> products.firstOrNull { it.foodId == fid && it.storeId == storeId } }
                val count = product?.let { PackageCount.of(Quantity(left, unit), it.packageQuantity, food) }
                items += ListItem(key, name, first.foodId, storeId, section, null, Quantity(left, unit), product, count?.packages, sources, notes = notes, atHome = stockNotes, packagesUncertain = count?.uncertain)
                return@forEach
            }

            // Inventory offsets what recipes need, never what was asked for by hand, and only food that keeps until the meal.
            val measuredDemands = group.filter { it.quantity != null }
            val recipeNeeds = measuredDemands.indices.filter { !measuredDemands[it].explicit }.map { measuredDemands[it].date to grams[it]!! }
            val explicitGrams = measuredDemands.indices.filter { measuredDemands[it].explicit }.sumOf { grams[it]!! }
            val use = allocate(recipeNeeds, stocks)
            val need = use.unmet + explicitGrams
            if (need <= 1e-6) {
                covered += name
                return@forEach
            }
            // An opened jar or uncounted stock may well be enough for a small need: check at home before buying.
            val firstMeal = recipeNeeds.mapNotNull { it.first }.minOrNull()
            val maybe = stocks.filter { (it.partial || it.counted != null) && (it.useBy == null || firstMeal == null || it.useBy >= firstMeal) }
            val capacity = if (maybe.any { it.partialGrams == null }) null else maybe.sumOf { it.partialGrams!! }
            val check = explicitGrams <= 1e-6 && maybe.isNotEmpty() && (capacity == null || use.unmet <= capacity + 1e-6)
            val atHome = (stockNotes + listOfNotNull(use.goesOffFirst?.let { "some at home goes off first (use by $it)" })).distinct()

            val unit = measured.map { it.unit }.toSet().singleOrNull()
            val needed = unit?.let { u -> food.amountIn(need, u)?.let { Quantity(it, u) } } ?: Quantity(need, MeasureUnit.G)

            val product = products.firstOrNull { it.foodId == food.id && it.storeId == storeId }
            val count = product?.let { p ->
                PackageCount.of(needed, p.packageQuantity, food).takeIf { it.packages != null }
                    ?: PackageCount.of(Quantity(need, MeasureUnit.G), p.packageQuantity, food)
            }
            items += ListItem(key, name, food.id, storeId, section, need, needed, product, count?.packages, sources, pantryCheck = check, notes = notes, atHome = atHome, packagesUncertain = count?.uncertain)
        }
        return ShoppingList(items, covered, onHand)
    }

    private class Allocation(val unmet: Double, val goesOffFirst: String?)

    /**
     * Puts stock toward recipe needs, earliest meal first, each from what goes
     * off soonest that still keeps until that meal. Returns the grams nothing
     * covered, and the use-by of stock that was skipped for going off first.
     */
    private fun allocate(needs: List<Pair<String?, Double>>, stocks: List<Stock>): Allocation {
        val left = stocks.filter { it.grams > 0 }.sortedBy { it.useBy ?: "9999-12-31" }
        val remaining = left.map { it.grams }.toDoubleArray()
        var unmet = 0.0
        var tooOld: String? = null
        for ((date, grams) in needs.sortedBy { it.first ?: "" }) {
            var want = grams
            for (i in left.indices) {
                if (want <= 1e-9) break
                if (remaining[i] <= 1e-9) continue
                val useBy = left[i].useBy
                if (useBy != null && date != null && useBy < date) {
                    tooOld = tooOld ?: useBy
                    continue
                }
                val take = minOf(want, remaining[i])
                remaining[i] -= take
                want -= take
            }
            unmet += want
        }
        return Allocation(unmet.coerceAtLeast(0.0), tooOld.takeIf { unmet > 1e-6 })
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

/** Like the JVM's `toSortedMap()`, in common code: the same entries, in natural key order. */
private fun <V> Map<String, V>.sortedByKey(): Map<String, V> = entries.sortedBy { it.key }.associate { it.key to it.value }
