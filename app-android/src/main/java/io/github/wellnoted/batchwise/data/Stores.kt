package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.shopping.Product
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import io.github.wellnoted.batchwise.core.shopping.Store as CoreStore

/** A store the household shops at. Only stores with a cart provider (Walmart) get cart links. */
data class StoreInfo(val id: String, val name: String, val cartProviderId: String?)

/**
 * The household's stores, as synced, undoable changes: [Household.knownStores]
 * lists the named ones plus any id a routing rule or product uses.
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

    /** Where earlier builds kept store names typed on this phone. */
    private const val META_NAMES = "store_names"
    private val NAMES = MapSerializer(String.serializer(), String.serializer())

    fun all(household: Household): List<StoreInfo> = household.knownStores().map { StoreInfo(it.id, it.name, it.cartProviderId) }

    /** Food ids always bought at each store, from the routing rules and home items. */
    fun foodsAt(household: Household): Map<String, List<String>> = household.foodsByStore()

    /** Adds a store by name and returns its id, e.g. "H Mart" → "h-mart". Nothing is logged when it already has that name. */
    fun add(store: Store, name: String): String {
        val id = CoreStore.idFor(name)
        save(store, id, name)
        return id
    }

    /** Renames a store everywhere. Its id, and so its foods and products, stay the same. */
    fun rename(store: Store, id: String, name: String): Long? = save(store, id, name)

    fun setDefault(store: Store, id: String, name: String): Long? = store.commit("Make $name the default store", listOf(Change.SetDefaultStore(id)))

    private fun save(store: Store, id: String, name: String): Long? {
        val h = store.household() ?: Household()
        val listed = h.stores.firstOrNull { it.id == id }
        if (listed?.name == name.trim()) return null
        val cart = listed?.cartProviderId ?: h.knownStores().firstOrNull { it.id == id }?.cartProviderId
        return store.commit(if (listed == null) "Add store ${name.trim()}" else "Rename ${listed.name} to ${name.trim()}", listOf(Change.UpsertStore(CoreStore(id, name.trim(), cart))))
    }

    /**
     * Earlier builds kept typed store names on the phone only. Moves them into the
     * household as synced stores, once, then forgets the local copy.
     */
    fun migrateLocalNames(store: Store) {
        val raw = store.meta(META_NAMES)?.takeIf { it.isNotBlank() } ?: return
        val names = runCatching { AppJson.decodeFromString(NAMES, raw) }.getOrNull().orEmpty()
        val listed = store.household()?.stores.orEmpty().map { it.id }.toSet()
        val missing = names.filterKeys { it !in listed && it != HOME }
        if (missing.isNotEmpty()) store.commit("Share stores added on this phone", missing.map { (id, name) -> Change.UpsertStore(CoreStore(id, name)) })
        store.setMeta(META_NAMES, "")
    }

    /**
     * Always buy [foodId] at [storeId], as one undoable change. Null or the default store
     * removes the rule; [HOME] marks it as something the household has (never bought).
     */
    fun route(store: Store, foodId: String, foodName: String, storeId: String?, defaultStoreId: String): Long? = when (storeId) {
        HOME -> store.commit("Have $foodName at home", listOf(Change.UpsertProduct(Product(foodId, HOME, foodName, Quantity(1.0, MeasureUnit.ITEM)))))
        else -> store.commit(
            if (storeId == null || storeId == defaultStoreId) "Buy $foodName at the default store" else "Buy $foodName at $storeId",
            listOf(Change.RouteFood(foodId, storeId?.takeIf { it != defaultStoreId })),
        )
    }
}
