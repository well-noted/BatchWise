package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.ImageStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The one-time back-fill of imported recipes' pictures into the server's photo storage. */
class PhotoBackfillTest {
    private val admin = Principal.admin("x", "x")

    private fun jpeg(seed: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), seed.toByte()) + ByteArray(40) { (it * seed).toByte() }

    private fun recipe(id: String, ref: String?) =
        Recipe(id, id.replaceFirstChar { it.uppercase() }, 2.0, listOf(RecipeIngredient("Rice", quantity = 100.0, unit = MeasureUnit.G)), imageRef = ref)

    private fun harness(): ToolHarness {
        val h = ToolHarness("2026-10-27T09:00:00")
        val export = h.dir.resolve("import-images").resolve("images")
        Files.createDirectories(export)
        Files.write(export.resolve("good.jpg"), jpeg(1))
        Files.write(export.resolve("shared.jpg"), jpeg(2))
        Files.write(export.resolve("notes.jpg"), "this is not a picture".toByteArray())
        Files.write(export.resolve("huge.jpg"), jpeg(3) + ByteArray(Config.DEFAULT_MAX_IMAGE_BYTES))
        Files.write(h.dir.resolve("secret.jpg"), jpeg(4))
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertRecipe(recipe("good", "images/good.jpg")),
                Change.UpsertRecipe(recipe("twin", "images\\shared.jpg")),
                Change.UpsertRecipe(recipe("twin2", "shared.jpg")),
                Change.UpsertRecipe(recipe("gone", "images/gone.jpg")),
                Change.UpsertRecipe(recipe("text", "images/notes.jpg")),
                Change.UpsertRecipe(recipe("big", "images/huge.jpg")),
                Change.UpsertRecipe(recipe("escape", "../../secret.jpg")),
                Change.UpsertRecipe(recipe("has", "images/good.jpg")),
                Change.UpsertRecipe(recipe("plain", null)),
                Change.SetRecipeImage("has", "a".repeat(64)),
            ))
        }
        return h
    }

    @Test
    fun aDryRunReportsEverythingAndChangesNothing() {
        val h = harness()
        h.run { call, _, _ ->
            val r = call("backfill_recipe_photos", "{}")
            assertFalse(r.isError, r.text)
            val o = r.obj
            assertTrue(o["dryRun"]!!.jsonPrimitive.boolean)
            assertEquals(8, o["recipesWithImageReference"]!!.jsonPrimitive.int)
            assertEquals(1, o["alreadyHavePhoto"]!!.jsonPrimitive.int)
            val counts = o["counts"]!!.jsonObject
            assertEquals(3, counts["would_store"]!!.jsonPrimitive.int)
            assertEquals(2, counts["missing_file"]!!.jsonPrimitive.int, "a missing file and a path that climbs out of the folder")
            assertEquals(1, counts["not_image"]!!.jsonPrimitive.int)
            assertEquals(1, counts["too_big"]!!.jsonPrimitive.int)
            assertEquals(listOf("gone", "text", "big", "escape").toSet(), o["problems"]!!.jsonArray.map { it.jsonObject["recipeId"]!!.jsonPrimitive.content }.toSet())
            assertEquals(mapOf("has" to "a".repeat(64)), h.service.snapshot.data.recipeImages, "nothing was applied")
            Files.list(h.dir.resolve("images")).use { assertEquals(0L, it.count(), "nothing was stored") }
        }
    }

    @Test
    fun applyingStoresTheFilesAndPointsTheRecipesInOneChangeSet() {
        val h = harness()
        h.run { call, _, _ ->
            val before = h.service.store.lastSeq
            val r = call("backfill_recipe_photos", """{"dry_run":false}""")
            assertFalse(r.isError, r.text)
            assertEquals(before + 1, h.service.store.lastSeq, "one change set for all of them")
            val images = h.service.snapshot.data.recipeImages
            assertEquals(setOf("good", "twin", "twin2", "has"), images.keys)
            assertEquals("a".repeat(64), images["has"], "a recipe's existing photo is never replaced")
            assertEquals(images["twin"], images["twin2"], "the same file is stored once")
            val sha = ImageStore.sha256(jpeg(1))
            assertEquals(sha, images["good"])
            assertContentEquals(jpeg(1), Files.readAllBytes(h.dir.resolve("images").resolve(sha)))

            // Run again: nothing left to do and nothing new is written.
            val again = call("backfill_recipe_photos", """{"dry_run":false}""").obj
            assertEquals(4, again["alreadyHavePhoto"]!!.jsonPrimitive.int)
            assertEquals(before + 1, h.service.store.lastSeq)
        }
    }

    @Test
    fun theLimitLeavesTheRestForTheNextRun() {
        val h = harness()
        h.run { call, _, _ ->
            val first = call("backfill_recipe_photos", """{"dry_run":false,"limit":2}""").obj
            assertEquals(2, h.service.snapshot.data.recipeImages.size - 1)
            assertTrue(first["remaining"]!!.jsonPrimitive.int > 0)
            call("backfill_recipe_photos", """{"dry_run":false}""")
            assertEquals(setOf("good", "twin", "twin2", "has"), h.service.snapshot.data.recipeImages.keys)
        }
    }
}
