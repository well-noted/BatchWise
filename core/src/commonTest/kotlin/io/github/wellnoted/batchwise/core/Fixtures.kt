package io.github.wellnoted.batchwise.core

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.units.MeasureUnit

/** Hand-written test data. Nutrient values are rounded generic figures per 100 g. */
object Fixtures {
    val chicken = Food(
        "chicken", "Chicken breast, raw", Nutrients(kcal = 120.0, proteinG = 22.5, fatG = 2.6),
        traits = setOf(FoodTrait.POULTRY), defaultRole = Role.PROTEIN, storeSection = "Meat",
    )
    val rice = Food(
        "rice", "White rice, cooked", Nutrients(kcal = 130.0, proteinG = 2.7, fatG = 0.3, carbsTotalG = 28.2, fiberG = 0.4),
        defaultRole = Role.CARB, storeSection = "Grains",
    )
    val oil = Food(
        "olive_oil", "Olive oil", Nutrients(kcal = 884.0, fatG = 100.0, satFatG = 14.0),
        densityGPerMl = 0.91, defaultRole = Role.FAT, storeSection = "Pantry",
    )
    val broccoli = Food(
        "broccoli", "Broccoli", Nutrients(kcal = 34.0, proteinG = 2.8, fatG = 0.4, carbsTotalG = 6.6, fiberG = 2.6),
        defaultRole = Role.VEG, storeSection = "Produce",
    )
    val salt = Food("salt", "Salt", Nutrients(sodiumMg = 38758.0), densityGPerMl = 1.2, storeSection = "Pantry")
    val egg = Food(
        "egg", "Egg", Nutrients(kcal = 143.0, proteinG = 12.6, fatG = 9.5, carbsTotalG = 0.7),
        unitWeightsG = mapOf("item" to 50.0), traits = setOf(FoodTrait.EGG), defaultRole = Role.PROTEIN, storeSection = "Dairy & eggs",
    )
    val gochujang = Food(
        "gochujang", "Gochujang", Nutrients(kcal = 230.0, proteinG = 4.0, fatG = 2.0, carbsTotalG = 48.0),
        traits = setOf(FoodTrait.GLUTEN, FoodTrait.WHEAT, FoodTrait.SOY), storeSection = "International",
    )

    val catalog = MapFoodCatalog(listOf(chicken, rice, oil, broccoli, salt, egg, gochujang))

    /** Four servings at roughly 534 kcal, P31/C47/F20 by energy. */
    val bowl = Recipe(
        id = "bowl", title = "Test Chicken Rice Bowl", servings = 4.0,
        ingredients = listOf(
            RecipeIngredient("Chicken breast", "chicken", 600.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient("Cooked rice", "rice", 800.0, MeasureUnit.G, role = Role.CARB),
            RecipeIngredient("Olive oil", "olive_oil", 30.0, MeasureUnit.ML, role = Role.FAT),
            RecipeIngredient("Broccoli", "broccoli", 400.0, MeasureUnit.G, role = Role.VEG),
            RecipeIngredient("Salt", "salt", 1.0, MeasureUnit.TSP, role = Role.FLAVOR),
            RecipeIngredient("Black pepper", null, null, null, prep = "to taste"),
        ),
    )
}
