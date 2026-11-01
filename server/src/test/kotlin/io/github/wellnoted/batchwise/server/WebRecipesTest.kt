package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.auth.TokenRecord
import io.github.wellnoted.batchwise.server.auth.Tokens
import io.github.wellnoted.batchwise.server.store.FileStore
import io.github.wellnoted.batchwise.server.web.PageFetcher
import io.github.wellnoted.batchwise.server.web.batchWiseModule
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The browser's recipe screens: photos by upload, and recipe tools through /api/tools. */
class WebRecipesTest {
    private val phone = "bw_web_phone"
    private val agent = "bw_web_agent"

    private fun jpeg(): ByteArray {
        val img = BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB)
        return ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
    }

    private fun withServer(block: suspend HttpClient.(FileStore) -> Unit) {
        val dir = Files.createTempDirectory("bw-web-recipes")
        val store = FileStore(dir)
        val service = BatchWiseService(store)
        runBlocking {
            service.submit(Principal.admin("setup", "setup"), "seed", listOf(
                Change.UpsertFood(Food("chicken", "Chicken breast", Nutrients(kcal = 120.0, proteinG = 22.5, fatG = 2.6))),
                Change.UpsertFood(Food("rice", "Rice, cooked", Nutrients(kcal = 130.0, proteinG = 2.7, fatG = 0.3, carbsTotalG = 28.2))),
                Change.UpsertRecipe(Recipe("bowl", "Chicken Rice Bowl", 4.0, listOf(
                    RecipeIngredient("Chicken breast", "chicken", 600.0, MeasureUnit.G, role = Role.PROTEIN),
                    RecipeIngredient("Rice", "rice", 800.0, MeasureUnit.G, role = Role.CARB),
                    RecipeIngredient("Mystery sauce", null, 2.0, MeasureUnit.TBSP),
                ))),
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
            ))
            store.updateTokens {
                it + TokenRecord("ph", "Laptop", Tokens.hash(phone), Tokens.parseScopes(listOf("all=direct")), admin = true, createdAt = "t") +
                    TokenRecord("ag", "claude", Tokens.hash(agent), Tokens.DEFAULT_AGENT_SCOPES, createdAt = "t")
            }
        }
        testApplication {
            application { batchWiseModule(service, Config.fromEnv(mapOf("BATCHWISE_DATA_DIR" to dir.toString())), PageFetcher()) }
            client.block(store)
        }
    }

    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    private suspend fun HttpClient.tool(name: String, args: String): HttpResponse = post("/api/tools/$name") { bearerAuth(phone); setBody(args) }

    @Test
    fun aPhotoUploadIsStoredAndBecomesTheRecipesPhoto() = withServer { store ->
        val bytes = jpeg()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val r = post("/api/recipes/bowl/photo") { bearerAuth(phone); header(HttpHeaders.ContentType, "image/jpeg"); setBody(bytes) }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        assertEquals("applied", json(r.bodyAsText())["status"]!!.jsonPrimitive.content)
        assertEquals(sha, store.snapshot.data.recipeImages["bowl"])
        assertTrue(get("/api/images/$sha") { bearerAuth(phone) }.readRawBytes().contentEquals(bytes))

        // The header must match what the bytes are, and an agent can't do it this way.
        assertEquals(HttpStatusCode.UnsupportedMediaType, post("/api/recipes/bowl/photo") { bearerAuth(phone); header(HttpHeaders.ContentType, "image/png"); setBody(bytes) }.status)
        assertEquals(HttpStatusCode.UnsupportedMediaType, post("/api/recipes/bowl/photo") { bearerAuth(phone); header(HttpHeaders.ContentType, "text/plain"); setBody("hi") }.status)
        assertEquals(HttpStatusCode.Forbidden, post("/api/recipes/bowl/photo") { bearerAuth(agent); header(HttpHeaders.ContentType, "image/jpeg"); setBody(bytes) }.status)
        assertEquals(HttpStatusCode.NotFound, post("/api/recipes/nope/photo") { bearerAuth(phone); header(HttpHeaders.ContentType, "image/jpeg"); setBody(bytes) }.status)

        assertEquals(HttpStatusCode.OK, delete("/api/recipes/bowl/photo") { bearerAuth(phone) }.status)
        assertNull(store.snapshot.data.recipeImages["bowl"])
    }

    @Test
    fun theRecipeToolsWorkForTheBrowser() = withServer { store ->
        val found = json(tool("search_recipes", """{"query":"rice","limit":10,"offset":0}""").bodyAsText())["result"]!!.jsonArray
        assertEquals("bowl", found.single().jsonObject["id"]!!.jsonPrimitive.content)

        val detail = json(tool("get_recipe", """{"id":"bowl","people":["thomas"]}""").bodyAsText())["result"]!!.jsonObject
        assertEquals("Chicken Rice Bowl", detail["recipe"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        assertEquals("thomas", detail["portions"]!!.jsonArray.single().jsonObject["personId"]!!.jsonPrimitive.content)

        val edited = tool("save_recipe", """{"recipe":{"id":"bowl","title":"Chicken & Rice Bowl","servings":4,"ingredients":[
            {"name":"Chicken breast","quantity":600,"unit":"G"},{"name":"Rice","quantity":800,"unit":"G"}],"steps":[{"text":"Cook the rice"},{"text":"Grill the chicken"}]}}""")
        assertEquals(HttpStatusCode.OK, edited.status, edited.bodyAsText())
        assertEquals("Chicken & Rice Bowl", store.snapshot.library.recipes.single { it.id == "bowl" }.title)

        assertEquals(HttpStatusCode.OK, tool("categorize_recipes", """{"recipe_ids":["bowl"],"category":"main"}""").status)

        val foods = json(tool("search_foods", """{"query":"chicken"}""").bodyAsText())["result"]!!
        assertTrue("chicken" in foods.toString())
        val matched = tool("confirm_ingredient_match", """{"name":"Mystery sauce","food_id":"rice"}""")
        assertEquals(HttpStatusCode.OK, matched.status, matched.bodyAsText())
    }
}
