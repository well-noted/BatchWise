package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.ProposalStatus
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** swap_ingredient over MCP: dry run, applying, the proposal path and the three scopes. Recipes are invented. */
class SwapIngredientToolTest {
    private val admin = Principal.admin("x", "x")
    private val wheat = Food("food:wws", "Whole wheat spaghetti", Nutrients(kcal = 350.0), defaultRole = Role.CARB)
    private val banza = Food("food:banza", "Banza chickpea spaghetti", Nutrients(kcal = 360.0), defaultRole = Role.CARB)

    private fun recipe(id: String, title: String, vararg ingredients: RecipeIngredient, steps: List<String> = emptyList()) =
        Recipe(id, title, 4.0, ingredients.toList(), steps.map { Step(it) })

    private fun pasta(name: String = "whole wheat spaghetti", food: String? = wheat.id) = RecipeIngredient(name, food, 200.0, MeasureUnit.G, role = Role.CARB)

    private val bolognese = recipe("bolognese", "Spaghetti Bolognese", pasta(), steps = listOf("Boil the whole wheat spaghetti.", "Serve."))
    private val primavera = recipe("primavera", "Pasta Primavera", pasta(food = null), steps = listOf("Toss the whole wheat spaghetti with the vegetables."))
    private val lasagna = recipe("lasagna", "Lasagna", pasta("lasagna sheets"), steps = listOf("Layer the lasagna sheets."))
    private val salad = recipe("salad", "Green salad", RecipeIngredient("lettuce", null, 1.0, MeasureUnit.ITEM))

    private fun harness(scopes: List<String> = listOf("all=direct")) = ToolHarness("2026-10-30T08:00:00", scopes).also { h ->
        runBlocking {
            h.service.submit(
                admin, "seed",
                listOf(Change.UpsertFood(wheat), Change.UpsertFood(banza)) + listOf(bolognese, primavera, lasagna, salad).map { Change.UpsertRecipe(it) },
            )
        }
    }

    private fun JsonObject.int(k: String) = this[k]!!.jsonPrimitive.int
    private fun JsonObject.text(k: String) = this[k]!!.jsonPrimitive.content

    private val args = """"old_food":"Whole wheat spaghetti","new_food":"food:banza","exclude_text":["lasagna"]"""

    @Test
    fun dryRunIsTheDefaultAndSavesNothing() {
        val h = harness()
        h.run { call, _, _ ->
            val r = call("swap_ingredient", """{$args,"all":true}""")
            assertFalse(r.isError, r.text)
            assertEquals(true, r.obj["dry_run"]!!.jsonPrimitive.content.toBoolean())
            assertEquals(2, r.obj.int("recipes_changed"))
            assertEquals(2, r.obj.int("lines_changed"))
            val first = r.obj["recipes"]!!.jsonArray.map { it.jsonObject }.first { it.text("recipe_id") == "bolognese" }
            assertEquals("Boil the Banza chickpea spaghetti.", first["text_edits"]!!.jsonArray.map { it.jsonObject }.first { it.text("where") == "step 1" }.text("after"))
            assertEquals("Whole wheat spaghetti", r.obj["old_food"]!!.jsonObject.text("name"))
            assertTrue(r.obj["skipped"]!!.jsonArray.any { it.jsonObject.text("recipe_id") == "lasagna" })
            assertEquals(bolognese, h.service.recipe("bolognese"))
            assertTrue(r.obj["result"] == null)
        }
    }

    @Test
    fun applyingRelinksRenamesAndLeavesExclusionsAlone() {
        val h = harness()
        val before = h.service.store.lastSeq
        h.run { call, _, _ ->
            val r = call("swap_ingredient", """{$args,"all":true,"dry_run":false}""")
            assertFalse(r.isError, r.text)
            assertEquals("applied", r.obj["result"]!!.jsonObject.text("status"))
            val b = h.service.recipe("bolognese")
            assertEquals(banza.id, b.ingredients[0].foodId)
            assertEquals("Banza chickpea spaghetti", b.ingredients[0].name)
            assertEquals("Boil the Banza chickpea spaghetti.", b.steps[0].text)
            assertEquals(200.0, b.ingredients[0].quantity)
            assertEquals(banza.id, h.service.recipe("primavera").ingredients[0].foodId)
            assertEquals(lasagna, h.service.recipe("lasagna"))
            assertEquals(salad, h.service.recipe("salad"))
            // Two recipes, one change set.
            assertEquals(before + 1, h.service.store.lastSeq)
        }
    }

    @Test
    fun aHouseholdThatReviewsGetsOneProposalForAllTheRecipes() {
        val h = harness(listOf("recipes=propose"))
        h.run { call, _, _ ->
            val r = call("swap_ingredient", """{$args,"all":true,"dry_run":false}""")
            assertFalse(r.isError, r.text)
            assertEquals("proposed", r.obj["result"]!!.jsonObject.text("status"))
            val pending = h.service.store.proposals.filter { it.status == ProposalStatus.PENDING }
            assertEquals(1, pending.size)
            assertEquals(listOf("bolognese", "primavera"), pending.single().changes.map { (it as Change.UpsertRecipe).recipe.id }.sorted())
            assertEquals(bolognese, h.service.recipe("bolognese"))
        }
    }

    @Test
    fun scopeByIdsListsRecipesThatDontUseTheFoodAndRefusesUnknownIds() {
        val h = harness()
        h.run { call, _, _ ->
            val r = call("swap_ingredient", """{"old_food":"food:wws","new_food":"food:banza","recipe_ids":["bolognese","salad"],"dry_run":false}""")
            assertEquals(1, r.obj.int("recipes_changed"))
            assertTrue(r.obj["skipped"]!!.jsonArray.single().jsonObject.text("reason").contains("doesn't use"))
            assertEquals(null, h.service.recipe("primavera").ingredients[0].foodId)

            val bad = call("swap_ingredient", """{"old_food":"food:wws","new_food":"food:banza","recipe_ids":["nope"]}""")
            assertTrue(bad.isError)
            assertTrue(bad.text.contains("nope"))
        }
    }

    @Test
    fun scopeBySearchOnlyLooksAtMatchingRecipes() {
        val h = harness()
        h.run { call, _, _ ->
            val r = call("swap_ingredient", """{"old_food":"food:wws","new_food":"food:banza","search":"primavera","dry_run":false}""")
            assertFalse(r.isError, r.text)
            assertEquals(1, r.obj.int("recipes_changed"))
            assertEquals(banza.id, h.service.recipe("primavera").ingredients[0].foodId)
            assertEquals(wheat.id, h.service.recipe("bolognese").ingredients[0].foodId)
        }
    }

    @Test
    fun aScopeIsRequiredAndFoodNamesMustBeClear() {
        val h = harness()
        h.run { call, _, _ ->
            assertTrue(call("swap_ingredient", """{"old_food":"food:wws","new_food":"food:banza"}""").isError)
            assertTrue(call("swap_ingredient", """{"old_food":"food:wws","new_food":"food:banza","all":true,"search":"x"}""").isError)
            val vague = call("swap_ingredient", """{"old_food":"spaghetti","new_food":"food:banza","all":true}""")
            assertTrue(vague.isError)
            assertTrue(vague.text.contains("food:wws"), vague.text)
            assertTrue(call("swap_ingredient", """{"old_food":"food:wws","new_food":"food:nothing","all":true}""").isError)
        }
    }
}
