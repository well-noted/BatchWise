package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** A product as Open Food Facts describes it, cut down to what BatchWise uses. */
@Serializable
data class BarcodeProduct(
    val barcode: String,
    val name: String,
    val brand: String? = null,
    /** The pack size as printed, e.g. "4 x 125 g". */
    val quantityText: String? = null,
    /** One unit's size: 125 G. */
    val unitSize: Quantity? = null,
    /** Units in the pack: 4 for "4 x 125 g". */
    val packCount: Int = 1,
    /** Readable categories, broadest first, e.g. ["Plant-based foods", "Canned foods", "Black beans"]. */
    val categories: List<String> = emptyList(),
    val per100g: Nutrients? = null,
    val allergens: Set<FoodTrait> = emptySet(),
    val imageUrl: String? = null,
    /** Alcohol by volume in percent, when the source says (Open Food Facts, or "5% ABV" in a title). */
    val abv: Double? = null,
) {
    /** The name to show and store: brand first when it isn't already in the name. */
    val displayName: String
        get() = brand?.takeIf { b -> !name.contains(b, ignoreCase = true) }?.let { "$it $name" } ?: name

    /** This product with what it lacks (size, categories, nutrition, photo) taken from [extra], a second source's answer for the same code. */
    fun filledFrom(extra: BarcodeProduct) = copy(
        unitSize = unitSize ?: extra.unitSize,
        packCount = if (unitSize == null && extra.unitSize != null) extra.packCount else packCount,
        quantityText = quantityText ?: extra.quantityText,
        categories = categories.ifEmpty { extra.categories },
        per100g = per100g ?: extra.per100g,
        allergens = allergens + extra.allergens,
        imageUrl = imageUrl ?: extra.imageUrl,
        abv = abv ?: extra.abv,
    )

    /**
     * A household food for it, so it gets nutrition, an aisle and a shelf-life
     * kind. Allergens come from the label data, so they're marked unconfirmed
     * until a person checks.
     */
    fun toFood(id: String): Food = Food(
        id = id,
        name = displayName,
        per100g = per100g ?: Nutrients.of(null, null, null, null),
        unitWeightsG = unitSize?.takeIf { it.unit.dimension == Dimension.MASS }?.let { mapOf(MeasureUnit.ITEM.key to it.amount * it.unit.toBase) }.orEmpty(),
        traits = allergens,
        // Semicolons, because USDA group names have commas in them ("Soups, Sauces, and Gravies").
        category = categories.takeIf { it.isNotEmpty() }?.joinToString("; "),
        source = FoodSource("off", barcode = barcode),
        traitsVerified = false,
    )
}

/**
 * Reads Open Food Facts product JSON (the v2 API's
 * `/api/v2/product/{barcode}.json`). Fetching is the caller's job: the phone
 * and the server each do their own I/O. Open Food Facts data is ODbL; it's
 * fetched per scan and kept only as the household's own food.
 */
object OpenFoodFacts {
    private val json = Json { ignoreUnknownKeys = true }

    /** The product URL for [barcode]. */
    fun url(barcode: String) = "https://world.openfoodfacts.org/api/v2/product/$barcode.json"

    /** True for a plausible retail barcode (EAN-8, UPC-A, EAN-13, GTIN-14). */
    fun isBarcode(s: String) = s.length in 8..14 && s.all(Char::isDigit)

    /** The product in an API response, or null when Open Food Facts doesn't know it. */
    fun parse(body: String): BarcodeProduct? {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val status = (root["status"] as? JsonPrimitive)?.intOrNull
        val p = root["product"] as? JsonObject ?: return null
        if (status == 0) return null
        val code = root.str("code") ?: p.str("code") ?: return null
        val name = p.str("product_name_en") ?: p.str("product_name") ?: p.str("generic_name_en") ?: p.str("generic_name") ?: return null
        val quantityText = p.str("quantity")
        val (count, size) = quantityText?.let(::parseQuantity) ?: (1 to null)
        return BarcodeProduct(
            barcode = code,
            name = name.trim(),
            brand = p.str("brands")?.split(',')?.map { it.trim() }?.firstOrNull { it.isNotEmpty() },
            quantityText = quantityText,
            unitSize = size,
            packCount = count,
            categories = (p["categories_tags"] as? JsonArray).tags().map(::readableTag),
            per100g = nutrients(p["nutriments"] as? JsonObject),
            allergens = (p["allergens_tags"] as? JsonArray).tags().mapNotNull { ALLERGENS[it] }.toSet(),
            imageUrl = p.str("image_front_small_url") ?: p.str("image_front_url") ?: p.str("image_url"),
            abv = ((p["nutriments"] as? JsonObject)?.get("alcohol_100g") as? JsonPrimitive)
                ?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }?.takeIf { it in 0.0..100.0 },
        )
    }

    private val PACK = Regex("""^\s*(\d+)\s*[x×*]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val AMOUNT = Regex("""(\d+(?:[.,]\d+)?)\s*([a-zA-Z][a-zA-Z .]*)""")

    /**
     * A pack size like "425 g", "15 oz (425 g)", "1 L", "33 cl" or "6 x 330 ml"
     * as (units in the pack, one unit's size). Null when it can't be read.
     */
    fun parseQuantity(text: String): Pair<Int, Quantity>? {
        val pack = PACK.find(text)
        val count = pack?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..200 } ?: 1
        val rest = pack?.groupValues?.get(2) ?: text
        for (m in AMOUNT.findAll(rest)) {
            val amount = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
            val raw = m.groupValues[2].trim().lowercase().removeSuffix(".")
            val (unit, k) = when (raw) {
                "cl" -> MeasureUnit.ML to 10.0
                "dl" -> MeasureUnit.ML to 100.0
                else -> (MeasureUnit.parse(raw) ?: MeasureUnit.parse(raw.split(' ').first()) ?: continue) to 1.0
            }
            if (unit.dimension == Dimension.COUNT || amount <= 0) continue
            return count to Quantity(amount * k, unit)
        }
        return null
    }

    private fun nutrients(n: JsonObject?): Nutrients? {
        n ?: return null
        fun v(k: String) = (n[k] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() }
        val kcal = v("energy-kcal_100g") ?: v("energy_100g")?.let { kj -> kj / 4.184 }
        val sodiumMg = v("sodium_100g")?.times(1000) ?: v("salt_100g")?.let { it * 1000 / 2.5 }
        if (kcal == null && v("proteins_100g") == null && v("fat_100g") == null && v("carbohydrates_100g") == null) return null
        return Nutrients.of(kcal, v("proteins_100g"), v("fat_100g"), v("carbohydrates_100g"), v("fiber_100g"), v("sugars_100g"), sodiumMg, v("saturated-fat_100g"))
    }

    private val ALLERGENS = mapOf(
        "en:milk" to FoodTrait.DAIRY, "en:eggs" to FoodTrait.EGG, "en:gluten" to FoodTrait.GLUTEN,
        "en:peanuts" to FoodTrait.PEANUT, "en:nuts" to FoodTrait.TREE_NUT, "en:soybeans" to FoodTrait.SOY,
        "en:sesame-seeds" to FoodTrait.SESAME, "en:fish" to FoodTrait.FISH, "en:crustaceans" to FoodTrait.SHELLFISH,
        "en:molluscs" to FoodTrait.SHELLFISH,
    )

    /** "en:canned-black-beans" → "Canned black beans". Tags in other languages keep their words. */
    private fun readableTag(tag: String): String =
        tag.substringAfter(':').replace('-', ' ').trim().replaceFirstChar { it.uppercase() }

    private fun JsonArray?.tags(): List<String> = this?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
}
