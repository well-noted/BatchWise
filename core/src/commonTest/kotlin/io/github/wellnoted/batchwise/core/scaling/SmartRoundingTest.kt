package io.github.wellnoted.batchwise.core.scaling

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.recipe.ResolvedRecipe
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.units.MeasureUnit.*
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmartRoundingTest {
    @Test
    fun roundsToPracticalSteps() {
        assertEquals(1.0, SmartRounding.round(0.83, ITEM, Role.PROTEIN))
        assertEquals(1.5, SmartRounding.round(1.3, ITEM, Role.PROTEIN))
        assertEquals(4.0, SmartRounding.round(3.6, ITEM, Role.PROTEIN))
        assertEquals(150.0, SmartRounding.round(147.0, G, Role.PROTEIN))
        assertEquals(3.0, SmartRounding.round(3.2, G, Role.FLAVOR))
        assertEquals(0.25, SmartRounding.round(0.3, TSP, Role.FLAVOR))
        assertEquals(1.0, SmartRounding.round(1.1, CLOVE, Role.FLAVOR))
    }

    @Test
    fun neverRoundsAnIngredientAway() {
        assertEquals(0.125, SmartRounding.round(0.04, TSP, Role.FLAVOR))
        assertEquals(1.0, SmartRounding.round(0.2, CLOVE, Role.FLAVOR))
    }

    @Test
    fun preciseModeKeepsRawAmounts() {
        val r = ResolvedRecipe.resolve(Fixtures.bowl, Fixtures.catalog)
        val s = PortionSolver.solve(r, MacroProfile.HIGH_PROTEIN.target(700.0))
        val precise = s.rounded(precise = true)
        assertEquals(s.quantities()[0]!!, precise.lines[0].quantity!!.amount, 1e-9)
        assertEquals(s.nutrients.kcal, precise.nutrients.kcal, 1e-6)

        val rounded = s.rounded()
        assertEquals(0.0, rounded.lines[0].quantity!!.amount % 5.0, 1e-9)
        assertTrue(abs(rounded.nutrients.kcal - s.nutrients.kcal) / s.nutrients.kcal < 0.03)
        assertEquals(null, rounded.lines[5].quantity) // "to taste" is left alone
    }

    @Test
    fun formatsKitchenAmounts() {
        assertEquals("1½ tsp", AmountFormat.format(Quantity(1.5, TSP)))
        assertEquals("¼ tsp", AmountFormat.format(Quantity(0.25, TSP)))
        assertEquals("2", AmountFormat.format(Quantity(2.0, ITEM)))
        assertEquals("250 g", AmountFormat.format(Quantity(250.0, G)))
        assertEquals("2.5 g", AmountFormat.format(Quantity(2.5, G)))
        assertEquals("2 cloves", AmountFormat.format(Quantity(2.0, CLOVE)))
        assertEquals("1 cup", AmountFormat.format(Quantity(1.0, CUP)))
        assertEquals("3 leaves", AmountFormat.format(Quantity(3.0, LEAF)))
    }
}
