package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Household
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.util.Locale

/** A store the household shops at. Only stores with a cart provider (Walmart) get cart links. */
data class StoreInfo(val id: String, val name: String, val cartProviderId: String?)

/**
 * The household's stores: the ones in [Household.stores], plus any store id
 * used by a routing rule or a product mapping (e.g. one an agent set with
 * map_product), plus names typed on this phone.
 *
 * TODO(core): there's no Change to add a store to Household.stores, so new
 * store names live on this device. The store ids themselves sync, through
 * RouteFood and UpsertProduct.
 */
object Stores {
    /**
     * A pseudo-store for things the household always has: grown at home or
     * permanently stocked. A food with a product mapped at "home" is never
     * bought; the product name says what to use, e.g. "Cuban oregano from the
     * garden" for Italian seasoning. Agents can set it with map_product
     * (store_id "home").
     */
    const val HOME = io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder.HOME_STORE
    const val HOME_NAME = "From home"

    private const val META_NAMES = "store_names"
    private val NAMES = MapSerializer(String.serializer(), String.serializer())

    fun localNames(store: Store): Map<String, String> =
        store.meta(META_NAMES)?.let { runCatching { AppJson.decodeFromString(NAMES, it) }.getOrNull() }.orEmpty()

    /** Registers a store by name and returns its id, e.g. "H Mart" → "h-mart". */
    fun add(store: Store, name: String): String {
        val id = idFor(name)
        store.setMeta(META_NAMES, AppJson.encodeToString(NAMES, localNames(store) + (id to name.trim())))
        return id
    }

    /** Renames a store on this phone. Its id, and so its foods and products, stay the same. */
    fun rename(store: Store, id: String, name: String) {
        store.setMeta(META_NAMES, AppJson.encodeToString(NAMES, localNames(store) + (id to name.trim())))
    }

    /**
     * Always buy [foodId] at [storeId], as one undoable change. Null or the default store
     * removes the rule; [HOME] marks it as something the household has (never bought).
     */
    fun route(store: Store, foodId: String, foodName: String, storeId: String?, defaultStoreId: String): Long? = when (storeId) {
        HOME -> store.commit("Have $foodName at home", listOf(
            io.github.wellnoted.batchwise.core.state.Change.UpsertProduct(
                io.github.wellnoted.batchwise.core.shopping.Product(foodId, HOME, foodName, io.github.wellnoted.batchwise.core.units.Quantity(1.0, io.github.wellnoted.batchwise.core.units.MeasureUnit.ITEM)),
            ),
        ))
        else -> store.commit(
            if (storeId == null || storeId == defaultStoreId) "Buy $foodName at the default store" else "Buy $foodName at $storeId",
            listOf(io.github.wellnoted.batchwise.core.state.Change.RouteFood(foodId, storeId?.takeIf { it != defaultStoreId })),
        )
    }

    /** Food ids always bought at each store, from the routing rules and home items. */
    fun foodsAt(household: Household): Map<String, List<String>> =
        household.routing.byFood.entries.groupBy({ it.value }, { it.key }) +
            (HOME to household.products.filter { it.storeId == HOME }.map { it.foodId })

    fun all(household: Household, localNames: Map<String, String>): List<StoreInfo> {
        val known = household.stores.map { StoreInfo(it.id, it.name, it.cartProviderId) }
        val used = (household.routing.byFood.values + household.products.map { it.storeId } + localNames.keys + household.routing.defaultStoreId)
            .distinct().filter { id -> id != HOME && known.none { it.id == id } }
            .map { id -> StoreInfo(id, localNames[id] ?: pretty(id), null) }
        return known + used
    }

    fun idFor(name: String) = name.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "store" }

    private fun pretty(id: String) = id.split('-', '_').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.ROOT) } }
}
