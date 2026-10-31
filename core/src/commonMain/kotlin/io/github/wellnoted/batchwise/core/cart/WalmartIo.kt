package io.github.wellnoted.batchwise.core.cart

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToLong

/**
 * Parsing for Walmart.io affiliate product responses (`/product/v2/search` and
 * `/product/v2/items`). It's pure, so the server and a phone holding its own
 * key both use it.
 *
 * The field names follow Walmart's affiliate API documentation. Every field
 * is optional and unknown fields are ignored, because the real response shape
 * gets confirmed on the first call with live credentials.
 */
object WalmartIoItems {
    const val API_BASE = "https://developer.api.walmart.com"
    const val SEARCH_PATH = "/api-proxy/service/affil/product/v2/search"
    const val ITEMS_PATH = "/api-proxy/service/affil/product/v2/items"

    /** The items endpoint accepts at most this many ids per call. */
    const val MAX_IDS_PER_CALL = 20

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

    @Serializable
    internal data class Item(
        val itemId: Long? = null,
        val name: String? = null,
        /** Dollars. */
        val salePrice: Double? = null,
        val msrp: Double? = null,
        val brandName: String? = null,
        val size: String? = null,
        /** "Available", "Limited Supply", "Not available", … */
        val stock: String? = null,
        val availableOnline: Boolean? = null,
        val productUrl: String? = null,
        @SerialName("productTrackingUrl") val trackingUrl: String? = null,
        val thumbnailImage: String? = null,
        val mediumImage: String? = null,
        val largeImage: String? = null,
    )

    @Serializable
    internal data class Response(val items: List<Item> = emptyList())

    fun parse(body: String, storeId: String = "walmart"): List<ProductQuote> =
        json.decodeFromString(Response.serializer(), body).items.mapNotNull { it.toQuote(storeId) }

    private fun Item.toQuote(storeId: String): ProductQuote? {
        val id = itemId ?: return null
        val title = name?.trim()?.ifEmpty { null } ?: return null
        val cents = (salePrice ?: msrp)?.let { (it * 100).roundToLong() }
        val pkg = PackageSize.parse(size) ?: PackageSize.parse(title)
        val unit = if (cents != null && pkg != null) UnitPrice.of(cents, pkg) else null
        val available = when {
            stock != null -> !stock.contains("not", ignoreCase = true)
            else -> availableOnline
        }
        return ProductQuote(
            sku = id.toString(),
            name = title,
            priceCents = cents,
            available = available,
            // A stable product page, not the affiliate tracking link.
            url = "https://www.walmart.com/ip/$id",
            brand = brandName?.trim()?.ifEmpty { null },
            packageQuantity = pkg,
            unitPriceCents = unit?.first,
            unitPriceUnit = unit?.second,
            storeBrand = StoreBrands.isStoreBrand(storeId, brandName, title),
            imageUrl = (mediumImage ?: largeImage ?: thumbnailImage)?.trim()?.takeIf { it.startsWith("https://") },
        )
    }
}
