package io.github.wellnoted.batchwise.core.importing.appexport

import io.github.wellnoted.batchwise.core.recipe.Recipe

enum class VariantKind {
    /** Same ingredients, different quantities. A size or calorie variant, which our scaling makes redundant. */
    SIZE,

    /** One-to-one ingredient swaps, e.g. dairy-free. Mined for substitutions. */
    DIET,

    /** Too different to pair up. Keep as its own recipe. */
    DIFFERENT,
}

/** Recipes sharing a title: one canonical recipe plus its pre-baked variants, each classified. */
data class VariantGroup(val canonical: Recipe, val variants: List<Recipe>) {
    val kinds: Map<String, VariantKind> = variants.associate { it.id to DietVariantGrouper.classify(canonical, it) }

    fun variantsOf(kind: VariantKind) = variants.filter { kinds[it.id] == kind }
}

/** A swap observed between a canonical recipe and a variant, such as Greek yogurt → coconut yogurt. */
data class SubstitutionCandidate(
    val from: String,
    val to: String,
    val occurrences: Int,
    /** Per-serving quantity ratios (to ÷ from), where both used the same unit. */
    val ratios: List<Double>,
)

/**
 * The other app's export ships each diet version of a recipe as its own record. This groups
 * them back into one recipe and mines the swaps, so diets can transform
 * recipes rather than gate them.
 */
object DietVariantGrouper {

    fun group(recipes: List<Recipe>): List<VariantGroup> =
        recipes.groupBy { normalize(it.title) }.values
            .filter { it.size > 1 }
            .map { members ->
                val sorted = members.sortedBy { it.source.externalId?.toLongOrNull() ?: Long.MAX_VALUE }
                VariantGroup(sorted.first(), sorted.drop(1))
            }

    fun classify(canonical: Recipe, variant: Recipe): VariantKind {
        val a = canonical.ingredients.map { normalize(it.name) }.toSet()
        val b = variant.ingredients.map { normalize(it.name) }.toSet()
        val removed = (a - b).size
        val added = (b - a).size
        return when {
            removed == 0 && added == 0 -> VariantKind.SIZE
            removed == added -> VariantKind.DIET
            else -> VariantKind.DIFFERENT
        }
    }

    fun mineSubstitutions(groups: List<VariantGroup>): List<SubstitutionCandidate> {
        val found = linkedMapOf<Pair<String, String>, MutableList<Double>>()
        val counts = linkedMapOf<Pair<String, String>, Int>()
        for (g in groups) for (v in g.variantsOf(VariantKind.DIET)) {
            val a = g.canonical.ingredients
            val b = v.ingredients
            val aNames = a.map { normalize(it.name) }.toSet()
            val bNames = b.map { normalize(it.name) }.toSet()
            val removed = a.filter { normalize(it.name) !in bNames }
            val added = b.filter { normalize(it.name) !in aNames }
            removed.zip(added).forEach { (from, to) ->
                val key = from.name.trim() to to.name.trim()
                counts[key] = (counts[key] ?: 0) + 1
                val ratios = found.getOrPut(key) { mutableListOf() }
                val fq = from.quantity
                val tq = to.quantity
                if (fq != null && tq != null && fq > 0 && from.unit == to.unit) {
                    ratios += (tq / v.servings) / (fq / g.canonical.servings)
                }
            }
        }
        return counts.map { (k, n) -> SubstitutionCandidate(k.first, k.second, n, found[k].orEmpty()) }
            .sortedByDescending { it.occurrences }
    }

    private fun normalize(s: String) = s.trim().lowercase().replace(Regex("\\s+"), " ")
}
