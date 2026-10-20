package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.cart.WalmartLinkCart
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import java.net.HttpURLConnection
import java.net.URL

/** What a share from the Walmart app (or a browser) tells us about a product. */
data class SharedProduct(
    val itemId: String?,
    /** The first link in the shared text, kept for resolving short links. */
    val url: String?,
    val name: String?,
    /** A package size read from the product name, e.g. "Pompeian Olive Oil, 68 fl oz" → 68 FL_OZ. */
    val size: Quantity?,
)

object SharedProducts {
    private val URL_RE = Regex("""https?://\S+""")
    private val SIZE_RE = Regex(
        """(\d+(?:\.\d+)?)\s*-?\s*(fl\.?\s*oz|fluid ounces?|oz|ounces?|lbs?|pounds?|kg|g|grams?|ml|l|liters?|litres?|gal(?:lons?)?|qt|quarts?|count|ct|pack|pk|eggs|each)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Parses shared text such as "Pompeian Robust Extra Virgin Olive Oil, 68 fl oz - Walmart.com https://www.walmart.com/ip/…/123". */
    fun parse(text: String): SharedProduct {
        val url = URL_RE.find(text)?.value?.trimEnd('.', ',', ')')
        val itemId = WalmartLinkCart.itemIdFrom(text) ?: url?.let(WalmartLinkCart::itemIdFrom)
        val name = text.replace(URL_RE, " ")
            .replace(Regex("""(?i)\b(check (this|it) out|check out|i found this|on walmart|at walmart|walmart\.com)\b[:!.]?"""), " ")
            .replace(Regex("""\s+[-–|]\s*$"""), "")
            .replace(Regex("""\s+"""), " ").trim().trim('-', '–', '|', ':', ' ')
            .ifEmpty { null } ?: url?.let(::nameFromUrl)
        return SharedProduct(itemId, url, name, name?.let(::sizeFrom))
    }

    /** "/ip/Great-Value-Large-White-Eggs-12-Count/145051970" → "Great Value Large White Eggs 12 Count". */
    fun nameFromUrl(url: String): String? =
        Regex("""/ip/([^/?#]+)/\d""").find(url)?.groupValues?.get(1)?.replace('-', ' ')?.takeIf { it.isNotBlank() }

    /** The last size mentioned in a product name, so "2 x 12 oz" style names pick the per-package figure. */
    fun sizeFrom(name: String): Quantity? {
        val m = SIZE_RE.findAll(name).lastOrNull() ?: return null
        val amount = m.groupValues[1].toDoubleOrNull() ?: return null
        val u = m.groupValues[2].lowercase().replace(".", "").replace(" ", "")
        val unit = when {
            u.startsWith("floz") || u.startsWith("fluid") -> MeasureUnit.FL_OZ
            u == "oz" || u.startsWith("ounce") -> MeasureUnit.OZ
            u.startsWith("lb") || u.startsWith("pound") -> MeasureUnit.LB
            u == "kg" -> MeasureUnit.KG
            u == "g" || u.startsWith("gram") -> MeasureUnit.G
            u == "ml" -> MeasureUnit.ML
            u == "l" || u.startsWith("lit") -> MeasureUnit.L
            u.startsWith("gal") -> return Quantity(amount * 3785.411784 / MeasureUnit.ML.toBase, MeasureUnit.ML)
            u == "qt" || u.startsWith("quart") -> return Quantity(amount * 946.352946, MeasureUnit.ML)
            else -> MeasureUnit.ITEM // count, ct, pack, each, eggs
        }
        return Quantity(amount, unit)
    }

    /**
     * Follows a short share link (walmrt.us/…) to the product page address,
     * which carries the item id. Network call; run it off the main thread.
     */
    fun resolveItemId(url: String, maxHops: Int = 5): String? {
        var current = url
        repeat(maxHops) {
            WalmartLinkCart.itemIdFrom(current)?.let { return it }
            val c = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) BatchWise")
            }
            try {
                if (c.responseCode !in 300..399) return null
                current = c.getHeaderField("Location")?.let { URL(URL(current), it).toString() } ?: return null
            } finally {
                c.disconnect()
            }
        }
        return WalmartLinkCart.itemIdFrom(current)
    }
}
