package io.github.wellnoted.batchwise.core.cooking

/**
 * Splits a cooked batch by weight, the way you portion food that's already made:
 * weigh the pot, then each person's containers get their share of it.
 */
object CookedSplit {
    /** One person's claim on the batch: [containers] portions, each worth [weight] (kcal, or any common unit). */
    data class Share(val personId: String, val containers: Int, val weight: Double)

    data class Portion(val personId: String, val containers: Int, val perPortionGrams: Double, val totalGrams: Double)

    fun split(cookedGrams: Double, shares: List<Share>): List<Portion> {
        val total = shares.sumOf { it.weight * it.containers }
        if (cookedGrams <= 0 || total <= 0) return emptyList()
        return shares.map { s ->
            val mine = cookedGrams * s.weight * s.containers / total
            Portion(s.personId, s.containers, mine / s.containers, mine)
        }
    }
}
