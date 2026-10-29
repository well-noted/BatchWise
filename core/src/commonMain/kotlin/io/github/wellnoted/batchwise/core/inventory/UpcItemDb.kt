package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Reads UPCitemdb lookup JSON (`/prod/trial/lookup?upc=…`, free and keyless,
 * rate limited). It covers general retail, beer and wine included, where Open
 * Food Facts is thin. It has no nutrition. Fetching is the caller's job.
 */
object UpcItemDb {
    private val json = Json { ignoreUnknownKeys = true }

    fun url(barcode: String) = "https://api.upcitemdb.com/prod/trial/lookup?upc=$barcode"

    private val PACK_WORD = Regex("""(\d{1,3})\s*(?:pk|pack|ct|count)\b""", RegexOption.IGNORE_CASE)

    /** The first item in a response, or null when UPCitemdb doesn't know the code. */
    fun parse(body: String): BarcodeProduct? {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val item = (root["items"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val title = item.str("title") ?: return null
        val code = item.str("ean") ?: item.str("upc") ?: return null
        val size = item.str("size")
        val (titleCount, titleSize) = OpenFoodFacts.parseQuantity(title) ?: (1 to null)
        val unitSize: Quantity? = size?.let(OpenFoodFacts::parseQuantity)?.second ?: titleSize
        val packCount = PACK_WORD.find(title)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 2..200 } ?: titleCount
        return BarcodeProduct(
            barcode = code,
            name = title,
            brand = item.str("brand"),
            quantityText = size,
            unitSize = unitSize,
            packCount = packCount,
            categories = item.str("category")?.split('>')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty(),
            imageUrl = ((item["images"] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull?.takeIf { it.startsWith("https://") },
        )
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}
