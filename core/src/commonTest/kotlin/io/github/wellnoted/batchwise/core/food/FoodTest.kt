package io.github.wellnoted.batchwise.core.food

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.recipe.SubstitutionFeedback
import io.github.wellnoted.batchwise.core.recipe.Substitution
import io.github.wellnoted.batchwise.core.recipe.SubstitutionRanking
import io.github.wellnoted.batchwise.core.recipe.SubstitutionRating
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FoodTest {
    @Test
    fun parsesUnits() {
        assertEquals(MeasureUnit.TBSP, MeasureUnit.parse(" Tablespoons "))
        assertEquals(MeasureUnit.ITEM, MeasureUnit.parse("items"))
        assertEquals(MeasureUnit.CLOVE, MeasureUnit.parse("cloves"))
        assertEquals(MeasureUnit.OZ, MeasureUnit.parse("oz."))
        assertNull(MeasureUnit.parse(""))
        assertNull(MeasureUnit.parse("handful"))
    }

    @Test
    fun convertsToGrams() {
        assertEquals(27.3, Fixtures.oil.grams(Quantity(30.0, MeasureUnit.ML))!!, 1e-9)
        assertEquals(100.0, Fixtures.egg.grams(Quantity(2.0, MeasureUnit.ITEM))!!, 1e-9)
        assertEquals(453.59237, Fixtures.chicken.grams(Quantity(1.0, MeasureUnit.LB))!!, 1e-9)
        assertNull(Fixtures.chicken.grams(Quantity(1.0, MeasureUnit.CUP))) // no density
        assertNull(Fixtures.chicken.grams(Quantity(1.0, MeasureUnit.ITEM))) // no unit weight
        assertEquals(3.0, Fixtures.egg.amountIn(150.0, MeasureUnit.ITEM)!!, 1e-9)
    }

    @Test
    fun ranksSubstitutionsByFeedback() {
        val a = Substitution("a", "greek_yogurt", "coconut_yogurt")
        val b = Substitution("b", "greek_yogurt", "soy_yogurt")
        val c = Substitution("c", "greek_yogurt", "cashew_cream")
        val feedback = listOf(
            SubstitutionFeedback("a", SubstitutionRating.FAILED, by = "thomas"),
            SubstitutionFeedback("b", SubstitutionRating.WORKED, by = "ande"),
            SubstitutionFeedback("b", SubstitutionRating.WORKED, by = "agent:planner"),
        )
        assertEquals(listOf("b", "c", "a"), SubstitutionRanking.rank(listOf(a, b, c), feedback).map { it.id })
    }
}
