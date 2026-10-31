package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.io.encoding.Base64

/** A product found at a store, optionally with a live price. Every field past [name] is optional. */
data class ProductQuote(
    val sku: String,
    val name: String,
    val priceCents: Long? = null,
    val available: Boolean? = null,
    val url: String? = null,
    val brand: String? = null,
    /** The package size, from the store's size field or parsed from the name. */
    val packageQuantity: Quantity? = null,
    /** Price per [unitPriceUnit], in cents, e.g. 12.5 cents per oz. */
    val unitPriceCents: Double? = null,
    val unitPriceUnit: UnitPriceUnit? = null,
    /** True for the store's own label (Great Value, Marketside, …). */
    val storeBrand: Boolean = false,
    /** An https link to the retailer's picture of the product, when its API gives one. */
    val imageUrl: String? = null,
)

/** The units stores quote shelf unit prices in. */
enum class UnitPriceUnit(val label: String) { OZ("oz"), FL_OZ("fl oz"), LB("lb"), COUNT("count") }

object UnitPrice {
    /**
     * Cents per oz (mass), per fl oz (volume) or per item (count), computed
     * from a price and a package size. These are the units US shelf tags use.
     */
    fun of(priceCents: Long, pkg: Quantity): Pair<Double, UnitPriceUnit>? {
        if (pkg.amount <= 0) return null
        return when (pkg.unit.dimension) {
            Dimension.MASS -> priceCents / (pkg.amount * pkg.unit.toBase / MeasureUnit.OZ.toBase) to UnitPriceUnit.OZ
            Dimension.VOLUME -> priceCents / (pkg.amount * pkg.unit.toBase / MeasureUnit.FL_OZ.toBase) to UnitPriceUnit.FL_OZ
            Dimension.COUNT -> priceCents / pkg.amount to UnitPriceUnit.COUNT
        }
    }
}

/** Store-brand labels, by store. */
object StoreBrands {
    val WALMART = setOf("great value", "marketside", "freshness guaranteed", "bettergoods", "sam's choice", "equate")
    val KROGER = setOf("kroger", "simple truth", "simple truth organic", "private selection", "heritage farm", "comforts", "check this out", "home sense", "big k")

    fun isStoreBrand(storeId: String, brand: String?, name: String): Boolean {
        val labels = when (storeId) {
            "walmart" -> WALMART
            "kroger" -> KROGER
            else -> return false
        }
        val b = brand?.trim()?.lowercase()
        if (b != null && b in labels) return true
        val n = name.trim().lowercase()
        return labels.any { n.startsWith("$it ") }
    }
}

/**
 * Parses package sizes like "16 oz", "2 lb Bag", "64 fl oz", "1.5 L",
 * "12 Count" or "Large White Eggs, 18 Count" from a size field or product name.
 * The last match wins, since names usually end with the size.
 */
object PackageSize {
    private const val UNITS = """fl\.?\s*oz|fluid\s+ounces?|oz|ounces?|lbs?|pounds?|kg|g|grams?|ml|l|liters?|litres?|gal(?:lons?)?|qt|quarts?|pt|pints?|ct|count|pk|pack|pieces?|eggs?"""
    internal val PATTERN = Regex("""(\d+(?:\.\d+)?)\s*-?\s*($UNITS)\b""", RegexOption.IGNORE_CASE)

    /** "4 x 8 oz", "6 pack of 12 fl oz", "4 pk, 8 oz": a count of packs, then the size of each. */
    internal val MULTIPACK = Regex(
        """(\d+)\s*(?:x|×|-?\s*(?:pack|pk)\s*(?:of|,)?)\s*(\d+(?:\.\d+)?)\s*-?\s*($UNITS)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(text: String?): Quantity? {
        if (text.isNullOrBlank()) return null
        val simple = PATTERN.findAll(text).lastOrNull()
        val multi = MULTIPACK.findAll(text).lastOrNull()
        if (multi != null && (simple == null || multi.range.last >= simple.range.last)) {
            val each = single(multi.groupValues[2].toDouble(), multi.groupValues[3]) ?: return null
            return Quantity(each.amount * multi.groupValues[1].toInt(), each.unit)
        }
        if (simple == null) return null
        return single(simple.groupValues[1].toDouble(), simple.groupValues[2])
    }

    private fun single(amount: Double, rawUnit: String): Quantity? {
        val unit = rawUnit.lowercase().replace(Regex("[\\s.]+"), " ").trim()
        return when {
            unit.startsWith("fl") || unit.startsWith("fluid") -> Quantity(amount, MeasureUnit.FL_OZ)
            unit == "oz" || unit.startsWith("ounce") -> Quantity(amount, MeasureUnit.OZ)
            unit.startsWith("lb") || unit.startsWith("pound") -> Quantity(amount, MeasureUnit.LB)
            unit == "kg" -> Quantity(amount, MeasureUnit.KG)
            unit == "g" || unit.startsWith("gram") -> Quantity(amount, MeasureUnit.G)
            unit == "ml" -> Quantity(amount, MeasureUnit.ML)
            unit == "l" || unit.startsWith("lit") -> Quantity(amount, MeasureUnit.L)
            unit.startsWith("gal") -> Quantity(amount * 128, MeasureUnit.FL_OZ)
            unit == "qt" || unit.startsWith("quart") -> Quantity(amount * 32, MeasureUnit.FL_OZ)
            unit == "pt" || unit.startsWith("pint") -> Quantity(amount * 16, MeasureUnit.FL_OZ)
            else -> Quantity(amount, MeasureUnit.ITEM) // ct, count, pk, pack, pieces, eggs
        }
    }
}

/**
 * Optional live product search and prices. Everything works without one:
 * products are mapped by pasting links, and cart links need no key.
 * Implementations exist only when the user has connected credentials.
 */
interface PriceProvider {
    /** The store this provider searches, e.g. "walmart". */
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
