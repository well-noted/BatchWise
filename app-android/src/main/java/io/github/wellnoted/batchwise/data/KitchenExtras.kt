package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.inventory.BarcodeProduct
import io.github.wellnoted.batchwise.core.inventory.CheckQuestion
import io.github.wellnoted.batchwise.core.inventory.CheckReason
import io.github.wellnoted.batchwise.core.inventory.Cookability
import io.github.wellnoted.batchwise.core.inventory.Cookable
import io.github.wellnoted.batchwise.core.inventory.InventoryCheck
import io.github.wellnoted.batchwise.core.inventory.InventoryMatching
import io.github.wellnoted.batchwise.core.inventory.OpenFoodFacts
import io.github.wellnoted.batchwise.core.inventory.Purchase
import io.github.wellnoted.batchwise.core.inventory.Purchases
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.state.Change
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Adding by barcode: Google's code scanner reads it, the phone fetches the
 * product from Open Food Facts itself, and core reads it. A barcode seen
 * before is the household food it became, so it works offline after that.
 */
object Barcodes {
    /** A household food made from this barcode earlier. */
    fun known(store: Store, code: String): Food? = store.userFoods().firstOrNull { it.source?.barcode == code }

    /** The product, or null when Open Food Facts doesn't know it. Throws [IOException] when it can't be reached. */
    fun fetch(code: String): BarcodeProduct? {
        val c = URL(OpenFoodFacts.url(code)).openConnection() as HttpURLConnection
        c.connectTimeout = 8_000
        c.readTimeout = 8_000
        // Open Food Facts asks apps to say who they are.
        c.setRequestProperty("User-Agent", "BatchWise Android (household meal prep)")
        return try {
            when (c.responseCode) {
                404 -> null
                in 200..299 -> OpenFoodFacts.parse(c.inputStream.bufferedReader().readText())
                else -> throw IOException("Open Food Facts answered ${c.responseCode}")
            }
        } finally {
            c.disconnect()
        }
    }

    /**
     * Putting a scanned [purchase] away, as one batch: the product becomes a
     * household food the first time (so recipes, lists and the next scan find
     * it), then [Purchases.changes] joins or adds the item.
     */
    fun changes(store: Store, catalog: FoodCatalog, purchase: Purchase, product: BarcodeProduct?, today: IsoDate): List<Change> {
        val code = purchase.barcode
        val existing = code?.let { known(store, it) }
        val newFood = if (existing == null && product != null) product.toFood("off:${product.barcode}") else null
        val foodId = purchase.foodId ?: existing?.id ?: newFood?.id
        val matches = store.confirmedMatches()
        // A scanned pack's weight decides how it's tracked (Kitchen.byWeight); the new food isn't in the catalog yet, so it's passed in.
        // Scanned again without the product (offline, or known already): the pack size of what's in the kitchen with that barcode.
        val size = purchase.unitSize ?: product?.unitSize ?: code?.let { c -> store.inventory().firstOrNull { it.barcode == c }?.unitSize }
        val p = Kitchen.byWeight(purchase.copy(foodId = foodId, unitSize = size), catalog, matches, newFood ?: existing)
        return listOfNotNull(newFood?.let { Change.UpsertFood(it) }) +
            Purchases.changes(listOf(p), store.inventory(), catalog, today, Kitchen::newId, matches)
    }
}

/** "What can I cook?" from what's at home ([Cookability]). */
object WhatToCook {
    /** Ready or almost ready recipes, best first. Staples kept at home never block. */
    fun list(store: Store, catalog: FoodCatalog, today: IsoDate, limit: Int = 30): List<Cookable> {
        val household = store.household() ?: Household()
        val pantry = Cookability.Pantry(store.inventory(), catalog, household, store.confirmedMatches(), today)
        val recent = store.planEntries(IsoDates.plusDays(today, -Cookability.RECENT_DAYS), today)
            .mapNotNull { (it.source as? MealSource.FromRecipe)?.recipeId }.toSet()
        // One recipe per dish, so versions of the same dish don't fill the list.
        val canonical = store.recipeIndex().groups.map { it.canonical.id }.toSet()
        val recipes = mutableListOf<Recipe>()
        store.forEachRecipe { if (it.id in canonical) recipes += it }
        return Cookability.rank(recipes, pantry, recent, limit = limit)
    }
}

/** The inventory check card: a few questions, answered with a tap. */
object KitchenCheck {
    /** The answers a question offers, as the card's buttons. */
    enum class Answer(val label: String) { STILL_GOOD("Still good"), PLENTY("Plenty"), HAVE_IT("Still have it"), LOW("Running low"), GONE("It's gone") }

    fun answers(q: CheckQuestion): List<Answer> = when (q.reason) {
        CheckReason.PAST_USE_BY -> listOf(Answer.STILL_GOOD, Answer.GONE)
        CheckReason.OPENED_A_WHILE -> listOf(Answer.PLENTY, Answer.LOW, Answer.GONE)
        CheckReason.NOT_SEEN -> listOf(Answer.HAVE_IT, Answer.GONE)
    }

    fun questions(store: Store, catalog: FoodCatalog, today: IsoDate, limit: Int = 3): List<CheckQuestion> =
        InventoryCheck.questions(store.inventory(), catalog, store::recipe, today, limit)

    /** What an answer changes. "Still good" past its use-by gives it two more days before it's asked about again. */
    fun changes(q: CheckQuestion, a: Answer, today: IsoDate): List<Change> {
        val seen = Change.MarkInventoryChecked(listOf(q.itemId), today, listOf(q.name))
        return when (a) {
            Answer.STILL_GOOD -> listOf(seen, Change.SetInventoryExpiry(q.itemId, IsoDates.plusDays(today, 2), estimated = true, name = q.name))
            Answer.PLENTY, Answer.HAVE_IT -> listOf(seen)
            Answer.LOW -> listOf(seen, Change.SetInventoryLevel(q.itemId, StockLevel.LOW, today, q.name))
            Answer.GONE -> listOf(Change.SetInventoryLevel(q.itemId, StockLevel.OUT, today, q.name))
        }
    }
}

/** "Name this": kitchen items with no food, linked the way recipe lines are ([InventoryMatching]). */
object NameThis {
    /** Links what the matcher is sure of (one undoable batch) and returns the names a person has to choose. */
    fun linkAndReview(store: Store, matching: Matching): List<io.github.wellnoted.batchwise.core.matching.IngredientMatch> {
        // Batches still being made get their food when they're finished.
        val result = InventoryMatching.link(store.inventory().filter { !it.processActive }, matching.matcher())
        if (result.changes.isNotEmpty()) store.commit("Link ${result.linked} kitchen item${if (result.linked == 1) "" else "s"} to foods", result.changes)
        return result.review
    }

    /** How many items have no food yet (leftovers aside). */
    fun count(store: Store): Int = store.inventory().count { it.foodId == null && !it.isLeftover && !it.processActive }

    /**
     * Says what [name] is: remembered for recipes too, and every kitchen item
     * with that name is linked, in one batch.
     */
    fun choose(store: Store, catalog: FoodCatalog, name: String, foodId: String): Long? {
        val food = catalog.food(foodId) ?: error("unknown food $foodId")
        val key = IngredientMatcher.normalizeName(name)
        val items = store.inventory().filter { it.foodId == null && !it.isLeftover && IngredientMatcher.normalizeName(it.name) == key }
        return store.commit(
            "${name.trim()} is ${food.name}",
            listOf(Change.RememberMatch(name, food.id, food.name, food.defaultRole)) + items.map { Change.UpsertInventoryItem(it.copy(foodId = food.id)) },
        )
    }

    /** It isn't food (foil, a candle): never asked about again. */
    fun notFood(matching: Matching, name: String): Long? = matching.markNotFood(listOf(name))
}
