package io.github.wellnoted.batchwise.core.scaling

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.recipe.ResolveIssue
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.ScaleBounds
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PortionSolverTest {
    private val resolved = ResolvedRecipe.resolve(Fixtures.bowl, Fixtures.catalog)

    private fun macroError(s: PortionSolution) =
        (4 * s.proteinDiffG).pow(2) + (4 * s.carbsDiffG).pow(2) + (9 * s.fatDiffG).pow(2)

    @Test
    fun resolvesPerServingNutritionAndWarnsOnUnmatched() {
        val n = resolved.perServing
        assertEquals(534.0, n.kcal, 2.0)
        assertEquals(41.95, n.proteinG, 0.1)
        assertEquals(listOf(ResolveIssue.UNMATCHED_FOOD), resolved.warnings.map { it.issue })
    }

    @Test
    fun wholeScalingHitsKcalAndKeepsSplit() {
        val target = MacroProfile.HIGH_PROTEIN.target(700.0)
        val s = PortionSolver.solve(resolved, target, SolverOptions(mode = ScalingMode.WHOLE))
        assertEquals(ScalingMode.WHOLE, s.mode)
        assertEquals(700.0, s.nutrients.kcal, 1e-6)
        assertTrue(s.multipliers.all { abs(it - s.scale) < 1e-12 })
        // The split is unchanged, so protein stays near 31%, short of the 40% target.
        assertEquals(0.31, s.nutrients.proteinG * 4 / s.nutrients.kcal, 0.01)
    }

    @Test
    fun balancingMovesTowardTargetSplitWithinBounds() {
        val target = MacroProfile.HIGH_PROTEIN.target(700.0)
        val whole = PortionSolver.solve(resolved, target, SolverOptions(mode = ScalingMode.WHOLE))
        val balanced = PortionSolver.solve(resolved, target)

        assertEquals(ScalingMode.BALANCED, balanced.mode)
        assertTrue(abs(balanced.kcalError) < 0.02, "kcal error ${balanced.kcalError}")
        assertTrue(macroError(balanced) < macroError(whole) * 0.25, "balancing should cut macro error substantially")
        assertTrue(abs(balanced.proteinDiffG) < abs(whole.proteinDiffG))

        resolved.lines.forEachIndexed { i, l ->
            val b = l.ingredient.effectiveBounds
            val m = balanced.multipliers[i]
            assertTrue(m >= b.min * balanced.scale - 1e-9 && m <= b.max * balanced.scale + 1e-9, "line $i out of bounds: $m")
        }
        // Flavor follows the dish.
        assertEquals(balanced.scale, balanced.multipliers[4], 1e-12)
        // More chicken, less rice than whole scaling.
        assertTrue(balanced.multipliers[0] > balanced.scale)
        assertTrue(balanced.multipliers[1] < balanced.scale)
    }

    @Test
    fun unreachableTargetStaysBoundedAndFinite() {
        val keto = MacroProfile.KETO.target(600.0)
        val s = PortionSolver.solve(resolved, keto)
        assertTrue(s.multipliers.all { it.isFinite() && it >= 0 })
        // Fat maxes out at its ceiling, and carbs drop well below whole scaling.
        assertEquals(Role.FAT.defaultBounds.max * s.scale, s.multipliers[2], 1e-9)
        val whole = PortionSolver.solve(resolved, keto, SolverOptions(mode = ScalingMode.WHOLE))
        assertTrue(s.nutrients.carbsTotalG < whole.nutrients.carbsTotalG * 0.5)
    }

    @Test
    fun ingredientBoundsOverrideMakesItsOwnVariable() {
        val locked = Fixtures.bowl.copy(
            ingredients = Fixtures.bowl.ingredients.mapIndexed { i, ing ->
                if (i == 0) ing.copy(bounds = ScaleBounds(1.0, 1.0)) else ing
            },
        )
        val r = ResolvedRecipe.resolve(locked, Fixtures.catalog)
        val s = PortionSolver.solve(r, MacroProfile.HIGH_PROTEIN.target(700.0))
        assertEquals(s.scale, s.multipliers[0], 1e-12)
    }

    @Test
    fun recipeWithoutRolesFallsBackToWhole() {
        val flat = Fixtures.bowl.copy(ingredients = Fixtures.bowl.ingredients.map { it.copy(role = Role.FLAVOR) })
        val s = PortionSolver.solve(ResolvedRecipe.resolve(flat, Fixtures.catalog), MacroProfile.BALANCED.target(500.0))
        assertEquals(ScalingMode.WHOLE, s.mode)
        assertEquals(500.0, s.nutrients.kcal, 1e-6)
    }

    @Test
    fun rejectsRecipeWithNoEnergy() {
        val empty = Fixtures.bowl.copy(ingredients = Fixtures.bowl.ingredients.takeLast(2))
        assertFailsWith<IllegalArgumentException> {
            PortionSolver.solve(ResolvedRecipe.resolve(empty, Fixtures.catalog), MacroProfile.BALANCED.target(500.0))
        }
    }

    @Test
    fun batchPlanSumsEveryonesContainers() {
        val thomas = PortionSolver.solve(resolved, MacroProfile.HIGH_PROTEIN.target(660.0))
        val ande = PortionSolver.solve(resolved, MacroProfile.BALANCED.target(480.0))
        val plan = BatchPlan.of(listOf(PersonPortions("thomas", thomas, 3), PersonPortions("ande", ande, 2)), precise = true)
        assertEquals(5, plan.containerCount)
        val expectedChicken = thomas.grams()[0]!! * 3 + ande.grams()[0]!! * 2
        assertEquals(expectedChicken, plan.lines[0].totalGrams!!, 1e-6)
        assertEquals(null, plan.lines[5].total)
    }

    @Test
    fun batchPlanCountsWhatSomeoneHadInsteadOfTheSolvedLine() {
        val s = PortionSolver.solve(resolved, MacroProfile.HIGH_PROTEIN.target(660.0))
        val grams = io.github.wellnoted.batchwise.core.units.Quantity(100.0, io.github.wellnoted.batchwise.core.units.MeasureUnit.G)
        val plain = BatchPlan.of(listOf(PersonPortions("thomas", s, 1)), precise = true)
        val set = BatchPlan.of(listOf(PersonPortions("thomas", s, 1, 1.0, mapOf("0" to grams))), precise = true)
        assertEquals(100.0, set.lines[0].totalGrams!!, 1e-6)
        assertEquals(plain.lines[1].totalGrams!!, set.lines[1].totalGrams!!, 1e-6)
        val half = BatchPlan.of(listOf(PersonPortions("thomas", s, 1, 0.5)), precise = true)
        assertEquals(plain.lines[1].totalGrams!! / 2, half.lines[1].totalGrams!!, 1e-6)
    }

    // ---- Stated nutrition (e.g. per-serving numbers from another app's export) ----

    private fun stated(kcal: Double, p: Double, c: Double, f: Double) =
        io.github.wellnoted.batchwise.core.nutrition.Nutrients(kcal = kcal, proteinG = p, carbsTotalG = c, fatG = f)

    @Test
    fun statedNutritionScalesAWholeRecipeWithNoLinks() {
        val unlinked = Fixtures.bowl.copy(
            ingredients = Fixtures.bowl.ingredients.map { it.copy(foodId = null) },
            declaredNutritionPerServing = stated(500.0, 40.0, 50.0, 15.5),
        )
        val s = PortionSolver.solve(ResolvedRecipe.resolve(unlinked, Fixtures.catalog), MacroProfile.HIGH_PROTEIN.target(750.0))
        assertEquals(NutritionBasis.DECLARED, s.basis.basis)
        assertTrue(!s.basis.inDoubt)
        assertEquals(1.5, s.scale, 1e-9)
        assertTrue(s.multipliers.all { it == 1.5 })
        assertEquals(60.0, s.nutrients.proteinG, 1e-9, "macros keep the recipe's ratio")
        // 600 g of chicken for 4 servings, 1.5 servings' worth: 225 g.
        assertEquals(225.0, s.quantities()[0]!!, 1e-9)
        assertEquals(1500.0, s.rounded(servings = 2.0).nutrients.kcal, 1e-9)
    }

    @Test
    fun linkedIngredientsWinWhenTheyMatchTheStatedCalories() {
        // The bowl's pepper isn't linked, but that doesn't move calories.
        val bowl = Fixtures.bowl.copy(declaredNutritionPerServing = stated(540.0, 42.0, 62.0, 12.0))
        val s = PortionSolver.solve(ResolvedRecipe.resolve(bowl, Fixtures.catalog), MacroProfile.HIGH_PROTEIN.target(700.0))
        assertEquals(NutritionBasis.INGREDIENTS, s.basis.basis)
        assertEquals(ScalingMode.BALANCED, s.mode)
    }

    @Test
    fun disagreementIsFlaggedAndTheTrustworthySideUsed() {
        val target = MacroProfile.HIGH_PROTEIN.target(700.0)
        // Everything that matters is linked, yet it comes to 534 kcal against a stated 350: a bad link is likely.
        val off = Fixtures.bowl.copy(declaredNutritionPerServing = stated(350.0, 30.0, 35.0, 10.0))
        val a = PortionSolver.solve(ResolvedRecipe.resolve(off, Fixtures.catalog), target)
        assertEquals(NutritionBasis.DECLARED, a.basis.basis)
        assertTrue(a.basis.inDoubt && a.basis.reason.contains("52% off"), a.basis.reason)

        // Stated numbers that don't add up themselves (350 kcal from 90 g protein): keep the links, but say so.
        val allLinked = Fixtures.bowl.copy(
            ingredients = Fixtures.bowl.ingredients.filter { it.foodId != null },
            declaredNutritionPerServing = stated(350.0, 90.0, 35.0, 10.0),
        )
        val b = PortionSolver.solve(ResolvedRecipe.resolve(allLinked, Fixtures.catalog), target)
        assertEquals(NutritionBasis.INGREDIENTS, b.basis.basis)
        assertTrue(b.basis.inDoubt)
    }

    @Test
    fun aLinkedFoodWithUnknownCaloriesCountsAsUnlinked() {
        val noLabel = io.github.wellnoted.batchwise.core.food.Food("paste", "Curry paste", io.github.wellnoted.batchwise.core.nutrition.Nutrients.of(null, null, null, null))
        val catalog = io.github.wellnoted.batchwise.core.food.MapFoodCatalog(listOf(Fixtures.chicken, Fixtures.rice, noLabel))
        val bowl = Fixtures.bowl.copy(
            ingredients = Fixtures.bowl.ingredients.map { if (it.foodId == null) it else it.copy(foodId = "paste") },
            declaredNutritionPerServing = stated(500.0, 40.0, 50.0, 15.5),
        )
        val resolved = ResolvedRecipe.resolve(bowl, catalog)
        assertTrue(resolved.warnings.any { it.issue == ResolveIssue.NO_NUTRITION })
        assertEquals(NutritionBasis.DECLARED, PortionSolver.chooseBasis(resolved)!!.basis)
    }
}

