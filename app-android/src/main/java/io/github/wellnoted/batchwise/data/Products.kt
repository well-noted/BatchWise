package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.shopping.Product

/** One food the recipes use, with where it's bought and what's mapped for it. */
data class FoodProducts(
    val foodId: String,
    val name: String,
    /** How many recipes use this food. */
    val recipes: Int,
    /** The store it's bought at: its route, or the default store. */
    val storeId: String,
    /** The product at that store, if mapped. */
    val product: Product?,
    /** Set when the household grows or always has it. */
    val home: Product?,
) {
    /** True when the next list can't round to a package or put it in a cart. */
    val needsProduct: Boolean get() = home == null && product == null
}

object Products {
    /** Every food the recipes use, unmapped first, then by how many recipes use it. */
    fun overview(store: Store, catalog: AppCatalog): List<FoodProducts> {
        val counts = HashMap<String, Int>()
        store.forEachRecipe { r -> r.ingredients.mapNotNull { it.foodId }.distinct().forEach { counts[it] = (counts[it] ?: 0) + 1 } }
        // Household foods and hand-added list items count too, so toilet paper can get a product and a store.
        (store.userFoods().map { it.id } + store.extras().mapNotNull { it.foodId }).forEach { counts.putIfAbsent(it, 0) }
        val household = store.household() ?: Household()
        return counts.map { (foodId, n) -> describe(household, foodId, catalog.food(foodId)?.name ?: foodId, n) }
            .sortedWith(compareBy<FoodProducts>({ !it.needsProduct }, { -it.recipes }, { it.name.lowercase() }))
    }

    fun describe(household: Household, foodId: String, name: String, recipes: Int): FoodProducts {
        val storeId = household.routing.byFood[foodId] ?: household.routing.defaultStoreId
        return FoodProducts(
            foodId, name, recipes, storeId,
            household.products.firstOrNull { it.foodId == foodId && it.storeId == storeId },
            household.products.firstOrNull { it.foodId == foodId && it.storeId == Stores.HOME },
        )
    }
}
