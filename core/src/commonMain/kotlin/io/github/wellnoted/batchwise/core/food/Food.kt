package io.github.wellnoted.batchwise.core.food

import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.Serializable

/**
 * Properties of a food that diets and allergens are defined against. A food
 * carries traits, and a diet is the set of traits it forbids.
 */
@Serializable
enum class FoodTrait {
    RED_MEAT, PORK, POULTRY, FISH, SHELLFISH, OTHER_ANIMAL, // gelatin, lard, animal rennet
    DAIRY, EGG, HONEY,
    GLUTEN, WHEAT, TREE_NUT, PEANUT, SOY, SESAME,
    ALCOHOL,
}

@Serializable
data class Food(
    val id: String,
    val name: String,
    val per100g: Nutrients,
    /** Grams per millilitre, used to convert volume to weight. */
    val densityGPerMl: Double? = null,
    /** Weight in grams of one count unit, keyed by [MeasureUnit.key], e.g. `item` → 50.0 for an egg. */
    val unitWeightsG: Map<String, Double> = emptyMap(),
    val traits: Set<FoodTrait> = emptySet(),
    val defaultRole: Role = Role.FLAVOR,
    val storeSection: String? = null,
    val fridgeDays: Int? = null,
    val freezerDays: Int? = null,
    val thawHours: Int? = null,
    val aliases: List<String> = emptyList(),
    val category: String? = null,
    val source: FoodSource? = null,
    /**
     * False when [traits] were inferred from the name and category (e.g. USDA
     * imports). The app must show such allergen info as unconfirmed until a
     * person reviews it.
     */
    val traitsVerified: Boolean = true,
) {
    /** Converts a quantity of this food to grams, or returns null if it can't be converted. */
    fun grams(q: Quantity): Double? = when (q.unit.dimension) {
        Dimension.MASS -> q.amount * q.unit.toBase
        Dimension.VOLUME -> densityGPerMl?.let { q.amount * q.unit.toBase * it }
        // No fallback between count units: a clove, a slice and a whole item weigh different amounts.
        Dimension.COUNT -> unitWeightsG[q.unit.key]?.let { q.amount * it }
    }

    /** Converts grams back to [unit], the inverse of [grams]. */
    fun amountIn(grams: Double, unit: MeasureUnit): Double? {
        val perUnit = grams(Quantity(1.0, unit)) ?: return null
        return if (perUnit == 0.0) null else grams / perUnit
    }

    fun nutrientsFor(grams: Double): Nutrients = per100g * (grams / 100.0)
}

@Serializable
data class FoodSource(
    /** "usda", "off" (Open Food Facts), "user" or "import". */
    val kind: String,
    val usdaFdcId: Long? = null,
    /** USDA data type, e.g. "foundation" or "sr_legacy". */
    val dataType: String? = null,
    val barcode: String? = null,
)

/** Looks up foods by id. Backed by SQLite in the app and server, and by a map in tests. */
fun interface FoodCatalog {
    fun food(id: String): Food?
}

class MapFoodCatalog(foods: Iterable<Food>) : FoodCatalog {
    private val byId = foods.associateBy { it.id }
    override fun food(id: String): Food? = byId[id]
}
