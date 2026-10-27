package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.interchange.OnConflict
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Importing a recipe from a web page's recipe data. The page and recipe are invented. */
class WebRecipeImportTest {
    private val url = "https://recipes.example/test-lentil-soup"
    private val page = """
        <html><head>
        <script type="application/ld+json">{"@context":"https://schema.org","@type":"Recipe","name":"Test Lentil Soup",
          "recipeYield":"4","image":"https://recipes.example/soup.jpg",
          "recipeIngredient":["200 g red lentils","1 onion","1 l vegetable stock"],
          "recipeInstructions":[{"@type":"HowToStep","text":"Chop the onion."},{"@type":"HowToStep","text":"Simmer everything."}]}</script>
        </head><body>Soup</body></html>
    """.trimIndent()
    private val jpeg = byteArrayOf(-1, -40, -1, -32, 1, 2, 3)

    @Test
    fun aPageWithRecipeDataComesInLikeARecipeFile() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        val images: File = Files.createTempDirectory("bw-images").toFile()
        val asked = mutableListOf<String>()
        val preview = WebRecipeImport.preview(store, page, url) { asked += it; jpeg to "image/jpeg" }
        assertEquals("1 recipe: Test Lentil Soup", preview.summary)
        assertEquals(listOf("https://recipes.example/soup.jpg"), asked)

        val result = RecipeTransfer.import(store, catalog, Matching(store, catalog), preview, images, OnConflict.KEEP_BOTH)
        val id = result.ids.values.single()
        val recipe = store.recipe(id)!!
        assertEquals("Test Lentil Soup", recipe.title)
        assertEquals(3, recipe.ingredients.size)
        assertEquals(url, recipe.source.url)
        assertContentEquals(jpeg, File(store.imagePath(id)!!).readBytes())

        // The same page again finds the recipe already here.
        assertEquals(1, WebRecipeImport.preview(store, page, url) { null }.conflicts.size)
        store.undo(result.localId!!)
        assertNull(store.recipe(id))
    }

    @Test
    fun aPhotoThatWontLoadLeavesTheRecipeWithout() {
        val preview = WebRecipeImport.preview(memoryStore(), page, url) { error("offline") }
        assertTrue(preview.file.photos.isEmpty())
        assertEquals(1, preview.file.recipes.size)
    }

    @Test
    fun aPageWithoutRecipeDataSaysSo() {
        val e = assertFailsWith<IllegalArgumentException> { WebRecipeImport.preview(memoryStore(), "<html><body>Just a blog</body></html>", url) { null } }
        assertTrue("can read" in e.message!!)
    }

    @Test
    fun theLinkIsFoundInWhatWasTypedOrShared() {
        assertEquals(url, WebRecipeImport.link("  $url  "))
        assertEquals(url, WebRecipeImport.link("Try this soup: $url."))
        assertEquals("https://recipes.example/soup", WebRecipeImport.link("recipes.example/soup"))
        assertNull(WebRecipeImport.link("lentil soup"))
        assertNull(WebRecipeImport.link(""))
    }
}
