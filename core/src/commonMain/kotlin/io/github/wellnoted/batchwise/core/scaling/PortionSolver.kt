package io.github.wellnoted.batchwise.core.scaling

import io.github.wellnoted.batchwise.core.macros.MacroTarget
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.recipe.Role
import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
enum class ScalingMode {
    /** Scale everything by one factor to hit kcal. The recipe keeps its own macro split. */
    WHOLE,

    /** Scale ingredient roles independently to approach the P/C/F target within bounds. */
    BALANCED,
}

@Serializable
data class SolverOptions(
    val mode: ScalingMode = ScalingMode.BALANCED,
    /** Weight of the kcal error relative to each macro's error. */
    val kcalWeight: Double = 2.0,
    val proteinWeight: Double = 1.0,
    val carbsWeight: Double = 1.0,
    val fatWeight: Double = 1.0,
    /**
     * Pull toward the plain whole-recipe scale. This keeps dishes recognisable
     * and makes the answer unique when roles overlap. 0 disables it.
     */
    val regularization: Double = 0.05,
)

/**
 * The portion one person gets at one occasion.
 *
 * @property multipliers per recipe line: how many base servings' worth of
 *   that ingredient this portion contains.
 */
data class PortionSolution(
    val resolved: ResolvedRecipe,
    val target: MacroTarget,
    val mode: ScalingMode,
    /** The whole-recipe scale that hits kcal: target kcal ÷ base kcal per serving. */
    val scale: Double,
    val multipliers: List<Double>,
    val nutrients: Nutrients,
) {
    val kcalError: Double get() = if (target.kcal == 0.0) 0.0 else (nutrients.kcal - target.kcal) / target.kcal
    val proteinDiffG: Double get() = nutrients.proteinG - target.proteinG
    val carbsDiffG: Double get() = nutrients.carbsTotalG - target.carbsG
    val fatDiffG: Double get() = nutrients.fatG - target.fatG

    /** Grams of each line in this portion, or null for unmeasured lines. */
    fun grams(): List<Double?> = resolved.lines.mapIndexed { i, l -> l.gramsPerServing?.let { it * multipliers[i] } }

    /** Each line's quantity in its original unit (scaled), or null for unmeasured lines. */
    fun quantities(): List<Double?> = resolved.lines.mapIndexed { i, l ->
        l.ingredient.quantity?.let { it / resolved.recipe.servings * multipliers[i] }
    }
}

/**
 * Solves for per-role multipliers that bring a portion as close as possible
 * to a kcal and macro target.
 *
 * This is a box-constrained least-squares problem with at most a handful of
 * variables (one per role, plus any ingredient with its own bounds), solved
 * deterministically by cyclic coordinate descent. The objective is convex, so
 * it reaches the global optimum. All errors are measured in energy as a
 * fraction of target kcal, so a missed 10 g of fat weighs more than a missed
 * 10 g of protein, just as it would on a label.
 */
object PortionSolver {

    fun solve(resolved: ResolvedRecipe, target: MacroTarget, options: SolverOptions = SolverOptions()): PortionSolution {
        val base = resolved.perServing
        require(base.kcal > 0) { "recipe '${resolved.recipe.title}' has no resolvable energy" }
        require(target.kcal >= 0) { "negative target" }
        val s = target.kcal / base.kcal
        val lines = resolved.lines

        // Group lines into variables: by role, or alone when an ingredient has its own bounds.
        val groupOf = IntArray(lines.size) { -1 }
        val groupKeys = mutableListOf<String>()
        val groupBounds = mutableListOf<Pair<Double, Double>>()
        if (options.mode == ScalingMode.BALANCED) {
            lines.forEachIndexed { i, l ->
                val ing = l.ingredient
                if (!ing.role.balanceable || l.nutrientsPerServing.kcal <= 0) return@forEachIndexed
                val key = if (ing.bounds != null) "line:$i" else "role:${ing.role}"
                var g = groupKeys.indexOf(key)
                if (g < 0) {
                    g = groupKeys.size
                    groupKeys += key
                    val b = ing.effectiveBounds
                    groupBounds += (b.min * s) to (b.max * s)
                }
                groupOf[i] = g
            }
        }

        val x = DoubleArray(groupKeys.size) { s }
        if (groupKeys.isNotEmpty() && target.kcal > 0) {
            val kt = target.kcal
            fun vec(n: Nutrients) = doubleArrayOf(n.kcal / kt, 4 * n.proteinG / kt, 4 * n.carbsTotalG / kt, 9 * n.fatG / kt)
            val w = doubleArrayOf(options.kcalWeight, options.proteinWeight, options.carbsWeight, options.fatWeight)
            val t = doubleArrayOf(1.0, 4 * target.proteinG / kt, 4 * target.carbsG / kt, 9 * target.fatG / kt)

            val cols = Array(groupKeys.size) { DoubleArray(4) }
            val fixed = DoubleArray(4)
            lines.forEachIndexed { i, l ->
                val v = vec(l.nutrientsPerServing)
                val g = groupOf[i]
                for (k in 0..3) if (g >= 0) cols[g][k] += v[k] else fixed[k] += s * v[k]
            }
            // Residual r = A·x + fixed − t
            val r = DoubleArray(4) { k -> fixed[k] - t[k] + cols.indices.sumOf { j -> cols[j][k] * x[j] } }
            val reg = DoubleArray(cols.size) { j -> options.regularization * cols[j][0] * cols[j][0] }

            for (iteration in 0 until 2000) {
                var maxStep = 0.0
                for (j in cols.indices) {
                    var grad = reg[j] * (x[j] - s)
                    var hess = reg[j]
                    for (k in 0..3) {
                        grad += w[k] * cols[j][k] * r[k]
                        hess += w[k] * cols[j][k] * cols[j][k]
                    }
                    if (hess <= 0) continue
                    val (lo, hi) = groupBounds[j]
                    val next = (x[j] - grad / hess).coerceIn(lo, hi)
                    val step = next - x[j]
                    if (step != 0.0) {
                        for (k in 0..3) r[k] += cols[j][k] * step
                        x[j] = next
                        maxStep = maxOf(maxStep, abs(step))
                    }
                }
                if (maxStep < 1e-12) break
            }
        }

        val multipliers = List(lines.size) { i -> if (groupOf[i] >= 0) x[groupOf[i]] else s }
        val nutrients = Nutrients.sum(lines.mapIndexed { i, l -> l.nutrientsPerServing * multipliers[i] })
        val mode = if (groupKeys.isEmpty()) ScalingMode.WHOLE else options.mode
        return PortionSolution(resolved, target, mode, s, multipliers, nutrients)
    }

    /** The roles in this recipe that balancing can move. When empty, only whole scaling is possible. */
    fun balanceableRoles(resolved: ResolvedRecipe): Set<Role> =
        resolved.lines.filter { it.ingredient.role.balanceable && it.nutrientsPerServing.kcal > 0 }
            .map { it.ingredient.role }.toSet()
}
