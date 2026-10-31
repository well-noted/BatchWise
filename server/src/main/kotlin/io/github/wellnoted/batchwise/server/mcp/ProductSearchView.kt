package io.github.wellnoted.batchwise.server.mcp

import io.github.wellnoted.batchwise.core.cart.NormalizedPrice
import io.github.wellnoted.batchwise.core.cart.ProductQuote
import io.github.wellnoted.batchwise.core.cart.UnitPricing
import io.github.wellnoted.batchwise.core.units.UnitSystem
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.roundToLong

/** A product to show: a live store quote, or a price the household recorded earlier. */
class ProductCandidate(val quote: ProductQuote, val recordedAt: String, val source: String) {
    val unitPrice: NormalizedPrice? = UnitPricing.normalize(quote.priceCents, quote.packageQuantity)
}

/** The search_products output: size, price, normalized unit price, stock and how old the price is. */
object ProductSearchView {
    fun render(candidates: List<ProductCandidate>, sortByUnitPrice: Boolean, groupSizes: Boolean, system: UnitSystem, today: String): JsonElement {
        val ordered = if (sortByUnitPrice) UnitPricing.sortByUnitPrice(candidates) { it.unitPrice } else candidates
        if (!groupSizes) return buildJsonArray { ordered.forEach { c -> addJsonObject { product(c, system, today, bestValue = null) } } }
        val groups = UnitPricing.groupSizes(ordered, { it.quote.name }, { it.unitPrice }, { it.quote.available })
        return buildJsonObject {
            putJsonArray("groups") {
                groups.forEach { g ->
                    addJsonObject {
                        put("line", g.line)
                        g.bestIndex?.let { put("bestValueSku", g.members[it].quote.sku) }
                        putJsonArray("sizes") { g.members.forEachIndexed { i, c -> addJsonObject { product(c, system, today, bestValue = i == g.bestIndex) } } }
                    }
                }
            }
        }
    }

    /** One product in the search_products shape. */
    fun productJson(c: ProductCandidate, system: UnitSystem, today: String): kotlinx.serialization.json.JsonObject =
        buildJsonObject { product(c, system, today, bestValue = null) }

    private fun JsonObjectBuilder.product(c: ProductCandidate, system: UnitSystem, today: String, bestValue: Boolean?) {
        val q = c.quote
        put("sku", q.sku); put("name", q.name)
        q.brand?.let { put("brand", it) }
        put("storeBrand", q.storeBrand)
        q.priceCents?.let { put("priceCents", it) }
        q.unitPriceCents?.let { put("unitPriceCents", (it * 100).roundToLong() / 100.0) }
        q.unitPriceUnit?.let { put("unitPriceUnit", it.label) }
        q.packageQuantity?.let {
            put("packageAmount", it.amount); put("packageUnit", it.unit.name)
            putJsonObject("size") { put("amount", it.amount); put("unit", it.unit.symbol); put("kind", UnitPricing.kindOf(it).name.lowercase()); put("text", UnitPricing.sizeText(it, system)) }
        }
        val n = c.unitPrice
        if (n != null) putJsonObject("unitPrice") {
            put("kind", n.kind.name.lowercase())
            put("unit", n.unit.label)
            put("valueCents", (n.cents * 1000).roundToLong() / 1000.0)
            n.perLbCents?.let { put("perLbCents", (it * 100).roundToLong() / 100.0) }
            put("text", UnitPricing.unitText(n, system))
        } else {
            put("unitPrice", JsonNullValue)
            put("unitPriceNote", if (q.priceCents == null) "no price" else "size not recognised, so no unit price; do not compare it with other sizes")
        }
        q.available?.let { put("available", it); put("inStock", it) }
        q.url?.let { put("url", it) }
        q.imageUrl?.let { put("imageUrl", it) }
        put("source", c.source)
        put("priceRecordedAt", c.recordedAt)
        val stale = UnitPricing.isStale(c.recordedAt, today)
        put("stale", stale)
        if (stale) put("priceAgeDays", UnitPricing.daysBetween(c.recordedAt, today)?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: JsonNullValue)
        bestValue?.let { put("bestValue", it) }
    }

    private val JsonNullValue = kotlinx.serialization.json.JsonNull
}
