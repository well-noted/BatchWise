package io.github.wellnoted.batchwise.core.cart

import kotlin.io.encoding.Base64

/** A product found at a store, optionally with a live price. */
data class ProductQuote(
    val sku: String,
    val name: String,
    val priceCents: Long? = null,
    val available: Boolean? = null,
    val url: String? = null,
)

/**
 * Optional live product search and prices. Everything works without one:
 * products are mapped by pasting links, and cart links need no key.
 * Implementations exist only when the user has connected credentials.
 */
interface PriceProvider {
    val id: String
    suspend fun search(query: String, limit: Int = 10): List<ProductQuote>
    suspend fun quotes(skus: List<String>): List<ProductQuote>
}

/**
 * Request signing for the Walmart.io affiliate API. Pure, so it never holds key
 * material: the caller passes a [sign] callback, which on Android is backed by
 * a non-exportable Android Keystore key and on the server by the user's own
 * key file.
 *
 * Header names and the canonical string follow Walmart's developer-portal
 * scheme. The affiliate docs page that should confirm them rendered empty, so
 * verify them against a real call when the account is set up.
 */
object WalmartIoAuth {
    const val SEARCH_URL = "https://developer.api.walmart.com/api-proxy/service/affil/product/v2/search"

    fun canonical(consumerId: String, timestampMs: Long, keyVersion: String) = "$consumerId\n$timestampMs\n$keyVersion\n"

    /** @param sign RSA-SHA256 (PKCS#1 v1.5) signature of the given bytes. */
    fun headers(consumerId: String, keyVersion: String, timestampMs: Long, sign: (ByteArray) -> ByteArray): Map<String, String> {
        val signature = sign(canonical(consumerId, timestampMs, keyVersion).encodeToByteArray())
        return mapOf(
            "WM_CONSUMER.ID" to consumerId,
            "WM_CONSUMER.INTIMESTAMP" to timestampMs.toString(),
            "WM_SEC.KEY_VERSION" to keyVersion,
            "WM_SEC.AUTH_SIGNATURE" to Base64.encode(signature),
        )
    }
}
