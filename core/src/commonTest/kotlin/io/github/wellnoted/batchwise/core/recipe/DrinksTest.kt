package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.food.UsdaFoods
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.interchange.BatchWiseJson
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.planning.PlanGenerator
import io.github.wellnoted.batchwise.core.planning.PlanRequest
import io.github.wellnoted.batchwise.core.planning.RecipeCandidate
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Recipes, foods and people invented for the test. */
class DrinksTest {
    private val rum = Food("t:rum", "Rum, white", Nutrients(kcal = 231.0), traits = setOf(FoodTrait.ALCOHOL))
    private val lime = Food("t:lime", "Lime juice", Nutrients(kcal = 25.0, carbsTotalG = 8.0), defaultRole = Role.CARB)
    private val soda = Food("t:soda", "Soda water", Nutrients(kcal = 0.0))
    private val chicken = Food("t:chicken", "Chicken thigh", Nutrients(kcal = 180.0, proteinG = 24.0, fatG = 9.0), defaultRole = Role.PROTEIN)
    private val catalog = MapFoodCatalog(listOf(rum, lime, soda, chicken))

    private val mojito = Recipe(
        "mojito", "Lime Mojito", 1.0,
        listOf(
            RecipeIngredient("white rum", rum.id, 50.0, MeasureUnit.ML),
            RecipeIngredient("lime juice", lime.id, 25.0, MeasureUnit.ML, role = Role.CARB),
            RecipeIngredient("soda water", soda.id, 100.0, MeasureUnit.ML),
        ),
    )
    private val virgin = mojito.copy(id = "virgin", title = "Virgin Mojito", ingredients = mojito.ingredients.drop(1))
    private val tacos = Recipe(
        "tacos", "Chicken tacos", 4.0,
        listOf(RecipeIngredient("chicken thigh", chicken.id, 600.0, MeasureUnit.G, role = Role.PROTEIN)),
        tags = setOf("meal:main"),
    )

    private val seeded = listOf(Change.UpsertRecipe(tacos), Change.UpsertRecipe(mojito)).fold(Snapshot()) { s, c -> c.apply(s) }
    private fun Snapshot.recipe(id: String) = library.recipes.first { it.id == id }

    @Test
    fun pairingsReplaceAddWithoutRepeatsAndUndo() {
        val set = Change.SetRecipePairings("tacos", listOf(DrinkPairing("Mojito", "Fresh with the lime", alcoholic = true, recipeId = "mojito"), DrinkPairing("Agua fresca")))
        assertEquals(Domain.RECIPES, set.domain)
        assertEquals(setOf("recipe:tacos"), set.keys(seeded))
        val once = set.apply(seeded)
        assertEquals(listOf("Mojito", "Agua fresca"), once.recipe("tacos").pairings.map { it.name })

        val add = Change.SetRecipePairings("tacos", listOf(DrinkPairing(" agua FRESCA "), DrinkPairing("Mexican lager", alcoholic = true)), add = true)
        val twice = add.apply(once)
        assertEquals(listOf("Mojito", "Agua fresca", "Mexican lager"), twice.recipe("tacos").pairings.map { it.name }, "a name already there isn't added again")
        assertEquals(once, add.inverse(once).fold(twice) { s, inv -> inv.apply(s) })

        val replaced = Change.SetRecipePairings("tacos", listOf(DrinkPairing("Horchata"), DrinkPairing("horchata"))).apply(twice)
        assertEquals(listOf("Horchata"), replaced.recipe("tacos").pairings.map { it.name })
        assertEquals(seeded, set.inverse(seeded).fold(once) { s, inv -> inv.apply(s) })
        assertEquals(emptyList(), Change.SetRecipePairings("tacos", emptyList()).apply(twice).recipe("tacos").pairings)

        // Nothing to do for a missing recipe or the same list again.
        assertEquals(seeded, Change.SetRecipePairings("nope", listOf(DrinkPairing("Water"))).apply(seeded))
        assertEquals(emptyList(), set.wholeRecords(once))
        assertEquals(listOf<Change>(Change.UpsertRecipe(once.recipe("tacos"))), set.wholeRecords(seeded))
    }

    @Test
    fun pairingsTravelAsAChangeAndOldRecipesDecodeUnchanged() {
        val wire = Json { classDiscriminator = "kind" }
        val c: Change = Change.SetRecipePairings("tacos", listOf(DrinkPairing("Mojito", alcoholic = true, recipeId = "mojito")), add = true)
        val text = wire.encodeToString(Change.serializer(), c)
        assertTrue(""""kind":"set_recipe_pairings"""" in text)
        assertEquals(c, wire.decodeFromString(Change.serializer(), text))

        // A file from before pairings: decodes with none, and writes back without the field.
        val old = """{"format":"batchwise","version":1,"recipes":[{"id":"tacos","title":"Chicken tacos","servings":4.0,"ingredients":[]}]}"""
        val doc = BatchWiseJson.decode(old)
        assertEquals(emptyList(), doc.recipes.single().pairings)
        assertFalse("pairings" in BatchWiseJson.encode(doc))
        val withPairings = BatchWiseDocument(recipes = listOf(tacos.copy(pairings = listOf(DrinkPairing("Agua fresca")))))
        assertEquals(withPairings.recipes, BatchWiseJson.decode(BatchWiseJson.encode(withPairings)).recipes)
    }

    @Test
    fun drinksAreGuessedFromTheTitleWithoutMovingOtherGuesses() {
        for (t in listOf("Classic Margarita", "Cucumber mocktail", "Winter sangria", "Aperol Spritz", "Iced vanilla latte", "Gin cocktail")) {
            assertEquals(MealCategory.DRINK, MealCategory.guess(t), t)
        }
        assertEquals(MealCategory.SNACK, MealCategory.guess("Spritz cookies"))
        assertEquals(MealCategory.BREAKFAST, MealCategory.guess("Berry smoothie"))
        assertEquals(MealCategory.BREAKFAST, MealCategory.guess("Chai overnight oats"))
        assertEquals(MealCategory.MAIN, MealCategory.guess("Chicken tacos"))
        assertEquals(MealCategory.DRINK, MealCategory.parse("Drinks"))
        assertEquals(MealCategory.DRINK, MealCategory.of(setOf("meal:drink"), "Berry smoothie"), "a tag wins over the guess")
    }

    @Test
    fun drinksNeverFillAPlannedMeal() {
        val drinks = listOf(
            mojito.copy(tags = setOf("meal:drink")), virgin.copy(tags = setOf("meal:drink")),
            Recipe("lassi", "Mango lassi", 2.0, listOf(RecipeIngredient("lime juice", lime.id, 50.0, MeasureUnit.ML, role = Role.CARB)), tags = setOf("meal:drink")),
        )
        val recipes = drinks + tacos
        val household = Household(people = listOf(Person("a", "A", kcalOverride = 2000.0)))
        val occasions = listOf("breakfast", "lunch", "dinner", "snack1")
        val plan = PlanGenerator.generate(
            recipes.map(RecipeCandidate::of), recipes.associateBy { it.id }::get, catalog, household, emptySet(), emptyList(), emptyList(),
            PlanRequest(IsoDates.range("2026-10-26", "2026-10-28"), occasions, mapOf("a" to occasions), portionsPerCook = 1),
        )
        val planned = plan.chunks.map { it.recipeId }.toSet()
        assertTrue(drinks.none { it.id in planned }, "planned $planned")
        assertEquals(setOf("tacos"), planned)
        assertTrue(occasions.none { PlanGenerator.categoryFor(it) == MealCategory.DRINK })
    }

    @Test
    fun aRecipeIsAlcoholicWhenALinkedFoodIs() {
        assertTrue(Drinks.isAlcoholic(mojito, catalog))
        assertFalse(Drinks.isAlcoholic(virgin, catalog))
        assertFalse(Drinks.isAlcoholic(mojito.copy(ingredients = mojito.ingredients.map { it.copy(foodId = null) }), catalog), "unlinked lines don't count")
    }

    @Test
    fun childrenAndNoAlcoholRestrictionsAvoidAlcohol() {
        val adult = Person("a", "A", kcalOverride = 2000.0)
        val child = Person("k", "K", kcalOverride = 1400.0, child = true)
        val sober = Person("s", "S", kcalOverride = 1800.0, restrictions = listOf(Restriction(DietRule.NO_ALCOHOL, Severity.PREFERENCE)))
        val halal = Person("h", "H", kcalOverride = 1800.0, restrictions = listOf(Restriction(DietRule.HALAL, Severity.ALLERGY)))
        assertFalse(adult.avoidsAlcohol)
        assertTrue(child.avoidsAlcohol)
        assertTrue(sober.avoidsAlcohol)
        assertTrue(halal.avoidsAlcohol)
        assertTrue(DietRule.NO_ALCOHOL in DietRule.PRESETS)
        assertFalse(DietRule.NO_ALCOHOL.allows(rum))

        val wine = DrinkPairing("Red wine", alcoholic = true)
        assertTrue(Drinks.suits(wine, listOf(adult)))
        assertFalse(Drinks.suits(wine, listOf(adult, child)))
        assertTrue(Drinks.suits(DrinkPairing("Sparkling water"), listOf(child, sober)))

        // The flag is left out of a person's JSON unless it's set.
        val json = Json { encodeDefaults = true }
        assertFalse("child" in json.encodeToString(Person.serializer(), adult))
        assertEquals(child, json.decodeFromString(Person.serializer(), json.encodeToString(Person.serializer(), child)))
    }

    @Test
    fun plansGiveNoAlcoholToAChild() {
        val stew = Recipe(
            "stew", "Chicken stewed in rum", 4.0,
            listOf(RecipeIngredient("chicken thigh", chicken.id, 600.0, MeasureUnit.G, role = Role.PROTEIN), RecipeIngredient("rum", rum.id, 60.0, MeasureUnit.ML)),
            tags = setOf("meal:main"),
        )
        val recipes = listOf(stew, tacos)
        val household = Household(people = listOf(Person("a", "A", kcalOverride = 2000.0), Person("k", "K", kcalOverride = 1400.0, child = true)))
        fun plan(people: Map<String, List<String>>) = PlanGenerator.generate(
            recipes.map(RecipeCandidate::of), recipes.associateBy { it.id }::get, catalog, household, emptySet(), emptyList(), emptyList(),
            PlanRequest(IsoDates.range("2026-10-26", "2026-10-27"), listOf("dinner"), people, portionsPerCook = 1),
        ).chunks.map { it.recipeId }.toSet()
        assertEquals(setOf("tacos"), plan(mapOf("a" to listOf("dinner"), "k" to listOf("dinner"))))
        assertTrue("stew" in plan(mapOf("a" to listOf("dinner"))))
    }

    @Test
    fun spiritsWineBeerAndLiqueursAreAlcohol() {
        fun alcohol(name: String, cat: String? = null) = FoodTrait.ALCOHOL in UsdaFoods.inferTraits(name, cat)
        for (n in listOf(
            "Alcoholic beverage, distilled, all (gin, rum, vodka, whiskey) 80 proof", "Alcoholic beverage, wine, table, red",
            "Alcoholic beverage, beer, regular, all", "Alcoholic beverage, liqueur, coffee, 53 proof", "Tequila", "Brandy",
            "Dry vermouth", "Mirin", "Hard cider", "Bourbon", "Orange liqueur",
        )) assertTrue(alcohol(n), n)
        for (n in listOf("Ginger root, raw", "Beef, rump steak", "Kale, raw", "Vinegar, red wine", "Beverages, ginger ale", "Root beer", "Apple cider", "Beer, non-alcoholic")) {
            assertFalse(alcohol(n), n)
        }
    }
}
