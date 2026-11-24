package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.shopping.ListItem
import kotlinx.serialization.Serializable

data class CartLine(
    val sku: String,
    val quantity: Int,
    val name: String,
    /** Why [quantity] is a guess (1) because the package count couldn't be worked out. Null when it's known or was set by hand. */
    val uncertain: String? = null,
) {
    init {
        require(quantity > 0) { "quantity must be positive" }
    }
}

sealed interface CartHandoff {
    /** Open these URLs in order. The store's app or site finishes the job. */
    data class OpenUrls(
        val urls: List<String>,
        val unmapped: List<String>,
        /** Exactly what the links add, after any already-sent quantities were subtracted. */
        val lines: List<CartLine> = emptyList(),
        /** Things to tell the user, e.g. that unavailable items are dropped silently. */
        val notes: List<String> = emptyList(),
    ) : CartHandoff

    data class Unsupported(val reason: String) : CartHandoff
}

/** Same product on several lines becomes one line with the quantities added. */
fun List<CartLine>.merged(): List<CartLine> =
    groupBy { it.sku }.map { (sku, ls) -> CartLine(sku, ls.sumOf { it.quantity }, ls.first().name, ls.firstNotNullOfOrNull { it.uncertain }) }

/** Turns shopping-list lines into a cart at a store. */
interface CartProvider {
    val id: String
    val displayName: String
    fun handoff(lines: List<CartLine>, unmapped: List<String> = emptyList()): CartHandoff

    /**
     * Builds cart lines from list items at this provider's store. Items with
     * no product mapping come back as unmapped names. [overrides] sets the
     * package count for a line by its key (the food id) or name; 0 leaves it out.
     * A line whose package count couldn't be worked out is sent as 1 and flagged.
     */
    fun linesFor(items: List<ListItem>, overrides: Map<String, Int> = emptyMap()): Pair<List<CartLine>, List<String>> {
        val lines = mutableListOf<CartLine>()
        val unmapped = mutableListOf<String>()
        for (item in items) {
            val sku = item.product?.sku
            if (sku == null || item.pantryCheck) { unmapped += item.name; continue }
            val override = overrides[item.key] ?: overrides[item.name]
            when {
                override != null -> if (override > 0) lines += CartLine(sku, override, item.name)
                item.packages == 0 -> {}
                item.packages != null -> lines += CartLine(sku, item.packages, item.name)
                else -> lines += CartLine(sku, 1, item.name, item.packagesUncertain ?: "package count unknown")
            }
        }
        return lines to unmapped
    }
}

@Serializable
data class WalmartLinkConfig(
    /** Send `|` as `%7C`. Both work in testing; some link handlers mangle a raw pipe. */
    val encodePipe: Boolean = false,
    /** The most items per link. 26 is the largest list tested, and it worked. Longer lists are split. */
    val maxItemsPerLink: Int = 26,
)

/** What was already sent to a store cart for one list, so a re-send can add only the difference. */
@Serializable
data class CartPush(
    val providerId: String,
    /** Identifies the list, e.g. "2026-10-19..2026-10-25". */
    val listKey: String,
    val pushedAt: String,
    /** sku → quantity sent so far. */
    val quantities: Map<String, Int>,
) {
    fun plus(lines: List<CartLine>, at: String) = copy(
        pushedAt = at,
        quantities = (quantities.keys + lines.map { it.sku }).associateWith { sku ->
            (quantities[sku] ?: 0) + lines.filter { it.sku == sku }.sumOf { it.quantity }
        },
    )
}

object CartPushes {
    /**
     * Identifies a list for [CartPush.listKey] and the checked-off marks: the dates, plus the trip for a trip's list, so what was
     * sent for a trip and what was sent for the household over the same dates never subtract from each other.
     */
    fun listKey(from: String, to: String, tripId: String? = null) = if (tripId.isNullOrBlank()) "$from..$to" else "$from..$to@$tripId"

    /**
     * The lines still to send. Store carts keep their contents and add up
     * quantities, so sending a list twice would double it. Reductions can't be
     * sent by link and come back in the second list so the UI can say so.
     */
    fun delta(wanted: List<CartLine>, previous: CartPush?): Pair<List<CartLine>, List<CartLine>> {
        if (previous == null) return wanted to emptyList()
        val merged = wanted.merged()
        val add = merged.mapNotNull { l ->
            val more = l.quantity - (previous.quantities[l.sku] ?: 0)
            if (more > 0) l.copy(quantity = more) else null
        }
        val tooMany = merged.mapNotNull { l ->
            val extra = (previous.quantities[l.sku] ?: 0) - l.quantity
            if (extra > 0) l.copy(quantity = extra) else null
        } + previous.quantities.filterKeys { k -> merged.none { it.sku == k } }
            .map { (sku, q) -> CartLine(sku, q, sku) }
        return add to tooMany
    }
}

/**
 * Walmart has no consumer cart API, so we build an add-to-cart deep link of
 * the form `…/addToCart?items=ID|QTY,ID|QTY`. Opening it adds the items to
 * the user's own Walmart cart. Use [CartPushes] to avoid sending a list twice.
 */
class WalmartLinkCart(private val config: WalmartLinkConfig = WalmartLinkConfig()) : CartProvider {
    override val id = "walmart"
    override val displayName = "Walmart"

    override fun handoff(lines: List<CartLine>, unmapped: List<String>): CartHandoff {
        if (lines.isEmpty()) return CartHandoff.Unsupported("Nothing new to add. Items need a mapped Walmart product, and items already sent aren't sent again.")
        val merged = lines.merged()
        val sep = if (config.encodePipe) "%7C" else "|"
        val urls = merged.chunked(config.maxItemsPerLink).map { chunk ->
            BASE_URL + "?items=" + chunk.joinToString(",") { "${it.sku}$sep${it.quantity}" }
        }
        val split = if (urls.size > 1) {
            val sizes = merged.chunked(config.maxItemsPerLink).mapIndexed { i, c -> "link ${i + 1}: ${c.size} products, ${c.sumOf { it.quantity }} units" }
            listOf("This list is sent as ${urls.size} links (we cap each at ${config.maxItemsPerLink} products; that's our own cap, not a documented Walmart limit). Open all ${urls.size}: ${sizes.joinToString("; ")}. In total ${merged.size} products, ${merged.sumOf { it.quantity }} units.")
        } else emptyList()
        return CartHandoff.OpenUrls(urls, unmapped, merged, split + listOf(UNAVAILABLE_NOTE, ADDITIVE_NOTE))
    }

    companion object {
        /**
         * Verified on a real phone: it opens the Walmart app and adds to the
         * existing cart. Never use `www.walmart.com/cart/addToCart`, which
         * doesn't work.
         */
        const val BASE_URL = "https://affil.walmart.com/cart/addToCart"

        const val UNAVAILABLE_NOTE = "Walmart skips items that are unavailable at your store and only shows a notice. Check your cart against the list."
        const val ADDITIVE_NOTE = "Walmart adds to what's already in your cart. Opening the same link twice doubles the quantities."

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
