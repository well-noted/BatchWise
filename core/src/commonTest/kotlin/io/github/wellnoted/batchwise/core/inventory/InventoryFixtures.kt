package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.units.MeasureUnit

/** Invented foods and recipes for the inventory tests. Nutrients are rounded generic figures per 100 g. */
object InventoryFixtures {
    /** No can weight: counts of it only convert through an item's unit size. */
    val beans = Food(
        "food:beans", "Black beans, cooked", Nutrients(kcal = 130.0, proteinG = 8.9, fatG = 0.5, carbsTotalG = 23.7),
        defaultRole = Role.PROTEIN, storeSection = "Canned & dry goods",
    )
    val spinach = Food("food:spinach", "Spinach", Nutrients(kcal = 23.0, proteinG = 2.9, fatG = 0.4, carbsTotalG = 3.6), defaultRole = Role.VEG, storeSection = "Produce")
    val milk = Food("food:milk", "Milk, 2%", Nutrients(kcal = 50.0, proteinG = 3.3, fatG = 2.0, carbsTotalG = 4.8), densityGPerMl = 1.03, storeSection = "Dairy & eggs")
    val tortilla = Food(
        "food:tortilla", "Flour tortilla", Nutrients(kcal = 300.0, proteinG = 8.0, fatG = 7.0, carbsTotalG = 50.0),
        unitWeightsG = mapOf("item" to 45.0), defaultRole = Role.CARB, storeSection = "Bakery",
    )

    val catalog = MapFoodCatalog(listOf(Fixtures.chicken, Fixtures.rice, Fixtures.oil, Fixtures.broccoli, Fixtures.salt, Fixtures.egg, beans, spinach, milk, tortilla))

    val thomas = Person("thomas", "Thomas", kcalOverride = 2200.0)
    val ande = Person("ande", "Ande", kcalOverride = 1600.0)

    /** Four servings; freezes, keeps three days in the fridge. */
    val burritoBowls = Recipe(
        "bowls", "Test bean burrito bowls", 4.0,
        listOf(
            RecipeIngredient("Black beans", beans.id, 850.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient("Cooked rice", Fixtures.rice.id, 600.0, MeasureUnit.G, role = Role.CARB),
            RecipeIngredient("Spinach", spinach.id, 200.0, MeasureUnit.G, role = Role.VEG),
            RecipeIngredient("Olive oil", Fixtures.oil.id, 30.0, MeasureUnit.ML, role = Role.FAT),
            RecipeIngredient("Salt", Fixtures.salt.id, 1.0, MeasureUnit.TSP),
            RecipeIngredient("Lime", null, null, null, prep = "to serve", optional = true),
        ),
        prepMinutes = 25,
        storage = Storage(freezable = true, fridgeDays = 3, freezerDays = 60),
    )

    val omelette = Recipe(
        "omelette", "Test spinach omelette", 1.0,
        listOf(
            RecipeIngredient("Eggs", Fixtures.egg.id, 3.0, MeasureUnit.ITEM, role = Role.PROTEIN),
            RecipeIngredient("Spinach", spinach.id, 60.0, MeasureUnit.G, role = Role.VEG),
            RecipeIngredient("Milk", milk.id, 30.0, MeasureUnit.ML),
            RecipeIngredient("Black pepper", null, null, null, prep = "to taste"),
        ),
        prepMinutes = 10,
    )

    val wraps = Recipe(
        "wraps", "Test chicken wraps", 2.0,
        listOf(
            RecipeIngredient("Chicken breast", Fixtures.chicken.id, 300.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient("Flour tortillas", tortilla.id, 4.0, MeasureUnit.ITEM, role = Role.CARB),
            RecipeIngredient("Broccoli", Fixtures.broccoli.id, 150.0, MeasureUnit.G, role = Role.VEG),
            RecipeIngredient("Hot sauce", null, 1.0, MeasureUnit.TBSP),
        ),
        prepMinutes = 15,
    )
}
