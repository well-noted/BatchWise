package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.matching.FoodSearch
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher

/**
 * The app's food catalog: the user `food` table first (user-defined foods and
 * overrides), then the bundled USDA database. The server's `CompositeCatalog`.
 * A household copy of a USDA food (same id, e.g. moved to another aisle with
 * set_food_details) wins everywhere, search results included.
 */
class AppCatalog(private val store: Store, private val usda: UsdaDatabase?) : FoodCatalog, FoodSearch {
    @Volatile private var userFoods: Pair<Long, Map<String, Food>>? = null

    private fun user(): Map<String, Food> {
        val version = store.changes.value
        userFoods?.let { (v, m) -> if (v == version) return m }
        return store.userFoods().associateBy { it.id }.also { userFoods = version to it }
    }

    override fun food(id: String): Food? = user()[id] ?: usda?.food(id)

    override fun candidates(tokens: List<String>, limit: Int): List<Food> {
        val user = user()
        val local = user.values.filter { f -> IngredientMatcher.tokens(f.name).any { it in tokens } }
        val localIds = local.mapTo(HashSet()) { it.id }
        val fromUsda = usda?.candidates(tokens, limit).orEmpty().filter { it.id !in localIds }.map { user[it.id] ?: it }
        return local + fromUsda
    }

    val hasUsda: Boolean get() = usda != null
}
