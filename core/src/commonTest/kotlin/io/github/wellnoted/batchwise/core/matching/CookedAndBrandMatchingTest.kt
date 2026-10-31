package io.github.wellnoted.batchwise.core.matching

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The cooked and brand-locked foods the household saw routed to stores as if they were products. */
class CookedAndBrandMatchingTest {
    private var next = 0
    private fun f(name: String, category: String = "Cereal Grains and Pasta", id: String = "usda:${++next}", kind: String = "usda") =
        Food(id, name, Nutrients(kcal = 100.0), category = category, source = FoodSource(kind, dataType = "sr_legacy"))

    private val foods = listOf(
        f("Chicken, broiler or fryers, breast, skinless, boneless, meat only, cooked, grilled", "Poultry Products"),
        f("Chicken, broiler or fryers, breast, skinless, boneless, meat only, raw", "Poultry Products"),
        f("Pasta, whole-wheat, cooked"), f("Pasta, whole-wheat, dry"),
        f("Spaghetti, spinach, cooked"), f("Spaghetti, spinach, dry"),
        f("Rice noodles, cooked"), f("Rice noodles, dry"),
        f("Noodles, japanese, soba, cooked"), f("Noodles, japanese, soba, dry"),
        f("Kimchi", "Vegetables and Vegetable Products"),
        f("Kimchi, Seoul Market napa cabbage", "Vegetables and Vegetable Products", id = "off:8801", kind = "off"),
    )
    private val byId = foods.associateBy { it.id }
    private val search = FoodSearch { tokens, limit ->
        foods.filter { food -> IngredientMatcher.tokens(food.name).any { it in tokens } }.take(limit)
    }
    private val matcher = IngredientMatcher(search)
    private fun top(line: String) = matcher.rank(line, 5).map { byId.getValue(it.foodId).name }
    private fun form(line: String) = matcher.match(line).foodId?.let { byId.getValue(it).name }

    @Test
    fun aPlainLineNeverPicksTheCookedFood() {
        for ((line, pair) in listOf(
            "Chicken breast" to ("Chicken, broiler or fryers, breast, skinless, boneless, meat only, raw" to "Chicken, broiler or fryers, breast, skinless, boneless, meat only, cooked, grilled"),
            "Whole-wheat pasta" to ("Pasta, whole-wheat, dry" to "Pasta, whole-wheat, cooked"),
            "Spaghetti, spinach" to ("Spaghetti, spinach, dry" to "Spaghetti, spinach, cooked"),
            "Rice noodles" to ("Rice noodles, dry" to "Rice noodles, cooked"),
            "Soba noodles" to ("Noodles, japanese, soba, dry" to "Noodles, japanese, soba, cooked"),
        )) {
            val (raw, cooked) = pair
            val ranked = top(line)
            assertEquals(raw, ranked.first(), "$line -> $ranked")
            assertTrue(ranked.indexOf(cooked) > ranked.indexOf(raw), "$line: cooked after raw in $ranked")
        }
    }

    @Test
    fun aLineThatSaysCookedStillGetsTheCookedFood() {
        assertEquals("Chicken, broiler or fryers, breast, skinless, boneless, meat only, cooked, grilled", top("Grilled chicken breast").first())
        assertEquals("Pasta, whole-wheat, cooked", top("Cooked whole-wheat pasta").first())
        assertEquals("Rice noodles, cooked", top("Cooked rice noodles").first())
    }

    @Test
    fun aCookedOnlyPoolStillMatchesButBelowAnyRawFood() {
        val only = IngredientMatcher(FoodSearch { _, _ -> listOf(foods[6]) })
        assertEquals(foods[6].id, only.rank("Rice noodles").first().foodId, "still offered when it is all there is")
    }

    @Test
    fun aScannedBrandIsNotTheGenericLine() {
        assertEquals("Kimchi", top("Kimchi").first())
        val brand = matcher.rank("Kimchi", 5)
        assertTrue(brand.first { it.foodId == "off:8801" }.score < brand.first { it.foodId != "off:8801" }.score)
    }

    @Test
    fun rememberedMatchesStillWinOverTheDemotion() {
        val cooked = foods[2].id
        val remembered = IngredientMatcher(search, mapOf("whole-wheat pasta" to cooked)).match("Whole-wheat pasta")
        assertEquals(MatchSource.REMEMBERED, remembered.source)
        assertEquals(cooked, remembered.foodId)
    }

    @Test
    fun confirmedAutomaticMatchesDoNotShift() {
        // These resolved automatically before the demotion and must resolve to the same foods now.
        assertEquals("Kimchi", form("Kimchi"))
    }
}
