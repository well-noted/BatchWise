package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable

/** Whether a recipe can be cooked from what's at home. Worked out fresh each time, never stored. */
@Serializable
enum class Readiness {
    /** Everything it needs is here. */
    READY,

    /** One or two things are missing. */
    ALMOST,
    NOT_READY,
}

@Serializable
data class MissingLine(
    val name: String,
    val foodId: String? = null,
    /** How much the recipe needs, when it says. */
    val needed: Quantity? = null,
    /** What's at home, when there's some but not enough: "1 can". */
    val have: String? = null,
)

/** Something at home a recipe would use up, with its days left. */
@Serializable
data class UsesItem(val itemId: String, val name: String, val daysLeft: Int?)

@Serializable
data class Cookable(
    val recipeId: String,
    val title: String,
    val readiness: Readiness,
    val missing: List<MissingLine>,
    /** Items it uses, soonest to go off first. */
    val uses: List<UsesItem>,
    /** Days until the first item it uses should be gone, when one goes within [Cookability.SOON_DAYS]. */
    val soonestDaysLeft: Int?,
    /** Used items whose amount isn't known (opened, low, not counted): worth a look. */
    val check: List<String>,
    val prepMinutes: Int? = null,
    /** Cooked or planned in the last [Cookability.RECENT_DAYS] days, so it ranks lower for variety. */
    val recent: Boolean = false,
)

/**
 * "What can I cook?": each recipe's ingredients against what's at home.
 * Staples (foods kept at home, see [ShoppingListBuilder.HOME_STORE]),
 * optional lines, unmeasured lines ("salt, to taste") and things that aren't
 * food never count as missing.
 */
object Cookability {
    /** Items that go off within this many days make a recipe worth cooking first. */
    const val SOON_DAYS = 5

    /** Recipes cooked or planned this recently rank lower. */
    const val RECENT_DAYS = 10

    /** At most this many missing lines still count as almost ready. */
    const val ALMOST_MISSING = 2

    /** Precomputed stock, so ranking a whole library looks each item up once. */
    class Pantry(
        inventory: List<InventoryItem>,
        private val catalog: FoodCatalog,
        private val household: Household,
        private val matches: Map<String, String>,
        private val today: IsoDate,
    ) {
        private class Have(val item: InventoryItem, val grams: Double?, val known: Boolean, val daysLeft: Int?)

        private val usable = inventory.filter { !it.isLeftover && !it.inProgress && it.level != StockLevel.OUT }
        private val byFood: Map<String, List<Have>> = usable.mapNotNull { item ->
            InventoryStock.foodIdOf(item, matches)?.let { it to have(item, it) }
        }.groupBy({ it.first }, { it.second })
        private val byName: Map<String, List<Have>> = usable.filter { it.foodId == null }
            .groupBy({ InventoryStock.nameKey(it.name) }, { have(it, InventoryStock.foodIdOf(it, matches)) })
        private val homeFoods = household.routing.byFood.filterValues { it == ShoppingListBuilder.HOME_STORE }.keys +
            household.products.filter { it.storeId == ShoppingListBuilder.HOME_STORE }.map { it.foodId }

        private fun have(item: InventoryItem, foodId: String?): Have {
            val food = foodId?.let(catalog::food)
            val q = item.quantity
            val perUnit = InventoryStock.gramsPerUnit(item, food)
            val known = q != null && item.level == StockLevel.IN_STOCK
            val grams = if (q != null && perUnit != null) q.amount * perUnit else null
            return Have(item, grams, known, ShelfLife.useBy(item, food).daysLeft(today))
        }

        fun check(recipe: Recipe, servings: Double = recipe.servings, recent: Boolean = false): Cookable {
            val factor = servings / recipe.servings
            val missing = mutableListOf<MissingLine>()
            val uses = linkedMapOf<String, UsesItem>()
            val check = mutableListOf<String>()
            for (ing in recipe.ingredients) {
                if (ing.optional || ing.quantity == null) continue
                val foodId = ing.foodId ?: matches[IngredientMatcher.normalizeName(ing.name)]
                if (foodId == IngredientMatcher.NOT_FOOD || foodId != null && foodId in homeFoods) continue
                val here = (foodId?.let { byFood[it] }.orEmpty() + byName[InventoryStock.nameKey(ing.name)].orEmpty()).distinctBy { it.item.id }
                val needed = ing.unit?.let { Quantity(ing.quantity * factor, it) }
                if (here.isEmpty()) {
                    missing += MissingLine(ing.name, foodId, needed)
                    continue
                }
                here.forEach { h -> uses.getOrPut(h.item.id) { UsesItem(h.item.id, h.item.name, h.daysLeft) } }
                val food = foodId?.let(catalog::food)
                val needGrams = needed?.let { food?.grams(it) }
                // Enough is only known when every unit is counted and weighable; otherwise having some is enough to go on.
                val allKnown = here.all { it.known && it.grams != null }
                if (needGrams != null && allKnown) {
                    val total = here.sumOf { it.grams!! }
                    if (total + 1e-6 < needGrams) {
                        val have = here.mapNotNull { h -> h.item.quantity?.let { "${InventoryStock.fmt(it.amount)} ${it.unit.symbol}" } }.joinToString(" + ")
                        missing += MissingLine(ing.name, foodId, needed, have)
                    }
                } else if (here.any { !it.known }) {
                    check += here.first().item.name
                }
            }
            val readiness = when {
                missing.isEmpty() -> Readiness.READY
                missing.size <= ALMOST_MISSING -> Readiness.ALMOST
                else -> Readiness.NOT_READY
            }
            val sorted = uses.values.sortedWith(compareBy(nullsLast()) { it.daysLeft })
            val soonest = sorted.firstOrNull()?.daysLeft?.takeIf { it <= SOON_DAYS }
            return Cookable(recipe.id, recipe.title, readiness, missing, sorted, soonest, check.distinct(), recipe.prepMinutes, recent)
        }
    }

    /**
     * The recipes that can be cooked now or nearly, best first: ready before
     * almost, then those using something about to go off (soonest first), with
     * recent ones after the rest, then the quickest. Not-ready recipes come back
     * only with [includeNotReady].
     */
    fun rank(
        recipes: List<Recipe>,
        pantry: Pantry,
        recent: Set<String> = emptySet(),
        servings: Double? = null,
        includeNotReady: Boolean = false,
        limit: Int = 20,
    ): List<Cookable> = recipes.asSequence()
        .map { pantry.check(it, servings ?: it.servings, it.id in recent) }
        .filter { includeNotReady || it.readiness != Readiness.NOT_READY }
        .sortedWith(
            compareBy<Cookable> { it.readiness.ordinal }
                .thenBy { it.recent }
                .thenBy(nullsLast()) { it.soonestDaysLeft }
                .thenBy(nullsLast()) { it.prepMinutes }
                .thenBy { it.missing.size }
                .thenBy { it.title.lowercase() },
        )
        .take(limit.coerceAtLeast(1))
        .toList()
}
