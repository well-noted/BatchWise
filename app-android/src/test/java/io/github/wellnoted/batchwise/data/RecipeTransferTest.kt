package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
import io.github.wellnoted.batchwise.core.interchange.OnConflict
import io.github.wellnoted.batchwise.core.interchange.RecipeFiles
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sharing recipes as a file and bringing one in on another phone. Every recipe here is invented. */
class RecipeTransferTest {
    private val spice = Food("user-spice", "Test spice mix", Nutrients(kcal = 250.0, proteinG = 10.0, carbsTotalG = 40.0), source = FoodSource("user"))
    private val drink = Recipe("test-shandy", "Test Shandy", 1.0, listOf(RecipeIngredient("Lager", null, 250.0, MeasureUnit.ML, role = Role.FIXED)), tags = setOf("meal:drink"))
    private val bowl = Recipe(
        "bowl", "Test Paprika Bowl", 2.0,
        listOf(
            RecipeIngredient("Chicken breast", "usda:1", 300.0, MeasureUnit.G, role = Role.PROTEIN),
            RecipeIngredient("Spice mix", spice.id, 5.0, MeasureUnit.G, role = Role.FLAVOR),
        ),
        steps = listOf(Step("Grill the chicken.")), tags = setOf("meal:main"), prep = PrepStyle.FRESH,
        pairings = listOf(DrinkPairing("Test Shandy", alcoholic = true, recipeId = drink.id, servingMl = 250.0, abv = 2.5)),
    )
    private val jpeg = byteArrayOf(-1, -40, -1, -32, 9, 8, 7)
    private val foods = testFoods()

    private class Phone(foods: UsdaDatabase) {
        val store = memoryStore()
        val catalog = AppCatalog(store, foods)
        val matching = Matching(store, catalog)
        val images: File = Files.createTempDirectory("bw-images").toFile()
    }

    private fun sender(): Phone = Phone(foods).apply {
        store.commit("seed", listOf(Change.UpsertFood(spice), Change.UpsertRecipe(drink), Change.UpsertRecipe(bowl)))
        val photo = File(images, "bowl.jpg").apply { writeBytes(jpeg) }
        store.setImagePath("bowl", photo.path)
    }

    private fun shared(withPhotos: Boolean = true): String {
        val from = sender()
        val file = RecipeTransfer.export(from.store, listOf("bowl"), photo = if (withPhotos) { f -> f.readBytes() to "image/jpeg" } else null, exportedAt = "2026-10-27T09:00:00Z")
        val out = RecipeTransfer.write(Files.createTempDirectory("bw-exports").toFile(), file)
        assertEquals("test-paprika-bowl.batchwise.json", out.name)
        return out.readText()
    }

    @Test
    fun aSharedRecipeComesOutTheSameOnAnEmptyPhone() {
        val to = Phone(foods)
        val preview = RecipeTransfer.preview(to.store, shared())
        assertEquals("2 recipes: Test Paprika Bowl and Test Shandy", preview.summary)
        assertTrue(preview.conflicts.isEmpty())

        val result = RecipeTransfer.import(to.store, to.catalog, to.matching, preview, to.images, OnConflict.KEEP_BOTH)
        assertEquals(bowl, to.store.recipe("bowl"))
        assertEquals(drink, to.store.recipe("test-shandy"))
        assertEquals(spice, to.store.food(spice.id))
        assertEquals(1, result.foodsCreated)
        assertEquals(1, result.photos)
        assertContentEquals(jpeg, File(to.store.imagePath("bowl")!!).readBytes())
        assertEquals("Imported 2 recipes, 1 new food, 1 ingredient to check", result.message())
    }

    @Test
    fun oneUndoTakesTheWholeImportBack() {
        val to = Phone(foods)
        val result = RecipeTransfer.import(to.store, to.catalog, to.matching, RecipeTransfer.preview(to.store, shared(false)), to.images, OnConflict.KEEP_BOTH)
        to.store.undo(result.localId!!)
        assertNull(to.store.recipe("bowl"))
        assertNull(to.store.recipe("test-shandy"))
        assertNull(to.store.food(spice.id))
    }

    @Test
    fun aRecipeAlreadyHereIsKeptBesideItOrReplaced() {
        val text = shared(false)
        val to = sender()
        val preview = RecipeTransfer.preview(to.store, text)
        assertEquals(listOf("bowl", "test-shandy"), preview.conflicts.map { it.existingId })

        val both = RecipeTransfer.import(to.store, to.catalog, to.matching, preview, to.images, OnConflict.KEEP_BOTH)
        assertEquals(mapOf("bowl" to "bowl-2", "test-shandy" to "test-shandy-2"), both.ids)
        assertEquals("test-shandy-2", to.store.recipe("bowl-2")!!.pairings.single().recipeId)
        assertEquals(4L, to.store.recipeCount())

        val edited = bowl.copy(intro = "Changed here")
        to.store.commit("edit", listOf(Change.UpsertRecipe(edited)))
        val replace = RecipeTransfer.import(to.store, to.catalog, to.matching, RecipeTransfer.preview(to.store, text), to.images, OnConflict.REPLACE)
        assertEquals(2, replace.replaced)
        assertEquals(bowl, to.store.recipe("bowl"))
        assertEquals(4L, to.store.recipeCount())
    }

    @Test
    fun linesWithoutTheirFoodAreMatchedOrSentToReview() {
        // A file from somewhere that has neither the spice mix nor its food record; the chicken's food is also unknown here.
        val file = RecipeFiles.decode(shared(false)).let { f ->
            f.copy(foods = emptyList(), recipes = f.recipes.map { r -> r.copy(ingredients = r.ingredients.map { if (it.foodId == "usda:1") it.copy(foodId = "usda:999999") else it }) })
        }
        val to = Phone(foods)
        val result = RecipeTransfer.import(to.store, to.catalog, to.matching, RecipeTransfer.preview(to.store, RecipeFiles.encode(file)), to.images, OnConflict.KEEP_BOTH)
        val lines = to.store.recipe("bowl")!!.ingredients
        assertEquals("usda:1", lines[0].foodId, "chicken breast is matched again by its name")
        assertNull(lines[1].foodId)
        assertTrue("spice mix" in to.store.reviewQueue().map { it.name })
        assertTrue(result.toReview >= 1)
    }
}
