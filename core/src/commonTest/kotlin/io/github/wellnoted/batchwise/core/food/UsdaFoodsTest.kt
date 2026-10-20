package io.github.wellnoted.batchwise.core.food

import io.github.wellnoted.batchwise.core.nutrition.Nutrient
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UsdaFoodsTest {
    private fun row(id: Long, name: String, category: String?, kcal: Double?, p: Double?, f: Double?, c: Double?, fiber: Double? = 0.0) =
        UsdaFoodRow(id, name, "sr_legacy", category, kcal, p, f, c, fiber, null, 10.0, null)

    @Test
    fun buildsDensityAndUnitWeightsFromPortions() {
        val onion = UsdaFoods.toFood(
            row(1, "Onions, raw", "Vegetables and Vegetable Products", 40.0, 1.1, 0.1, 9.3, 1.7),
            listOf(
                UsdaPortionRow(1, "cup", 1.0, 160.0, "chopped"),
                UsdaPortionRow(1, "tbsp", 1.0, 10.0, "chopped"),
                UsdaPortionRow(1, "item", 1.0, 150.0, "large"),
                UsdaPortionRow(1, "item", 1.0, 110.0, "medium (2-1/2\" dia)"),
                UsdaPortionRow(1, "slice", 1.0, 14.0, null),
                UsdaPortionRow(1, "serving", 1.0, 85.0, null), // unknown unit, ignored
            ),
        )
        assertEquals("usda:1", onion.id)
        assertEquals(1L, onion.source?.usdaFdcId)
        assertEquals(110.0, onion.unitWeightsG["item"]) // "medium" preferred for whole items
        assertEquals(14.0, onion.unitWeightsG["slice"])
        // Median of 160/236.6 and 10/14.8.
        assertEquals((160.0 / 236.5882365 + 10.0 / 14.78676478125) / 2, onion.densityGPerMl!!, 1e-9)
        assertEquals(220.0, onion.grams(Quantity(2.0, MeasureUnit.ITEM)))
        assertNull(onion.grams(Quantity(1.0, MeasureUnit.CLOVE)))
        assertEquals(Role.VEG, onion.defaultRole)
        assertFalse(onion.traitsVerified)
    }

    @Test
    fun missingNutrientsAreUnknownNotZero() {
        val f = UsdaFoods.toFood(row(2, "Mystery food", null, 100.0, 5.0, 5.0, 10.0, fiber = null), emptyList())
        assertEquals(setOf(Nutrient.FIBER, Nutrient.SUGAR, Nutrient.SAT_FAT), f.per100g.missing)
        val total = f.nutrientsFor(50.0) + Nutrients(kcal = 10.0, fiberG = 2.0)
        assertFalse(total.isKnown(Nutrient.FIBER), "unknown fiber stays unknown through sums")
        assertTrue(total.isKnown(Nutrient.KCAL))
    }

    @Test
    fun guessesRoles() {
        assertEquals(Role.PROTEIN, UsdaFoods.guessRole(Nutrients(kcal = 120.0, proteinG = 22.5, fatG = 2.6), "Poultry Products"))
        assertEquals(Role.CARB, UsdaFoods.guessRole(Nutrients(kcal = 130.0, proteinG = 2.7, fatG = 0.3, carbsTotalG = 28.2), "Cereal Grains and Pasta"))
        assertEquals(Role.FAT, UsdaFoods.guessRole(Nutrients(kcal = 884.0, fatG = 100.0), "Fats and Oils"))
        assertEquals(Role.FLAVOR, UsdaFoods.guessRole(Nutrients(kcal = 282.0, proteinG = 14.0, fatG = 13.0, carbsTotalG = 54.0), "Spices and Herbs"))
    }

    @Test
    fun infersAllergenTraits() {
        fun t(name: String, cat: String? = null) = UsdaFoods.inferTraits(name, cat)
        assertEquals(setOf(FoodTrait.POULTRY), t("Chicken, broilers or fryers, breast, raw", "Poultry Products"))
        assertTrue(FoodTrait.SHELLFISH in t("Crustaceans, shrimp, raw", "Finfish and Shellfish Products"))
        assertTrue(FoodTrait.FISH in t("Fish, salmon, Atlantic, raw", "Finfish and Shellfish Products"))
        assertTrue(FoodTrait.DAIRY in t("Yogurt, Greek, plain, nonfat", "Dairy and Egg Products"))
        assertEquals(setOf(FoodTrait.EGG), t("Egg, whole, raw, fresh", "Dairy and Egg Products"))
        assertEquals(setOf(FoodTrait.PEANUT), t("Peanut butter, smooth style"))
        assertEquals(setOf(FoodTrait.TREE_NUT), t("Nuts, almond butter, plain"))
        assertTrue(FoodTrait.GLUTEN in t("Bread, rye"))
        assertFalse(FoodTrait.GLUTEN in t("Rice flour, white"))
        assertEquals(emptySet(), t("Eggplant, raw"))
        assertTrue(FoodTrait.SOY in t("Tofu, raw, firm"))
    }

    @Test
    fun pieceIsItsOwnUnit() {
        assertEquals(MeasureUnit.PIECE, MeasureUnit.parse("pieces"))
        assertEquals(MeasureUnit.ITEM, MeasureUnit.parse("whole"))
    }
}
