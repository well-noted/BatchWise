package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.math.ceil

/**
 * How many packages of a product a shopping-list line needs. [packages] is null
 * when it can't be told; [uncertain] then says why, and carts send 1 and flag the line.
 */
data class PackageCount(val packages: Int?, val uncertain: String? = null) {
    companion object {
        private const val EPS = 1e-9

        /**
         * [need] is what's still to buy (after inventory), [pack] is one package
         * ("12 ITEM", "2.5 LB", "6 ITEM" for a multipack). Rounds up. Same-dimension
         * units convert directly; across dimensions it goes through [food]'s density
         * or unit weights. Nothing needed is 0 packages.
         */
        fun of(need: Quantity, pack: Quantity, food: Food? = null): PackageCount {
            if (need.amount <= EPS) return PackageCount(0)
            if (pack.amount <= 0) return PackageCount(null, "the product's package size isn't known")
            val ratio = ratio(need, pack, food)
                ?: return PackageCount(
                    null,
                    "can't compare the amount needed (${need.unit.key}) with the package size (${pack.unit.key})" +
                        if (food == null) "; the food isn't known" else "; set the food's weights or the product's size",
                )
            return PackageCount(ceil(ratio - 1e-6).toInt().coerceAtLeast(1))
        }

        private fun ratio(need: Quantity, pack: Quantity, food: Food?): Double? {
            if (need.unit == pack.unit) return need.amount / pack.amount
            if (need.unit.dimension == pack.unit.dimension && need.unit.dimension != Dimension.COUNT) {
                return need.amount * need.unit.toBase / (pack.amount * pack.unit.toBase)
            }
            val n = food?.grams(need) ?: return null
            val p = food.grams(pack)?.takeIf { it > 0 } ?: return null
            return n / p
        }
    }
}
