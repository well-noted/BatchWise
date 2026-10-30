package io.github.wellnoted.batchwise.core.scaling

import io.github.wellnoted.batchwise.core.macros.MacroTarget
import io.github.wellnoted.batchwise.core.nutrition.Nutrient
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.ResolveIssue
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

/** Whose nutrition numbers a portion is sized from. */
@Serializable
enum class NutritionBasis {
    /** Computed from linked ingredients. Only this can balance macros. */
    INGREDIENTS,

    /** The recipe's own per-serving numbers (e.g. from another app's export), scaling the whole recipe to kcal. */
    DECLARED,
}

/** Which numbers to trust for a recipe, and why. */
data class BasisChoice(val basis: NutritionBasis, val reason: String, val inDoubt: Boolean = false)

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
    val basis: BasisChoice = BasisChoice(NutritionBasis.INGREDIENTS, "all ingredients linked"),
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

    /** Above this gap between computed and stated kcal, one of them is wrong. */
    const val DISAGREEMENT = 0.25

    /** Stated kcal more than this far from what the stated macros imply is itself in doubt. */
    const val INCONSISTENT = 0.15

    /**
     * Picks the numbers to size portions from. Linked ingredients win when
     * they account for the recipe's stated calories (within [DISAGREEMENT]),
     * because only they can balance macros; an unlinked pinch of pepper
     * doesn't matter. When they fall short because lines aren't linked yet,
     * or disagree even though everything is linked, the stated per-serving
     * numbers are used, unless those don't add up themselves. A recipe with
     * no stated nutrition uses whatever is linked. Null means neither is usable.
     */
    fun chooseBasis(resolved: ResolvedRecipe): BasisChoice? {
        val declared = resolved.recipe.declaredNutritionPerServing?.takeIf { it.kcal > 0 }
        val linkedKcal = resolved.perServing.kcal
        val unlinked = resolved.warnings.count { it.issue != ResolveIssue.UNMEASURED }
        val deviation = resolved.declaredKcalDeviation
        val macrosKnown = declared != null && listOf(Nutrient.PROTEIN, Nutrient.CARBS, Nutrient.FAT).all(declared::isKnown)
        val consistent = declared == null || !macrosKnown || abs(declared.atwaterNetKcal / declared.kcal - 1) <= INCONSISTENT
        val pct = deviation?.let { "${(abs(it) * 100).toInt()}%" }
        val lines = "$unlinked ingredient${if (unlinked == 1) "" else "s"}"
        return when {
            declared == null ->
                if (linkedKcal > 0) BasisChoice(NutritionBasis.INGREDIENTS, if (unlinked == 0) "all ingredients linked" else "linked ingredients only; $lines not linked") else null
            linkedKcal > 0 && abs(deviation!!) <= DISAGREEMENT ->
                BasisChoice(NutritionBasis.INGREDIENTS, if (unlinked == 0) "all ingredients linked" else "linked ingredients match the stated calories; $lines not linked")
            // Unlinked lines can explain falling short, never overshooting.
            unlinked > 0 && deviation!! < 0 && consistent ->
                BasisChoice(NutritionBasis.DECLARED, "$lines not linked to foods, so the recipe's stated nutrition was used")
            consistent ->
                BasisChoice(NutritionBasis.DECLARED, "linked ingredients come to $pct off the recipe's stated calories, so the stated nutrition was used; check the ingredient links", inDoubt = true)
            linkedKcal > 0 && unlinked == 0 ->
                BasisChoice(NutritionBasis.INGREDIENTS, "the recipe's stated nutrition doesn't add up, so linked ingredients were used", inDoubt = true)
            else ->
                BasisChoice(NutritionBasis.DECLARED, "the recipe's stated calories don't match its stated macros, and $lines aren't linked; check both", inDoubt = true)
        }
    }

    fun solve(resolved: ResolvedRecipe, target: MacroTarget, options: SolverOptions = SolverOptions()): PortionSolution {
        val choice = chooseBasis(resolved)
            ?: throw IllegalArgumentException("recipe '${resolved.recipe.title}' has no resolvable energy")
        require(target.kcal >= 0) { "negative target" }
        if (choice.basis == NutritionBasis.DECLARED) {
            // One factor for every line, from the stated kcal. Macros keep the recipe's own ratios.
            val declared = resolved.recipe.declaredNutritionPerServing!!
            val s = target.kcal / declared.kcal
            return PortionSolution(resolved, target, ScalingMode.WHOLE, s, List(resolved.lines.size) { s }, declared * s, choice)
        }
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
        return PortionSolution(resolved, target, mode, s, multipliers, nutrients, choice)
    }

    /**
     * A portion that is [factor] times one serving of every line, not sized to
     * a target: a fixed share of the recipe ([factor] = share × the recipe's
     * servings). [target] is only what it's compared with. Its calories and
     * nutrients are the real ones for that much of the recipe.
     */
    fun fixed(resolved: ResolvedRecipe, factor: Double, target: MacroTarget): PortionSolution {
        require(factor > 0 && factor.isFinite()) { "a share of a recipe is more than 0" }
        val choice = chooseBasis(resolved)
            ?: throw IllegalArgumentException("recipe '${resolved.recipe.title}' has no resolvable energy")
        val nutrients = if (choice.basis == NutritionBasis.DECLARED) resolved.recipe.declaredNutritionPerServing!! * factor
        else Nutrients.sum(resolved.lines.map { it.nutrientsPerServing * factor })
        return PortionSolution(resolved, target, ScalingMode.WHOLE, factor, List(resolved.lines.size) { factor }, nutrients, choice)
    }

    /** The roles in this recipe that balancing can move. When empty, only whole scaling is possible. */
    fun balanceableRoles(resolved: ResolvedRecipe): Set<Role> =
        resolved.lines.filter { it.ingredient.role.balanceable && it.nutrientsPerServing.kcal > 0 }
            .map { it.ingredient.role }.toSet()
}
