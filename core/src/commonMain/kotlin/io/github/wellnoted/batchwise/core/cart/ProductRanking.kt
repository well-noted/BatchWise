package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.units.Quantity

/**
 * A selection rule the caller chose, for example "store brand, else cheapest per unit".
 * It is never a default: with every field at its neutral value [rank] keeps the
 * store's search order and only moves out-of-stock products down.
 */
data class ProductRule(
    /** "store" prefers the store's own label, any other text prefers products of that brand; null is neutral. A preference, not a filter. */
    val brand: String? = null,
    /** "unit_price" orders by cheapest unit price within the preferred group; null keeps search order. */
    val sort: String? = null,
    /** Drop packages bigger than this (compared only with sizes of the same kind). */
    val maxPackage: Quantity? = null,
    /** Drop packages smaller than this (compared only with sizes of the same kind). */
    val minPackage: Quantity? = null,
    /** True drops out-of-stock products. Neutral ranking only moves them down. */
    val inStock: Boolean = false,
) {
    val isNeutral get() = brand == null && sort == null && maxPackage == null && minPackage == null && !inStock
}

/** A product with the position it ended up in and the reasons, in plain words. */
data class RankedProduct(val quote: ProductQuote, val unitPrice: NormalizedPrice?, val reasons: List<String>)

object ProductRanking {
    fun rank(quotes: List<ProductQuote>, rule: ProductRule = ProductRule(), storeBrand: (ProductQuote) -> Boolean = { it.storeBrand }): List<RankedProduct> {
        val items = quotes.mapIndexed { i, q -> Item(i, q, UnitPricing.normalize(q.priceCents, q.packageQuantity)) }
        val notes = HashMap<Int, MutableList<String>>()
        fun note(i: Item, s: String) { notes.getOrPut(i.index) { mutableListOf() } += s }

        var pool = items
        if (rule.inStock) pool = pool.filter { it.quote.available != false }
        rule.maxPackage?.let { max -> pool = pool.filter { !(comparable(it, max) && it.size!!.base() > max.base() * (1 + EPS)) } }
        rule.minPackage?.let { min -> pool = pool.filter { !(comparable(it, min) && it.size!!.base() < min.base() * (1 - EPS)) } }

        val preferred: (Item) -> Boolean = when (val b = rule.brand?.lowercase()) {
            null -> { _ -> false }
            "store" -> { i -> storeBrand(i.quote) }
            else -> { i -> i.quote.brand?.lowercase()?.contains(b) == true || i.quote.name.lowercase().contains(b) }
        }
        val anyPreferred = rule.brand != null && pool.any(preferred)

        // Neutral order: search relevance, with out-of-stock moved down. A rule's own sort works inside that.
        var ordered = pool.sortedWith(compareBy<Item> { it.quote.available == false }.thenBy { it.index })
        if (rule.sort == "unit_price") {
            val kinds = ordered.mapNotNull { it.price?.kind }.distinct()
            ordered = ordered.sortedWith(
                compareBy<Item> { !(anyPreferred && preferred(it)) && anyPreferred }
                    .thenBy { it.quote.available == false }
                    .thenBy { it.price?.kind?.let(kinds::indexOf) ?: Int.MAX_VALUE }
                    .thenBy { it.price?.cents ?: Double.MAX_VALUE }
                    .thenBy { it.index },
            )
        } else if (anyPreferred) {
            ordered = ordered.sortedWith(compareBy<Item> { !preferred(it) }.thenBy { it.quote.available == false }.thenBy { it.index })
        }

        ordered.forEachIndexed { rank, it ->
            note(it, "search position ${it.index + 1}")
            if (rule.brand != null) note(it, if (preferred(it)) "matches brand rule '${rule.brand}'" else if (anyPreferred) "not '${rule.brand}', so after the ones that are" else "no '${rule.brand}' product in the results, so brand did not decide")
            if (rule.sort == "unit_price") note(it, it.price?.let { p -> "unit price ${trim(p.cents)} cents per ${p.unit.label}" } ?: "no unit price (size or price unknown), so ranked last")
            if (it.quote.available == false) note(it, "out of stock")
            if (rank == 0 && it.quote.available == false) note(it, "every remaining result is out of stock")
        }
        return ordered.map { RankedProduct(it.quote, it.price, notes[it.index].orEmpty()) }
    }

    private const val EPS = 0.001

    private class Item(val index: Int, val quote: ProductQuote, val price: NormalizedPrice?) {
        val size: Quantity? get() = quote.packageQuantity
    }

    private fun comparable(i: Item, limit: Quantity) = i.size != null && i.size!!.unit.dimension == limit.unit.dimension
    private fun Quantity.base() = amount * unit.toBase
    private fun trim(d: Double) = ((d * 100).toLong() / 100.0).toString().removeSuffix(".0")
}
