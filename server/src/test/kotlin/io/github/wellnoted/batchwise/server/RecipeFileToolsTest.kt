package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodSource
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
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.ImageStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** export_recipes and import_recipes over MCP: a recipe moving from one household to another. */
class RecipeFileToolsTest {
    private val admin = Principal.admin("x", "x")
    private val spice = Food("user-spice", "Test spice mix", Nutrients(kcal = 250.0, proteinG = 10.0, carbsTotalG = 40.0), source = FoodSource("user"))
    private val drink = Recipe("test-shandy", "Test Shandy", 1.0, listOf(RecipeIngredient("Lager", null, 250.0, MeasureUnit.ML, role = Role.FIXED)), tags = setOf("meal:drink"))
    private val stew = Recipe(
        "stew", "Test Stew", 4.0,
        listOf(
            RecipeIngredient("Spice mix", spice.id, 10.0, MeasureUnit.G, role = Role.FLAVOR),
            RecipeIngredient("Water", null, 1.0, MeasureUnit.L, role = Role.FIXED),
        ),
        steps = listOf(Step("Simmer everything.")), tags = setOf("meal:main"), prep = PrepStyle.FRESH,
        pairings = listOf(DrinkPairing("Test Shandy", alcoholic = true, recipeId = drink.id, servingMl = 250.0, abv = 2.5)),
    )
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4, 5)

    private fun source() = ToolHarness("2026-10-27T09:00:00").also { h ->
        val sha = ImageStore(h.dir.resolve("images"), 1_000_000).put(ImageStore.sha256(jpeg), null, jpeg).sha256
        runBlocking {
            h.service.submit(admin, "seed", listOf(Change.UpsertFood(spice), Change.UpsertRecipe(drink), Change.UpsertRecipe(stew), Change.SetRecipeImage(stew.id, sha)))
        }
    }

    private fun exported(includePhotos: Boolean): String {
        var text = ""
        source().run { call, _, _ ->
            val reply = call("export_recipes", """{"recipe_ids":["stew"],"include_photos":$includePhotos}""")
            assertFalse(reply.isError, reply.text)
            text = reply.text
        }
        return text
    }

    @Test
    fun exportGivesTheRecipeItsDrinkAndTheHouseholdsOwnFood() {
        val file = RecipeFiles.decode(exported(includePhotos = true))
        assertEquals(listOf("stew", "test-shandy"), file.recipes.map { it.id })
        assertEquals(listOf(spice), file.foods)
        assertEquals("2026-10-27T09:00:00Z", file.exportedAt)
        assertContentEquals(jpeg, file.photos.single().bytes())
        assertTrue(RecipeFiles.decode(exported(includePhotos = false)).photos.isEmpty())
    }

    @Test
    fun aRecipeComesOutTheSameInAnEmptyHousehold() {
        val text = exported(includePhotos = true)
        val target = ToolHarness("2026-10-27T10:00:00")
        target.run { call, _, _ ->
            val dry = call("import_recipes", """{"file":$text,"dry_run":true}""")
            assertFalse(dry.isError, dry.text)
            assertEquals("dry_run", dry.obj["status"]!!.jsonPrimitive.content)
            assertTrue(target.service.snapshot.library.recipes.isEmpty())

            // The file can come as text too.
            val reply = call("import_recipes", """{"file":${JsonPrimitive(text)}}""")
            assertFalse(reply.isError, reply.text)
            assertEquals(2, reply.obj["added"]!!.jsonPrimitive.int)
            assertEquals(1, reply.obj["foodsCreated"]!!.jsonPrimitive.int)
            assertEquals(1, reply.obj["photos"]!!.jsonPrimitive.int)
            val lib = target.service.snapshot.library
            assertEquals(listOf(stew, drink), lib.recipes)
            assertEquals(listOf(spice), lib.foods)
            assertEquals(ImageStore.sha256(jpeg), target.service.snapshot.data.recipeImages["stew"])
        }
    }

    @Test
    fun aRecipeAlreadyThereIsKeptBesideItOrReplaced() {
        val text = exported(includePhotos = false)
        val target = source()
        target.run { call, _, _ ->
            val dry = call("import_recipes", """{"file":$text,"dry_run":true}""")
            assertEquals(2, dry.obj["conflicts"].toString().split("existingId").size - 1, dry.text)

            assertFalse(call("import_recipes", """{"file":$text}""").isError)
            val ids = target.service.snapshot.library.recipes.map { it.id }
            assertEquals(listOf("test-shandy", "stew", "stew-2", "test-shandy-2"), ids)
            assertEquals("test-shandy-2", target.service.snapshot.library.recipes.first { it.id == "stew-2" }.pairings.single().recipeId)

            val replaced = call("import_recipes", """{"file":$text,"on_conflict":"replace"}""")
            assertEquals(2, replaced.obj["replaced"]!!.jsonPrimitive.int, replaced.text)
            assertEquals(4, target.service.snapshot.library.recipes.size)

            assertTrue(call("import_recipes", """{"file":"not a recipe"}""").isError)
            assertTrue(call("import_recipes", """{"file":$text,"on_conflict":"merge"}""").isError)
        }
        // The file's ids map onto what was saved.
        assertTrue(RecipeFiles.decode(text).recipes.all { it.id in target.service.snapshot.library.recipes.map { r -> r.id } })
    }
}
