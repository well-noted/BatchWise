package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.shopping.Stock
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.Quantity

/** What's at home, as shopping lists and cooking see it. */
object InventoryStock {
    /**
     * A name reduced to the words that identify the food, the way the
     * ingredient matcher reads names: singular, synonyms folded, prep words
     * and anything after a comma dropped. "Black beans, drained" and "black
     * bean" share a key; "milk" and "coconut milk" don't. Used to pair
     * unlinked items with unlinked recipe lines.
     */
    fun nameKey(name: String): String = IngredientMatcher.coreTokens(name).toSet().sorted().joinToString(" ").ifEmpty { IngredientMatcher.normalizeName(name) }

    /**
     * The food an item is, from its link or a remembered match for its name.
     * Null for leftovers and for things never matched to a food.
     */
    fun foodIdOf(item: InventoryItem, matches: Map<String, String>): String? =
        if (item.isLeftover) null
        else item.foodId ?: matches[IngredientMatcher.normalizeName(item.name)]?.takeIf { it != IngredientMatcher.NOT_FOOD }

    /**
     * Grams in one unit of the item's quantity: the unit itself for weights,
     * the food's density for volumes, and for counts the food's weight of that
     * unit or the item's [InventoryItem.unitSize].
     */
    fun gramsPerUnit(item: InventoryItem, food: Food?): Double? {
        val q = item.quantity ?: return null
        val one = Quantity(1.0, q.unit)
        return when (q.unit.dimension) {
            Dimension.MASS -> q.unit.toBase
            Dimension.VOLUME -> food?.grams(one)
            Dimension.COUNT -> food?.grams(one) ?: item.unitSize?.let { size ->
                food?.grams(size) ?: size.takeIf { it.unit.dimension == Dimension.MASS }?.let { it.amount * it.unit.toBase }
            }
        }?.takeIf { it > 0 }
    }

    /**
     * Stock for [io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder]:
     * what each item can put toward recipe needs, and until when.
     *
     * - In stock: all of it.
     * - Opened: the sealed units count; the opened one is "some, amount
     *   unknown", so a small need becomes a check at home rather than a buy.
     * - Low: nothing counts (it's nearly gone), and the list says so.
     * - Out, leftovers, unmatched items and batches still being made: nothing.
     * - Not counted: "some, amount unknown".
     */
    fun of(items: List<InventoryItem>, catalog: FoodCatalog, matches: Map<String, String> = emptyMap()): List<Stock> =
        items.filter { it.level != StockLevel.OUT && !it.inProgress }.flatMap { item ->
            val foodId = foodIdOf(item, matches) ?: return@flatMap emptyList()
            val food = catalog.food(foodId)
            val useBy = ShelfLife.useBy(item, food).date
            val q = item.quantity
            when {
                item.level == StockLevel.LOW -> listOf(Stock(foodId, 0.0, useBy, note = "running low at home"))
                q == null -> listOf(Stock(foodId, 0.0, useBy, partial = true, note = "some at home (not counted)"))
                else -> {
                    val perUnit = gramsPerUnit(item, food)
                    val opened = item.level == StockLevel.OPENED && q.unit.dimension == Dimension.COUNT
                    val sealed = if (opened) (q.amount - 1).coerceAtLeast(0.0) else q.amount
                    buildList {
                        if (sealed > 1e-9) {
                            add(
                                if (perUnit != null) Stock(foodId, sealed * perUnit, useBy)
                                else Stock(foodId, 0.0, useBy, counted = Quantity(sealed, q.unit), note = "${fmt(sealed)} ${q.unit.symbol} at home (size unknown)"),
                            )
                        }
                        if (opened) add(Stock(foodId, 0.0, useBy, partial = true, partialGrams = perUnit?.times(q.amount.coerceAtMost(1.0)), note = "1 opened at home"))
                    }
                }
            }
        }

    /** Regulars ([InventoryItem.restock]) that are low or out, as things to buy. Inventory doesn't cancel them. */
    fun restockDemands(items: List<InventoryItem>, matches: Map<String, String> = emptyMap()): List<Demand> =
        items.filter { it.restock && !it.isLeftover && (it.level == StockLevel.LOW || it.level == StockLevel.OUT) }.map {
            Demand(
                it.name, foodIdOf(it, matches), quantity = null, sourceRef = "inventory:${it.id}", explicit = true,
                note = if (it.level == StockLevel.OUT) "out at home" else "running low at home",
            )
        }

    /** 2, 0.5, 1.33: amounts the way people write them. */
    fun fmt(x: Double): String = if (x % 1.0 == 0.0) x.toLong().toString() else (kotlin.math.round(x * 100) / 100).toString()
}
