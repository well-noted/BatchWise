package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.shopping.ListItem
import kotlinx.serialization.Serializable

data class CartLine(val sku: String, val quantity: Int, val name: String) {
    init {
        require(quantity > 0) { "quantity must be positive" }
    }
}

sealed interface CartHandoff {
    /** Open these URLs in order. The store's app or site finishes the job. */
    data class OpenUrls(val urls: List<String>, val unmapped: List<String>) : CartHandoff

    data class Unsupported(val reason: String) : CartHandoff
}

/** Turns shopping-list lines into a cart at a store. */
interface CartProvider {
    val id: String
    val displayName: String
    fun handoff(lines: List<CartLine>, unmapped: List<String> = emptyList()): CartHandoff

    /**
     * Builds cart lines from list items at this provider's store. Items with
     * no product mapping come back as unmapped names.
     */
    fun linesFor(items: List<ListItem>): Pair<List<CartLine>, List<String>> {
        val lines = mutableListOf<CartLine>()
        val unmapped = mutableListOf<String>()
        for (item in items) {
            val sku = item.product?.sku
            if (sku == null || item.pantryCheck) unmapped += item.name
            else lines += CartLine(sku, item.packages ?: 1, item.name)
        }
        return lines to unmapped
    }
}

@Serializable
data class WalmartLinkConfig(
    /**
     * Community-documented add-to-cart endpoint. Verify it on a real device;
     * see the open question on Walmart links in docs/SPEC.md.
     */
    val baseUrl: String = "https://affil.walmart.com/cart/addToCart",
    /** Send `|` as `%7C`. Some link handlers mangle a raw pipe. */
    val encodePipe: Boolean = false,
    /** The most items per link. Longer lists are split across several links. */
    val maxItemsPerLink: Int = 25,
)

/**
 * Walmart has no consumer cart API, so we build an add-to-cart deep link of
 * the form `…/addToCart?items=ID|QTY,ID|QTY`. Opening it adds the items to
 * the user's own Walmart cart.
 */
class WalmartLinkCart(private val config: WalmartLinkConfig = WalmartLinkConfig()) : CartProvider {
    override val id = "walmart"
    override val displayName = "Walmart"

    override fun handoff(lines: List<CartLine>, unmapped: List<String>): CartHandoff {
        if (lines.isEmpty()) return CartHandoff.Unsupported("No items have a Walmart product mapped yet")
        val merged = lines.groupBy { it.sku }.map { (sku, ls) -> CartLine(sku, ls.sumOf { it.quantity }, ls.first().name) }
        val sep = if (config.encodePipe) "%7C" else "|"
        val urls = merged.chunked(config.maxItemsPerLink).map { chunk ->
            config.baseUrl + "?items=" + chunk.joinToString(",") { "${it.sku}$sep${it.quantity}" }
        }
        return CartHandoff.OpenUrls(urls, unmapped)
    }

    companion object {
        private val ITEM_URL = Regex("""walmart\.com/(?:[^?#\s]*/)?ip/(?:[^/?#\s]+/)?(\d{5,})""")
        private val BARE_ID = Regex("""^\d{5,}$""")

        /**
         * Pulls the item id out of a pasted Walmart product link, e.g.
         * `https://www.walmart.com/ip/Great-Value-Large-White-Eggs-12-Count/145051970`.
         * A bare numeric id is also accepted.
         */
        fun itemIdFrom(input: String): String? {
            val s = input.trim()
            if (BARE_ID.matches(s)) return s
            return ITEM_URL.find(s)?.groupValues?.get(1)
        }
    }
}
