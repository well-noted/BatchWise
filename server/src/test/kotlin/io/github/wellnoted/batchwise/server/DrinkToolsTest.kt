package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.FoodTrait
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.FileStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Drinks paired with recipes, drink recipes and who avoids alcohol, over MCP. Recipes, foods and people are invented. */
class DrinkToolsTest {
    private val admin = Principal.admin("x", "x")
    private val gin = Food("food:gin", "Gin", Nutrients(kcal = 263.0), traits = setOf(FoodTrait.ALCOHOL))
    private val tonic = Food("food:tonic", "Tonic water", Nutrients(kcal = 34.0, carbsTotalG = 8.8))
    private val salmon = Food("food:salmon", "Salmon fillet", Nutrients(kcal = 208.0, proteinG = 20.0, fatG = 13.0), traits = setOf(FoodTrait.FISH), defaultRole = Role.PROTEIN)
    private val dinner = Recipe(
        "salmon", "Test Baked Salmon", 2.0,
        listOf(RecipeIngredient("Salmon", salmon.id, 400.0, MeasureUnit.G, role = Role.PROTEIN)), tags = setOf("meal:main"),
    )
    private val gt = Recipe(
        "gin-tonic", "Test Gin and Tonic", 1.0,
        listOf(RecipeIngredient("Gin", gin.id, 50.0, MeasureUnit.ML), RecipeIngredient("Tonic", tonic.id, 150.0, MeasureUnit.ML)),
        tags = setOf("meal:drink"),
    )
    private val untagged = Recipe("spritz", "Test Elderflower Spritz", 1.0, listOf(RecipeIngredient("Tonic", tonic.id, 150.0, MeasureUnit.ML)))

    private fun harness(scopes: List<String> = listOf("all=direct")) = ToolHarness("2026-10-26T18:00:00", scopes).also { h ->
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertPerson(Person("kid", "Kid", kcalOverride = 1400.0, child = true)),
                Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1600.0, restrictions = listOf(Restriction(DietRule.NO_ALCOHOL, Severity.PREFERENCE)))),
                Change.UpsertFood(gin), Change.UpsertFood(tonic), Change.UpsertFood(salmon),
                Change.UpsertRecipe(dinner), Change.UpsertRecipe(gt), Change.UpsertRecipe(untagged),
            ))
        }
    }

    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content
    private fun pairings(h: ToolHarness) = h.service.recipe("salmon").pairings

    @Test
    fun pairingsAreSavedAddedToAndShownOnTheRecipe() {
        val h = harness()
        h.run { call, _, _ ->
            val set = call("set_recipe_pairings", """{"recipe_id":"salmon","pairings":[{"name":"Gin and tonic","recipe_id":"gin-tonic"},{"name":"Albariño","note":"Fresh next to the fish","serving_ml":150,"abv":12.5,"kcal":120}]}""")
            assertFalse(set.isError, set.text)
            assertEquals("applied", set.obj["result"]!!.jsonObject.str("status"))
            assertEquals(
                listOf(
                    DrinkPairing("Gin and tonic", alcoholic = true, recipeId = "gin-tonic"),
                    DrinkPairing("Albariño", "Fresh next to the fish", alcoholic = true, servingMl = 150.0, abv = 12.5, kcal = 120.0),
                ),
                pairings(h), "a drink recipe with gin, or an abv, makes a pairing alcoholic",
            )

            val added = call("set_recipe_pairings", """{"recipe_id":"salmon","add":true,"pairings":[{"name":"albariño"},{"name":"Dry white wine","alcoholic":true}]}""")
            assertFalse(added.isError, added.text)
            assertEquals(listOf("Gin and tonic", "Albariño", "Dry white wine"), pairings(h).map { it.name })
            assertEquals("unchanged", call("set_recipe_pairings", """{"recipe_id":"salmon","add":true,"pairings":[{"name":"Dry white wine"}]}""").obj.str("status"))

            val shown = call("get_recipe", """{"id":"salmon"}""").obj
            val first = shown["pairings"]!!.jsonArray[0].jsonObject
            assertEquals("Test Gin and Tonic", first.str("recipeTitle"))
            assertTrue(first["alcoholic"]!!.jsonPrimitive.boolean)
            assertFalse(shown["alcoholic"]!!.jsonPrimitive.boolean)
            val wine = shown["pairings"]!!.jsonArray[1].jsonObject
            assertEquals(14.8, wine["alcoholG"]!!.jsonPrimitive.content.toDouble(), "150 ml at 12.5%")
            assertEquals(120.0, wine["kcal"]!!.jsonPrimitive.content.toDouble())
            assertTrue(call("get_recipe", """{"id":"gin-tonic"}""").obj["alcoholic"]!!.jsonPrimitive.boolean)

            // Saving the recipe again without pairings keeps them.
            assertFalse(call("save_recipe", """{"recipe":{"id":"salmon","title":"Test Baked Salmon, lemon","servings":2,"ingredients":[]}}""").isError)
            assertEquals(3, pairings(h).size)

            val cleared = call("set_recipe_pairings", """{"recipe_id":"salmon","pairings":[]}""")
            assertFalse(cleared.isError, cleared.text)
            assertEquals(emptyList(), pairings(h))
        }
    }

    @Test
    fun badPairingsAreRefusedInPlainWords() {
        val h = harness()
        h.run { call, _, _ ->
            val noRecipe = call("set_recipe_pairings", """{"recipe_id":"nope","pairings":[{"name":"Water"}]}""")
            assertTrue(noRecipe.isError && "nope" in noRecipe.text, noRecipe.text)
            val noDrink = call("set_recipe_pairings", """{"recipe_id":"salmon","pairings":[{"name":"Mystery","recipe_id":"gone"}]}""")
            assertTrue(noDrink.isError && "no recipe gone" in noDrink.text, noDrink.text)
            assertTrue(call("set_recipe_pairings", """{"recipe_id":"salmon","pairings":[{"note":"no name"}]}""").isError)
            assertTrue(call("set_recipe_pairings", """{"recipe_id":"salmon","pairings":[{"name":"Itself","recipe_id":"salmon"}]}""").isError)
            assertTrue(call("set_recipe_pairings", """{"recipe_id":"salmon"}""").isError)
            // Pairings are drinks with alcohol: tea and soft drinks go on the day with add_drink instead.
            val soda = call("set_recipe_pairings", """{"recipe_id":"salmon","pairings":[{"name":"Cucumber soda"}]}""")
            assertTrue(soda.isError && "add_drink" in soda.text, soda.text)
            assertTrue(call("set_recipe_pairings", """{"recipe_id":"salmon","pairings":[{"name":"Virgin mojito","abv":0}]}""").isError)
            assertTrue(call("set_recipe_pairings", """{"recipe_id":"salmon","pairings":[{"name":"Moonshine","abv":150}]}""").isError)
        }
        assertEquals(emptyList(), pairings(h))
    }

    @Test
    fun anAgentWithoutRecipeRightsProposesAndItCanBeUndone() = runBlocking<Unit> {
        val h = harness(listOf("all=propose"))
        h.run { call, _, _ ->
            val reply = call("set_recipe_pairings", """{"recipe_id":"salmon","pairings":[{"name":"Pilsner"}]}""")
            assertEquals("proposed", reply.obj["result"]!!.jsonObject.str("status"), reply.text)
            assertEquals(emptyList(), pairings(h))
            h.service.decide(admin, reply.obj["result"]!!.jsonObject.str("proposalId"), approve = true)
        }
        assertEquals(listOf("Pilsner"), pairings(h).map { it.name })

        val more = h.service.setPairings(admin, "salmon", listOf(DrinkPairing("Dry cider", alcoholic = true)), add = true)!!
        assertEquals(listOf("Pilsner", "Dry cider"), pairings(h).map { it.name })
        // The sync feed carries the whole recipe, so every app version understands it.
        val event = h.service.syncChanges(admin, 0, 500).events.last()
        assertEquals(listOf<Change>(Change.UpsertRecipe(h.service.recipe("salmon"))), event.changes)
        h.service.undo(admin, more.auditId!!)
        assertEquals(listOf("Pilsner"), pairings(h).map { it.name })

        // And it all survives a restart.
        val reopened = BatchWiseService(FileStore(h.dir))
        assertEquals(listOf("Pilsner"), reopened.recipe("salmon").pairings.map { it.name })
    }

    @Test
    fun theHouseholdSaysWhoAvoidsAlcohol() {
        val h = harness()
        h.run { call, _, _ ->
            val people = call("get_household", "{}").obj["people"]!!.jsonArray.associate { it.jsonObject.str("id") to it.jsonObject }
            assertFalse(people["thomas"]!!["avoidsAlcohol"]!!.jsonPrimitive.boolean)
            assertTrue(people["kid"]!!["child"]!!.jsonPrimitive.boolean)
            assertTrue(people["kid"]!!["avoidsAlcohol"]!!.jsonPrimitive.boolean)
            assertFalse(people["ande"]!!["child"]!!.jsonPrimitive.boolean)
            assertTrue(people["ande"]!!["avoidsAlcohol"]!!.jsonPrimitive.boolean)
        }
    }

    @Test
    fun drinksAreACategoryToSearchAndFile() {
        val h = harness()
        h.run { call, _, _ ->
            val drinks = call("search_recipes", """{"category":"drink"}""").json.jsonArray.map { it.jsonObject }
            assertEquals(setOf("gin-tonic", "spritz"), drinks.map { it.str("id") }.toSet())
            assertTrue(drinks.all { it.str("category") == "drink" })

            val open = call("list_uncategorized", "{}").obj["dishes"]!!.jsonArray.map { it.jsonObject }
            assertEquals("drink", open.single { it.str("id") == "spritz" }.str("guess"))

            assertFalse(call("categorize_recipes", """{"recipe_ids":["spritz"],"category":"drinks"}""").isError)
            assertTrue("meal:drink" in h.service.recipe("spritz").tags)
            assertTrue(call("search_recipes", """{"category":"cocktail"}""").isError)
        }
    }
}
