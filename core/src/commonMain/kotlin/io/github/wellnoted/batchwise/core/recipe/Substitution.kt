package io.github.wellnoted.batchwise.core.recipe

import kotlinx.serialization.Serializable

/** "Use [toFoodId] instead of [fromFoodId]", at [ratio] grams per gram of the original. */
@Serializable
data class Substitution(
    val id: String,
    val fromFoodId: String,
    val toFoodId: String,
    val ratio: Double = 1.0,
    /** Where it applies, e.g. "baking" or "savory". Null means anywhere. */
    val context: String? = null,
    /** Ids of [io.github.wellnoted.batchwise.core.food.DietRule]s this swap helps satisfy. */
    val satisfies: Set<String> = emptySet(),
    val notes: String? = null,
)

@Serializable
enum class SubstitutionRating(val score: Int) { WORKED(1), MEH(0), FAILED(-1) }

@Serializable
data class SubstitutionFeedback(
    val substitutionId: String,
    val rating: SubstitutionRating,
    val recipeId: String? = null,
    /** A person id or an agent id. */
    val by: String,
    val note: String? = null,
)

/** Ranks substitutions by feedback, with a light prior so new swaps aren't buried. */
object SubstitutionRanking {
    fun score(feedback: List<SubstitutionFeedback>, prior: Double = 0.5, priorWeight: Double = 2.0): Double {
        // Map the ratings to 0..1 and take the Bayesian average.
        val sum = feedback.sumOf { (it.rating.score + 1) / 2.0 }
        return (sum + prior * priorWeight) / (feedback.size + priorWeight)
    }

    fun rank(candidates: List<Substitution>, feedback: List<SubstitutionFeedback>): List<Substitution> {
        val byId = feedback.groupBy { it.substitutionId }
        return candidates.sortedByDescending { score(byId[it.id].orEmpty()) }
    }
}
