package io.github.wellnoted.batchwise.web

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Answers tool calls by name, recording each request body. */
private class Tools : Transport {
    val bodies = mutableListOf<Pair<String, String>>()
    val answers = mutableMapOf<String, ArrayDeque<HttpResult>>()

    fun on(tool: String, status: Int, body: String) {
        answers.getOrPut(tool) { ArrayDeque() }.addLast(HttpResult(status, body))
    }

    override suspend fun send(method: String, path: String, body: String?, headers: Map<String, String>): HttpResult {
        val tool = path.removePrefix("/api/tools/")
        bodies += tool to (body ?: "")
        val q = answers[tool] ?: return HttpResult(404, """{"error":"no tool $tool"}""")
        return if (q.size > 1) q.removeFirst() else q.first()
    }
}

private fun dishes(from: Int, n: Int) = (from until from + n).joinToString(",", "[", "]") { """{"id":"r$it","title":"Recipe $it","category":"main"}""" }

private const val RECIPE = """{"result":{"recipe":{"id":"bowl","title":"Chicken Rice Bowl","servings":4.0,
  "ingredients":[{"name":"Chicken breast","foodId":"chicken","quantity":600.0,"unit":"G","role":"PROTEIN"},{"name":"Mystery sauce","quantity":2.0,"unit":"TBSP"}],
  "steps":[{"text":"Cook the rice","annotation":null},{"text":"Grill the chicken"}],"tags":["meal:main"]},
  "prep":"bulk","image":"abc","portions":[{"personId":"thomas","kcal":650.0,"lines":[{"index":0,"name":"Chicken breast","text":"180 g Chicken breast"}]}]}}"""

class RecipeModelsTest {
    @Test
    fun theListPagesThroughTheLibrary() = runTest {
        val tools = Tools().apply {
            on("search_recipes", 200, """{"result":${dishes(0, 50)}}""")
            on("search_recipes", 200, """{"result":${dishes(50, 12)}}""")
        }
        val list = RecipeListModel(BatchWiseApi(tools))
        list.query = " chili "
        list.category = Category.MAIN
        list.search()
        assertEquals(50, list.results.size)
        assertTrue(list.hasMore)
        list.loadMore()
        assertEquals(62, list.results.size)
        assertFalse(list.hasMore)
        val second = Json.parseToJsonElement(tools.bodies[1].second).jsonObject
        assertEquals("chili", second["query"]!!.jsonPrimitive.content)
        assertEquals("main", second["category"]!!.jsonPrimitive.content)
        assertEquals("50", second["offset"]!!.jsonPrimitive.content)
    }

    @Test
    fun aRecipeLoadsWithPortionsAndSavesWhole() = runTest {
        val tools = Tools().apply {
            on("get_recipe", 200, RECIPE)
            on("save_recipe", 200, """{"result":{"status":"applied","changes":[]}}""")
        }
        val model = RecipeDetailModel(BatchWiseApi(tools))
        model.load("bowl", listOf("thomas"), "2026-11-01", "dinner")
        val d = model.detail!!
        assertEquals("abc", d.image)
        assertEquals(650.0, d.portions.single().kcal)
        assertNull(d.recipe.ingredients[1].foodId)

        // Editing the title keeps the food links and roles the form doesn't show.
        model.save(d.recipe.copy(title = "Chicken & Rice Bowl"))
        val saved = Json.parseToJsonElement(tools.bodies.first { it.first == "save_recipe" }.second).jsonObject["recipe"]!!.jsonObject
        assertEquals("Chicken & Rice Bowl", saved["title"]!!.jsonPrimitive.content)
        val chicken = saved["ingredients"]!!.jsonArray.first().jsonObject
        assertEquals("chicken", chicken["foodId"]!!.jsonPrimitive.content)
        assertEquals("PROTEIN", chicken["role"]!!.jsonPrimitive.content)
        assertEquals("Saved", model.note)
        assertEquals("get_recipe", tools.bodies.last().first, "it reloads after saving")
    }

    @Test
    fun forkingReturnsTheNewRecipe() = runTest {
        val tools = Tools().apply {
            on("get_recipe", 200, RECIPE)
            on("fork_recipe", 200, """{"result":{"recipeId":"bowl-1a2b3c","result":{"status":"applied","changes":[]}}}""")
        }
        val model = RecipeDetailModel(BatchWiseApi(tools))
        model.load("bowl", listOf("thomas"), "2026-11-01", "dinner")
        assertEquals("bowl-1a2b3c", model.fork("My bowl"))
    }

    @Test
    fun refusalsAreShownNotThrown() = runTest {
        val tools = Tools().apply {
            on("get_recipe", 200, RECIPE)
            on("set_meal", 400, """{"error":"Error: thomas isn't in this household"}""")
        }
        val model = RecipeDetailModel(BatchWiseApi(tools))
        model.load("bowl", listOf("thomas"), "2026-11-01", "dinner")
        assertNull(model.plan("2026-11-02", "dinner", listOf("thomas")))
        assertEquals("Error: thomas isn't in this household", model.error)
    }

    @Test
    fun foodSearchAndConfirmingAMatch() = runTest {
        val tools = Tools().apply {
            on("get_recipe", 200, RECIPE)
            on("search_foods", 200, """{"result":[{"foodId":"usda:1","name":"Hot sauce","kcalPer100g":11.0,"category":"Spices"}]}""")
            on("confirm_ingredient_match", 200, """{"result":{"status":"applied","changes":[]}}""")
        }
        val model = RecipeDetailModel(BatchWiseApi(tools))
        model.load("bowl", listOf("thomas"), "2026-11-01", "dinner")
        val foods = model.searchFoods("mystery sauce")
        assertEquals("Hot sauce", foods.single().name)
        model.confirmMatch("Mystery sauce", "usda:1")
        val body = Json.parseToJsonElement(tools.bodies.first { it.first == "confirm_ingredient_match" }.second).jsonObject
        assertEquals("Mystery sauce", body["name"]!!.jsonPrimitive.content)
        assertEquals("usda:1", body["food_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun reviewListsNamesAndReloadsAfterAChoice() = runTest {
        val tools = Tools().apply {
            on("list_pending_matches", 200, """{"result":{"total":2,"names":[{"kind":"recipe","name":"fish sauce","recipeLines":3,"inventoryItems":0,"candidates":[{"foodId":"f1","name":"Fish sauce"}]}],"note":"x"}}""")
            on("list_pending_matches", 200, """{"result":{"total":1,"names":[],"note":"x"}}""")
            on("confirm_ingredient_match", 200, """{"result":{"status":"applied","changes":[]}}""")
        }
        val review = ReviewModel(BatchWiseApi(tools))
        review.load()
        assertEquals("fish sauce", review.pending!!.names.single().name)
        review.confirm("fish sauce", "f1")
        assertEquals(1, review.pending!!.total)
    }

    @Test
    fun importingMatchesTheNewRecipes() = runTest {
        val tools = Tools().apply {
            on("import_recipe_url", 200, """{"result":{"recipeIds":"web-a, web-b","titles":"A, B","result":{"status":"applied","changes":[]}}}""")
            on("match_ingredients", 200, """{"result":{"recipesChecked":1,"recipesChanged":1,"linesMatched":5,"status":"applied"}}""")
        }
        assertEquals(listOf("web-a", "web-b"), importFromUrl(BatchWiseApi(tools), " https://example.com/chili "))
        assertEquals(2, tools.bodies.count { it.first == "match_ingredients" })
        assertTrue("\"https://example.com/chili\"" in tools.bodies.first().second)
    }
}
