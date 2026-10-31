package io.github.wellnoted.batchwise.core.matching

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IngredientMatcherTest {
    private var next = 0
    private fun f(name: String, category: String, role: Role = Role.FLAVOR, foundation: Boolean = false) =
        Food("usda:${++next}", name, Nutrients(kcal = 100.0), defaultRole = role, category = category,
            source = FoodSource("usda", dataType = if (foundation) "foundation" else "sr_legacy"))

    private val foods = listOf(
        f("Sweet potato, raw, unprepared", "Vegetables and Vegetable Products", Role.CARB),
        f("Sweet potato, canned, vacuum pack", "Vegetables and Vegetable Products", Role.CARB),
        f("Potatoes, flesh and skin, raw", "Vegetables and Vegetable Products", Role.CARB),
        f("Spices, cinnamon, ground", "Spices and Herbs"),
        f("Beef, ground, 85% lean meat / 15% fat, raw", "Beef Products", Role.PROTEIN),
        f("Yogurt, Greek, plain, nonfat", "Dairy and Egg Products", Role.PROTEIN),
        f("Yogurt, Greek, plain, whole milk", "Dairy and Egg Products", Role.PROTEIN),
        f("Garlic, raw", "Vegetables and Vegetable Products"),
        f("Spices, garlic powder", "Spices and Herbs"),
        f("Spices, pepper, black", "Spices and Herbs"),
        f("Peppers, sweet, red, raw", "Vegetables and Vegetable Products", Role.VEG),
        f("Beans, black, mature seeds, canned", "Legumes and Legume Products", Role.CARB),
        f("Leavening agents, baking powder, double-acting, sodium aluminum sulfate", "Baked Products"),
        f("Sausage, pork, fresh, cooked", "Sausages and Luncheon Meats", Role.PROTEIN),
        f("Sausage, meatless", "Legumes and Legume Products", Role.PROTEIN),
        f("Cheese, cheddar", "Dairy and Egg Products", Role.FAT),
        f("Cheese substitute, mozzarella", "Fats and Oils", Role.FAT),
    )
    private val byId = foods.associateBy { it.id }
    private val search = FoodSearch { tokens, limit ->
        foods.filter { food -> IngredientMatcher.tokens(food.name).any { it in tokens } }.take(limit)
    }
    private fun best(name: String, memory: Map<String, String> = emptyMap()) =
        IngredientMatcher(search, memory).match(name).let { m -> m.source to m.foodId?.let { byId.getValue(it).name } }

    @Test
    fun picksTheObviousFood() {
        assertEquals(MatchSource.AUTOMATIC to "Sweet potato, raw, unprepared", best("Sweet potato"))
        assertEquals(MatchSource.AUTOMATIC to "Garlic, raw", best("Garlic"))
        assertEquals(MatchSource.AUTOMATIC to "Spices, pepper, black", best("Black pepper"))
    }

    @Test
    fun handlesTheKnownTrapCases() {
        assertEquals(MatchSource.AUTOMATIC to "Spices, cinnamon, ground", best("Ground cinnamon"))
        assertEquals(MatchSource.AUTOMATIC to "Yogurt, Greek, plain, nonfat", best("Greek yogurt, 0% fat"))
        assertEquals(MatchSource.AUTOMATIC to "Yogurt, Greek, plain, whole milk", best("Greek yogurt, full fat"))
        assertEquals("Spices, garlic powder", best("Garlic powder").second)
    }

    @Test
    fun ambiguousNamesGoToReviewAndMemoryWins() {
        val m = IngredientMatcher(search).match("Greek yogurt")
        assertEquals(MatchSource.NEEDS_REVIEW, m.source)
        assertNull(m.foodId)
        assertEquals(setOf("Yogurt, Greek, plain, nonfat", "Yogurt, Greek, plain, whole milk"), m.candidates.take(2).map { it.name }.toSet())

        val nonfat = foods.first { it.name.endsWith("nonfat") }.id
        assertEquals(MatchSource.REMEMBERED to "Yogurt, Greek, plain, nonfat", best("  greek YOGURT ", mapOf("greek yogurt" to nonfat)))
        assertEquals(MatchSource.NO_CANDIDATES, IngredientMatcher(search).match("Unobtainium").source)
    }

    @Test
    fun applyingToARecipeSetsFoodsAndRoles() {
        val recipe = Recipe(
            "r", "Test", 2.0,
            listOf(
                RecipeIngredient("Sweet potato", quantity = 600.0, unit = MeasureUnit.G),
                RecipeIngredient("Black beans", quantity = 1.0, unit = MeasureUnit.CAN),
                RecipeIngredient("Greek yogurt", quantity = 100.0, unit = MeasureUnit.G),
                RecipeIngredient("Already matched", foodId = "custom", role = Role.FAT),
            ),
        )
        val r = RecipeMatching.apply(recipe, IngredientMatcher(search), MapFoodCatalog(foods))
        assertEquals(2, r.matched)
        assertEquals(Role.CARB, r.recipe.ingredients[0].role)
        assertEquals(listOf("Black beans (can)"), r.unitProblems)
        assertEquals(listOf("Greek yogurt"), r.review.map { it.name })
        assertEquals("custom", r.recipe.ingredients[3].foodId)
        assertEquals(Role.FAT, r.recipe.ingredients[3].role)
    }

    @Test
    fun equipmentIsNotFoodAndIsNeverQueued() {
        assertEquals(MatchSource.NOT_FOOD to null, best("Aluminum foil"))
        assertEquals(MatchSource.NOT_FOOD to null, best("Parchment paper, cut to fit"))
        assertEquals(MatchSource.NOT_FOOD to null, best("Wooden skewers, soaked"))
        // Someone can also say a name isn't food.
        assertEquals(MatchSource.NOT_FOOD to null, best("Garnish of choice", mapOf("garnish of choice" to IngredientMatcher.NOT_FOOD)))
        assertEquals(false, IngredientMatcher.isNonFood("String beans"))

        val r = Recipe("r", "Foil packets", 2.0, listOf(RecipeIngredient("Aluminum foil"), RecipeIngredient("Garlic", quantity = 2.0, unit = MeasureUnit.CLOVE)))
        val result = RecipeMatching.apply(r, IngredientMatcher(search), MapFoodCatalog(foods))
        assertEquals(emptyList(), result.review.map { it.name })
        assertNull(result.recipe.ingredients[0].foodId)
    }

    @Test
    fun plantBasedNamesDontMatchTheAnimalVersion() {
        val sausage = IngredientMatcher(search).match("Vegan sausage")
        assertEquals(MatchSource.NEEDS_REVIEW, sausage.source, "never settled automatically")
        assertEquals("Sausage, meatless", byId.getValue(sausage.candidates.first().foodId).name)

        val cheese = IngredientMatcher(search).match("Vegan cheese, shredded")
        assertEquals("Cheese substitute, mozzarella", byId.getValue(cheese.candidates.first().foodId).name)
        // Plain names are unaffected.
        assertEquals(MatchSource.AUTOMATIC to "Cheese, cheddar", best("Cheddar cheese"))
    }

    @Test
    fun aislesFollowWhereThingsAreSold() {
        assertEquals("Canned and jarred", io.github.wellnoted.batchwise.core.food.UsdaFoods.sectionFor("Nuts, coconut milk, raw (liquid expressed from grated meat and water)", "Nut and Seed Products"))
        assertEquals("Pantry and dry goods", io.github.wellnoted.batchwise.core.food.UsdaFoods.sectionFor("Nuts, almonds", "Nut and Seed Products"))
        assertEquals("Dairy and eggs", io.github.wellnoted.batchwise.core.food.UsdaFoods.sectionFor("Beverages, almond milk, unsweetened", "Beverages"))
        assertEquals("Deli and prepared", io.github.wellnoted.batchwise.core.food.UsdaFoods.sectionFor("Tofu, firm, prepared with calcium sulfate", "Legumes and Legume Products"))
    }
}

