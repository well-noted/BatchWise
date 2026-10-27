package io.github.wellnoted.batchwise.core.interchange

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecipeFileTest {
    private val spice = Food(
        "user-spice-1", "Grandma's spice mix", Nutrients(kcal = 250.0, proteinG = 10.0, carbsTotalG = 40.0, sodiumMg = 9000.0),
        densityGPerMl = 0.6, source = FoodSource("user"),
    )
    private val drink = Recipe(
        "michelada", "Michelada", 1.0,
        listOf(RecipeIngredient("Lager", null, 355.0, MeasureUnit.ML, role = Role.FIXED)),
        tags = setOf("meal:drink"),
    )
    private val bowl = Fixtures.bowl.copy(
        ingredients = Fixtures.bowl.ingredients + RecipeIngredient("Spice mix", spice.id, 2.0, MeasureUnit.TSP, role = Role.FLAVOR),
        steps = listOf(Step("Cook the rice."), Step("Grill the chicken.")),
        tags = setOf("meal:main", "meal-prep"),
        prep = PrepStyle.FRESH,
        storage = Storage(freezable = true, fridgeDays = 4),
        intro = "Weeknight staple.",
        pairings = listOf(DrinkPairing("Michelada", alcoholic = true, recipeId = drink.id, servingMl = 355.0, abv = 4.0)),
    )
    private val shared = Fixtures.catalog
    private val photo = byteArrayOf(-1, -40, -1, 0, 1, 2, 3)

    private fun export() = RecipeFiles.export(
        listOf(bowl),
        recipe = { if (it == drink.id) drink else null },
        householdFood = { if (it == spice.id) spice else null },
        photos = mapOf(bowl.id to (photo to "image/jpeg")),
        generator = "test", exportedAt = "2026-10-27T12:00:00Z",
    )

    private fun importInto(s: Snapshot, file: RecipeFile, choice: OnConflict = OnConflict.KEEP_BOTH): Pair<Snapshot, RecipeImportPlan> {
        val own = s.library.foods
        val plan = RecipeImport.plan(
            file, s.library.recipes.map { ExistingRecipe(it.id, it.title) }, own,
            hasFood = { id -> shared.food(id) != null || own.any { it.id == id } },
            onConflict = { choice },
        )
        return plan.changes.fold(s) { acc, c -> c.apply(acc) } to plan
    }

    @Test
    fun roundTripsIntoAnEmptyHousehold() {
        val text = RecipeFiles.encode(export())
        assertTrue(text.contains("\"format\": \"batchwise-recipes\""))
        val file = RecipeFiles.decode(text)
        assertEquals(export(), file)
        assertEquals(listOf("bowl", "michelada"), file.recipes.map { it.id }) // the paired drink came along
        assertEquals(listOf(spice), file.foods) // only the household's own food, not the built-in ones
        assertContentEquals(photo, file.photos.single().bytes())

        val (after, plan) = importInto(Snapshot(), file)
        assertEquals(listOf(bowl, drink), after.library.recipes)
        assertEquals(listOf(spice), after.library.foods)
        assertEquals(1, plan.foodsCreated)
        assertEquals(0, plan.unmatchedLines)
        assertEquals(mapOf("bowl" to "bowl", "michelada" to "michelada"), plan.ids)
        assertContentEquals(photo, plan.photos.getValue("bowl").bytes())
    }

    @Test
    fun keepBothGivesANewIdAndFollowsPairings() {
        val home = Snapshot().let { s -> Change.UpsertRecipe(bowl.copy(intro = "Ours")).apply(s) }.let { Change.UpsertRecipe(drink).apply(it) }
        val file = export()
        assertEquals(2, RecipeImport.conflicts(file, home.library.recipes.map { ExistingRecipe(it.id, it.title) }).size)

        val (after, plan) = importInto(home, file)
        assertEquals(listOf("bowl", "michelada", "bowl-2", "michelada-2"), after.library.recipes.map { it.id })
        assertEquals("Ours", after.library.recipes.first().intro)
        assertEquals("michelada-2", after.library.recipes.first { it.id == "bowl-2" }.pairings.single().recipeId)
        assertEquals(setOf("bowl-2"), plan.photos.keys)
        assertEquals(0, plan.replaced)
    }

    @Test
    fun replaceKeepsTheHouseholdsIdEvenWhenOnlyTheTitleMatches() {
        val home = Change.UpsertRecipe(bowl.copy(id = "mine", title = "test chicken  rice bowl", intro = "Ours")).apply(Snapshot())
        val (after, plan) = importInto(home, export(), OnConflict.REPLACE)
        val replaced = after.library.recipes.first { it.id == "mine" }
        assertEquals(bowl.copy(id = "mine"), replaced)
        assertEquals(1, plan.replaced)
        assertEquals(1, after.library.recipes.count { it.title == bowl.title })
    }

    @Test
    fun missingFoodsAreMatchedByNameOrLeftForReview() {
        val ours = spice.copy(id = "our-spice", name = "grandma's SPICE mix")
        val home = Change.UpsertFood(ours).apply(Snapshot())
        val (after, plan) = importInto(home, export())
        assertEquals("our-spice", after.library.recipes.first { it.id == "bowl" }.ingredients.last().foodId)
        assertEquals(1, plan.foodsMatched)
        assertEquals(0, plan.foodsCreated)

        // A food that's neither here nor in the file: the line goes to matching.
        val stray = export().copy(foods = emptyList())
        val (after2, plan2) = importInto(Snapshot(), stray)
        assertNull(after2.library.recipes.first { it.id == "bowl" }.ingredients.last().foodId)
        assertEquals(1, plan2.unmatchedLines)
    }

    @Test
    fun aPairedDrinkThatIsNowhereLosesOnlyItsLink() {
        val file = export().copy(recipes = listOf(bowl))
        val (after, _) = importInto(Snapshot(), file)
        val p = after.library.recipes.single().pairings.single()
        assertNull(p.recipeId)
        assertEquals("Michelada", p.name)
    }

    @Test
    fun readsOtherShapesAndRejectsTheRest() {
        val single = """{"id":"r","title":"Plain","servings":2,"ingredients":[{"name":"Water","quantity":1,"unit":"CUP"}]}"""
        assertEquals("Plain", RecipeFiles.decode(single).recipes.single().title)
        assertEquals(2, RecipeFiles.decode("[$single,$single]").recipes.size)
        val library = BatchWiseJson.encode(BatchWiseDocument(foods = listOf(spice), recipes = listOf(bowl)))
        assertEquals(listOf(spice), RecipeFiles.decode(library).foods)

        assertFailsWith<UnsupportedDocumentException> { RecipeFiles.decode("""{"format":"batchwise-recipes","version":2}""") }
        assertFailsWith<UnsupportedDocumentException> { RecipeFiles.decode("""{"format":"something-else","version":1}""") }
        assertFailsWith<UnsupportedDocumentException> { RecipeFiles.decode("not json") }
        // Unknown fields from a newer minor version are ignored.
        val newer = """{"format":"batchwise-recipes","version":1,"shiny":true,"recipes":[$single]}"""
        assertEquals("Plain", RecipeFiles.decode(newer).recipes.single().title)
    }

    @Test
    fun namesAndDescribes() {
        assertEquals("test-chicken-rice-bowl.batchwise.json", RecipeFiles.fileName(export()))
        assertEquals("3-recipes.batchwise.json", RecipeFiles.fileName(RecipeFile(recipes = listOf(drink, drink.copy(id = "b"), drink.copy(id = "c")))))
        assertEquals("2 recipes: Test Chicken Rice Bowl and Michelada", RecipeImport.describe(export()))
        val five = RecipeFile(recipes = (1..5).map { drink.copy(id = "d$it", title = "D$it") })
        assertEquals("5 recipes: D1, D2, D3 and 2 more", RecipeImport.describe(five))
    }
}
