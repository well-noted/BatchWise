package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.shopping.ExtraItem
import io.github.wellnoted.batchwise.core.shopping.ListItem
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.state.Change
import java.util.UUID

/** Things to buy that no recipe needs (decaf coffee, toilet paper), with the server's rules. */
object Extras {
    fun newId() = "x-" + UUID.randomUUID().toString().take(8)

    /**
     * Adds items to the list as one undoable change. A name the household has
     * already matched to a food is linked to it, so it merges with recipe needs
     * and uses that food's products and store.
     */
    fun add(
        store: Store, catalog: AppCatalog, items: List<ExtraItem>, addedBy: String = "phone",
        /** Whose list they go on: this phone's person's by default (their trip's, or the household's). */
        scope: io.github.wellnoted.batchwise.core.household.PlanScope = store.myScope(),
    ): Pair<List<ExtraItem>, Long?> {
        require(items.isNotEmpty()) { "no items given" }
        val stores = (store.household() ?: Household()).knownStores().map { it.id }.toSet() + Stores.HOME
        val matches = store.confirmedMatches()
        val ready = items.map { item ->
            require(item.name.isNotBlank()) { "every item needs a name" }
            item.foodId?.let { require(catalog.food(it) != null) { "no food '$it' for '${item.name}'; search_foods or add_food first" } }
            item.storeId?.let { require(it in stores) { "no store '$it' for '${item.name}'; list_stores shows the household's stores" } }
            item.forDate?.let(::requireIsoDate)
            item.copy(
                name = item.name.trim(),
                foodId = item.foodId ?: matches[ShoppingListBuilder.normalizeName(item.name)]?.takeIf { it != IngredientMatcher.NOT_FOOD },
                addedBy = item.addedBy ?: addedBy,
                // A traveller's hand-added items are on their trip's list, not the household's.
                tripId = item.tripId ?: scope.tripId,
            )
        }
        val summary = if (ready.size == 1) "Add ${ready[0].name} to the list" else "Add ${ready.size} items to the list"
        return ready to store.commit(summary, ready.map { Change.UpsertExtraItem(it) })
    }

    fun remove(store: Store, ids: List<String>): Long? {
        val known = store.extras().map { it.id }.toSet()
        ids.firstOrNull { it !in known }?.let { throw IllegalArgumentException("no list item '$it'") }
        return store.commit(if (ids.size == 1) "Remove an item from the list" else "Remove ${ids.size} items from the list", ids.map { Change.DeleteExtraItem(it) })
    }

    /** The hand-added items behind a list line. */
    fun idsOf(item: ListItem): List<String> = item.sources.filter { it.startsWith("extra:") }.map { it.removePrefix("extra:") }

    /**
     * Checking off a line bought a one-off hand-added item, so it comes off the
     * list (undoably). Items kept for every trip stay.
     */
    fun bought(store: Store, item: ListItem): Long? {
        val ids = idsOf(item).toSet()
        if (ids.isEmpty()) return null
        val done = store.extras().filter { it.id in ids && !it.keep }.map { it.id }
        return if (done.isEmpty()) null else store.commit("Bought ${item.name}", done.map { Change.DeleteExtraItem(it) })
    }
}

/** Household foods for what the USDA database lacks, including non-food goods like toilet paper. */
object HouseholdFoods {
    /** "Mae Ploy red curry paste" → "food:mae-ploy-red-curry-paste", numbered when taken. */
    fun newId(store: Store, name: String): String {
        val base = "food:" + io.github.wellnoted.batchwise.core.shopping.Store.idFor(name)
        return generateSequence(1) { it + 1 }.map { n -> if (n == 1) base else "$base-$n" }.first { store.food(it) == null }
    }

    /** Saves [food], links ingredient names to it and sets its store, as one undoable change. */
    fun save(store: Store, food: Food, matchNames: List<String> = emptyList(), storeId: String? = null): Long? {
        val changes = buildList {
            add(Change.UpsertFood(food))
            matchNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct().forEach { add(Change.RememberMatch(it, food.id, food.name, food.defaultRole)) }
            storeId?.let { s ->
                if (s == Stores.HOME) add(Change.UpsertProduct(io.github.wellnoted.batchwise.core.shopping.Product(food.id, Stores.HOME, food.name, io.github.wellnoted.batchwise.core.units.Quantity(1.0, io.github.wellnoted.batchwise.core.units.MeasureUnit.ITEM))))
                else add(Change.RouteFood(food.id, s))
            }
        }
        return store.commit("Add food ${food.name}", changes)
    }
}
