package io.github.wellnoted.batchwise.core.units

import kotlinx.serialization.Serializable

enum class Dimension { MASS, VOLUME, COUNT }

/**
 * Units we understand. Mass converts to grams and volume to millilitres.
 * Count units need a per-food weight (see [io.github.wellnoted.batchwise.core.food.Food.unitWeightsG]).
 */
@Serializable
enum class MeasureUnit(
    val symbol: String,
    val dimension: Dimension,
    /** Grams (mass) or millilitres (volume) per unit. 1.0 for count units. */
    val toBase: Double,
    val aliases: List<String>,
) {
    G("g", Dimension.MASS, 1.0, listOf("g", "gram", "grams", "gr")),
    KG("kg", Dimension.MASS, 1000.0, listOf("kg", "kilogram", "kilograms")),
    MG("mg", Dimension.MASS, 0.001, listOf("mg", "milligram", "milligrams")),
    OZ("oz", Dimension.MASS, 28.349523125, listOf("oz", "ounce", "ounces")),
    LB("lb", Dimension.MASS, 453.59237, listOf("lb", "lbs", "pound", "pounds")),

    ML("ml", Dimension.VOLUME, 1.0, listOf("ml", "milliliter", "milliliters", "millilitre", "millilitres")),
    L("l", Dimension.VOLUME, 1000.0, listOf("l", "liter", "liters", "litre", "litres")),
    TSP("tsp", Dimension.VOLUME, 4.92892159375, listOf("tsp", "teaspoon", "teaspoons")),
    TBSP("tbsp", Dimension.VOLUME, 14.78676478125, listOf("tbsp", "tablespoon", "tablespoons", "tbs", "tbl")),
    CUP("cup", Dimension.VOLUME, 236.5882365, listOf("cup", "cups")),
    FL_OZ("fl oz", Dimension.VOLUME, 29.5735295625, listOf("fl oz", "floz", "fluid ounce", "fluid ounces")),

    ITEM("item", Dimension.COUNT, 1.0, listOf("item", "items", "whole", "each", "ea")),

    /** A cut piece. USDA weighs these separately from whole items. */
    PIECE("piece", Dimension.COUNT, 1.0, listOf("piece", "pieces", "pc", "pcs")),
    CLOVE("clove", Dimension.COUNT, 1.0, listOf("clove", "cloves")),
    SLICE("slice", Dimension.COUNT, 1.0, listOf("slice", "slices")),
    LEAF("leaf", Dimension.COUNT, 1.0, listOf("leaf", "leaves")),
    CAN("can", Dimension.COUNT, 1.0, listOf("can", "cans", "tin", "tins")),
    PINCH("pinch", Dimension.COUNT, 1.0, listOf("pinch", "pinches")),
    ;

    /** The key used in a food's unit-weight table. */
    val key: String get() = name.lowercase()

    companion object {
        private val byAlias: Map<String, MeasureUnit> =
            entries.flatMap { u -> u.aliases.map { it to u } }.toMap()

        /** Parses a unit string, an alias ("fl oz") or an enum name ("FL_OZ"). Returns null for blank input or an unknown unit. */
        fun parse(raw: String?): MeasureUnit? {
            if (raw == null) return null
            val s = raw.trim().lowercase().removeSuffix(".")
            if (s.isEmpty()) return null
            return byAlias[s] ?: entries.firstOrNull { it.name.equals(s, ignoreCase = true) }
        }
    }
}

@Serializable
data class Quantity(val amount: Double, val unit: MeasureUnit) {
    operator fun times(k: Double) = Quantity(amount * k, unit)
}

enum class UnitSystem { US, METRIC }
