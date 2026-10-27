package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.PrepStyle
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.SyncBatch
import io.github.wellnoted.batchwise.core.state.SyncPush
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.assistant.AssistantService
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

/** Recipes made fresh, ready to eat or prepped in bulk, over MCP. Recipes, foods and people are invented. */
class PrepToolsTest {
    private val admin = Principal.admin("x", "x")
    private val egg = Food("food:egg", "Egg", Nutrients(kcal = 143.0, proteinG = 12.6, fatG = 9.5, carbsTotalG = 0.7), unitWeightsG = mapOf("item" to 50.0), defaultRole = Role.PROTEIN)
    private val bread = Food("food:bread", "Rye bread", Nutrients(kcal = 259.0, proteinG = 8.5, fatG = 3.3, carbsTotalG = 48.0), unitWeightsG = mapOf("item" to 35.0), defaultRole = Role.CARB)
    private val beans = Food("food:beans", "Pinto beans, cooked", Nutrients(kcal = 143.0, proteinG = 9.0, fatG = 0.7, carbsTotalG = 26.0), defaultRole = Role.PROTEIN)
    private val toast = Recipe(
        "egg-toast", "Test Poached Egg on Rye", 1.0,
        listOf(
            RecipeIngredient("Eggs", egg.id, 2.0, MeasureUnit.ITEM, prep = "poached", role = Role.PROTEIN),
            RecipeIngredient("Rye bread", bread.id, 2.0, MeasureUnit.ITEM, prep = "toasted", role = Role.CARB),
        ),
        tags = setOf("meal:breakfast"),
    )
    private val kimchi = Food("food:kimchi", "Cabbage kimchi", Nutrients(kcal = 26.0, proteinG = 1.0, fatG = 0.5, carbsTotalG = 4.0))
    private val chili = Recipe(
        "chili", "Test Pinto Bean Chili", 4.0,
        listOf(RecipeIngredient("Pinto beans", beans.id, 900.0, MeasureUnit.G, prep = "drained", role = Role.PROTEIN)),
        tags = setOf("meal:main"),
    )

    private fun harness(scopes: List<String> = listOf("all=direct")) = ToolHarness("2026-10-26T07:00:00", scopes).also { h ->
        runBlocking {
            h.service.submit(admin, "seed", listOf(
                Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)),
                Change.UpsertFood(egg), Change.UpsertFood(bread), Change.UpsertFood(beans), Change.UpsertFood(kimchi),
                Change.UpsertRecipe(toast), Change.UpsertRecipe(chili),
                Change.UpsertInventoryItem(InventoryItem("eggs", "Eggs", egg.id, Quantity(12.0, MeasureUnit.ITEM))),
            ))
        }
    }

    private fun JsonObject.str(k: String) = this[k]!!.jsonPrimitive.content
    private fun prep(h: ToolHarness, id: String = "egg-toast") = h.service.recipe(id).prep

    @Test
    fun aRecipeIsMarkedFreshShownAndKeptWhenSaved() {
        val h = harness()
        h.run { call, _, _ ->
            val before = call("get_recipe", """{"id":"egg-toast"}""").obj
            assertEquals("bulk", before.str("prep"))
            assertEquals("fresh", before.str("prepGuess"), "poached eggs lean fresh")

            val set = call("set_recipe_prep", """{"recipe_id":"egg-toast","prep":"fresh"}""")
            assertFalse(set.isError, set.text)
            assertEquals("applied", set.obj["result"]!!.jsonObject.str("status"))
            assertEquals(PrepStyle.FRESH, prep(h))
            assertEquals("unchanged", call("set_recipe_prep", """{"recipe_id":"egg-toast","prep":"FRESH"}""").obj.str("status"))

            val after = call("get_recipe", """{"id":"egg-toast"}""").obj
            assertEquals("fresh", after.str("prep"))
            assertFalse("prepGuess" in after)
            val found = call("search_recipes", """{"query":"test"}""").json.jsonArray.associate { it.jsonObject.str("id") to it.jsonObject.str("prep") }
            assertEquals(mapOf("egg-toast" to "fresh", "chili" to "bulk"), found)

            // Saving without prep keeps it; prep, or the recipe's own field, changes it.
            assertFalse(call("save_recipe", """{"recipe":{"id":"egg-toast","title":"Test Poached Eggs on Rye","servings":1,"ingredients":[]}}""").isError)
            assertEquals(PrepStyle.FRESH, prep(h))
            assertFalse(call("save_recipe", """{"recipe":{"id":"egg-toast","title":"Test Poached Eggs on Rye","servings":1,"ingredients":[],"prep":"BULK"}}""").isError)
            assertEquals(PrepStyle.BULK, prep(h))
            assertFalse(call("save_recipe", """{"recipe":{"id":"slaw","title":"Test Slaw","servings":2,"ingredients":[]},"prep":"fresh"}""").isError)
            assertEquals(PrepStyle.FRESH, prep(h, "slaw"))
            assertFalse(call("save_recipe", """{"recipe":{"id":"soup","title":"Test Soup","servings":2,"ingredients":[]}}""").isError)
            assertEquals(PrepStyle.BULK, prep(h, "soup"))

            // A fork keeps the original's, unless it says otherwise.
            val fork = call("fork_recipe", """{"id":"slaw","title":"Test Slaw (no mayo)"}""").obj.str("recipeId")
            assertEquals(PrepStyle.FRESH, prep(h, fork))
            val bulkFork = call("fork_recipe", """{"id":"slaw","title":"Test Slaw to keep","prep":"bulk"}""").obj.str("recipeId")
            assertEquals(PrepStyle.BULK, prep(h, bulkFork))

            val bad = call("set_recipe_prep", """{"recipe_id":"egg-toast","prep":"sometimes"}""")
            assertTrue(bad.isError && "bulk, fresh or ready_to_eat" in bad.text, bad.text)
            assertTrue(call("set_recipe_prep", """{"recipe_id":"nope","prep":"fresh"}""").isError)
        }
    }

    @Test
    fun aPhoneThatDoesntKnowPrepCantTurnAFreshRecipeBackToBulk() = runBlocking<Unit> {
        val h = harness()
        h.service.setPrep(admin, "egg-toast", PrepStyle.FRESH)
        // An older app reads the recipe without prep, renames it, and pushes the whole recipe back.
        val renamed = toast.copy(title = "Test Poached Eggs on Rye")
        val pushed = h.service.syncPush(admin, SyncPush("old-phone", h.service.store.lastSeq, listOf(SyncBatch("Rename", "2026-10-26T08:00:00Z", listOf(Change.UpsertRecipe(renamed))))))
        assertEquals(1, pushed.applied.size, pushed.toString())
        assertEquals("Test Poached Eggs on Rye", h.service.recipe("egg-toast").title)
        assertEquals(PrepStyle.FRESH, prep(h))
        // A bulk recipe's upserts go through as they are.
        h.service.syncPush(admin, SyncPush("old-phone", h.service.store.lastSeq, listOf(SyncBatch("Rename", "2026-10-26T08:05:00Z", listOf(Change.UpsertRecipe(chili.copy(title = "Test Chili")))))))
        assertEquals("Test Chili", h.service.recipe("chili").title)
        assertEquals(PrepStyle.BULK, prep(h, "chili"))
    }

    @Test
    fun anAgentWithoutRecipeRightsProposesAndItUndoesAndSyncs() = runBlocking<Unit> {
        val h = harness(listOf("all=propose"))
        h.run { call, _, _ ->
            val reply = call("set_recipe_prep", """{"recipe_id":"egg-toast","prep":"fresh"}""")
            assertEquals("proposed", reply.obj["result"]!!.jsonObject.str("status"), reply.text)
            assertEquals(PrepStyle.BULK, prep(h))
            h.service.decide(admin, reply.obj["result"]!!.jsonObject.str("proposalId"), approve = true)
        }
        assertEquals(PrepStyle.FRESH, prep(h))

        val back = h.service.setPrep(admin, "egg-toast", PrepStyle.BULK)!!
        // The sync feed carries the whole recipe, so every app version understands it.
        val event = h.service.syncChanges(admin, 0, 500).events.last()
        assertEquals(listOf<Change>(Change.UpsertRecipe(h.service.recipe("egg-toast"))), event.changes)
        h.service.undo(admin, back.auditId!!)
        assertEquals(PrepStyle.FRESH, prep(h))
        assertEquals(PrepStyle.FRESH, BatchWiseService(FileStore(h.dir)).recipe("egg-toast").prep, "it survives a restart")
    }

    @Test
    fun plansPrepSessionsAndCookingFollowFresh() {
        val h = harness()
        runBlocking { h.service.setPrep(admin, "egg-toast", PrepStyle.FRESH) }
        h.run { call, _, _ ->
            val plan = call("create_plan", """{"from":"2026-10-27","to":"2026-10-29","occasions":["breakfast","dinner"],"people":{"thomas":["breakfast","dinner"]},"portions_per_cook":3}""").obj
            val chunks = plan["chunks"]!!.jsonArray.map { it.jsonObject }
            val breakfasts = chunks.filter { it.str("recipeId") == "egg-toast" }
            assertEquals(3, breakfasts.size, plan.toString())
            assertTrue(breakfasts.all { it["days"]!!.jsonArray.size == 1 && it["fresh"]!!.jsonPrimitive.boolean })
            val dinner = chunks.single { it.str("recipeId") == "chili" }
            assertEquals(3, dinner["days"]!!.jsonArray.size)
            assertFalse(dinner["fresh"]!!.jsonPrimitive.boolean)
            assertEquals(6, plan["entries"]!!.jsonPrimitive.content.toInt())
        }

        runBlocking {
            h.service.submit(admin, "plan", listOf("2026-10-26", "2026-10-27").flatMap { d ->
                listOf(
                    Change.UpsertPlanEntry(PlanEntry.ofRecipe(d, "breakfast", "egg-toast", listOf(Attendee("thomas")))),
                    Change.UpsertPlanEntry(PlanEntry.ofRecipe(d, "dinner", "chili", listOf(Attendee("thomas")))),
                )
            })
        }
        h.run { call, _, _ ->
            val session = call("prep_session", """{"recipe_ids":["egg-toast","chili"],"from":"2026-10-26"}""").obj
            assertTrue(session.toString().contains("Made fresh on the day: Test Poached Egg on Rye."), session.toString())
            assertFalse(session["recipes"]!!.toString().contains("egg-toast"), session.toString())

            val cooked = call("record_cooking", """{"recipe_ids":["egg-toast"],"from":"2026-10-26","to":"2026-10-27","date":"2026-10-26"}""").obj
            assertEquals("applied", cooked.str("status"), cooked.toString())
            assertEquals(0, cooked["leftovers"]!!.jsonArray.size)
            assertTrue(cooked["notes"]!!.jsonArray.any { "made fresh" in it.jsonPrimitive.content }, cooked.toString())
        }
        val breakfasts = h.service.plan("2026-10-26", "2026-10-27").filter { it.occasionId == "breakfast" }
        assertEquals(listOf("2026-10-26", null), breakfasts.map { it.cookedOn })
        assertTrue(h.service.snapshot.data.inventory.none { it.isLeftover })
    }

    @Test
    fun agentsAreToldWhatFreshMeans() {
        assertTrue("set_recipe_prep prep=fresh" in AssistantService.SYSTEM_PROMPT)
        assertTrue("made to order" in AssistantService.SYSTEM_PROMPT)
        assertTrue("prep=ready_to_eat" in AssistantService.SYSTEM_PROMPT)
    }

    @Test
    fun aSnackFromTheJarIsReadyToEatAndNeverPrepped() {
        val h = harness()
        h.run { call, _, _ ->
            // Saved the way the assistant saved the kimchi: one food, scooped from the jar.
            val saved = call(
                "save_recipe",
                """{"recipe":{"id":"kimchi-snack","title":"Test Kimchi","servings":1,"ingredients":[{"name":"Kimchi","foodId":"food:kimchi","quantity":70,"unit":"G","role":"FIXED"}],"steps":[{"text":"Scoop the kimchi from the jar"},{"text":"Serve cold"}],"tags":["meal:snack"]},"prep":"fresh"}""",
            )
            assertFalse(saved.isError, saved.text)
            assertEquals("ready_to_eat", call("get_recipe", """{"id":"kimchi-snack"}""").obj.str("prepGuess"))

            val set = call("set_recipe_prep", """{"recipe_id":"kimchi-snack","prep":"ready_to_eat"}""")
            assertFalse(set.isError, set.text)
            assertEquals("ready_to_eat", set.obj.str("prep"))
            assertEquals(PrepStyle.READY_TO_EAT, prep(h, "kimchi-snack"))
            assertEquals("ready_to_eat", call("get_recipe", """{"id":"kimchi-snack"}""").obj.str("prep"))
            assertFalse("prepGuess" in call("get_recipe", """{"id":"kimchi-snack"}""").obj)
            assertEquals("unchanged", call("set_recipe_prep", """{"recipe_id":"kimchi-snack","prep":"ready to eat"}""").obj.str("status"))
            assertTrue(set.obj["result"].toString().contains("ready to eat"), set.text)
        }
        runBlocking {
            h.service.submit(admin, "plan", listOf(
                Change.UpsertInventoryItem(InventoryItem("jar", "Kimchi", kimchi.id, Quantity(900.0, MeasureUnit.G))),
                Change.UpsertPlanEntry(PlanEntry.ofRecipe("2026-10-26", "snack1", "kimchi-snack", listOf(Attendee("thomas", amounts = mapOf("0" to Quantity(70.0, MeasureUnit.G)))))),
                Change.UpsertPlanEntry(PlanEntry.ofRecipe("2026-10-27", "snack1", "kimchi-snack", listOf(Attendee("thomas", amounts = mapOf("0" to Quantity(70.0, MeasureUnit.G)))))),
                Change.UpsertPlanEntry(PlanEntry.ofRecipe("2026-10-26", "dinner", "chili", listOf(Attendee("thomas")))),
            ))
        }
        h.run { call, _, _ ->
            val session = call("prep_session", """{"recipe_ids":["kimchi-snack","chili"],"from":"2026-10-26"}""").obj
            assertEquals(listOf("chili"), session["recipes"]!!.jsonArray.map { it.jsonObject.str("id") })
            assertFalse("Kimchi" in session.toString(), session.toString())

            // Cooking it boxes nothing; eating it takes it out of the jar.
            val cooked = call("record_cooking", """{"recipe_ids":["kimchi-snack"],"from":"2026-10-27","to":"2026-10-27","date":"2026-10-26"}""").obj
            assertEquals(0, cooked["leftovers"]!!.jsonArray.size, cooked.toString())
            val ate = call("mark_eaten", """{"entry_id":"2026-10-26:snack1:thomas"}""")
            assertFalse(ate.isError, ate.text)
        }
        assertEquals(830.0, h.service.snapshot.data.inventory.single { it.id == "jar" }.quantity!!.amount, 0.01)
        assertTrue(h.service.snapshot.data.inventory.none { it.isLeftover })
        assertEquals(listOf("2026-10-26", null), h.service.plan("2026-10-26", "2026-10-27").filter { it.occasionId == "snack1" }.map { it.cookedOn })

        // Logged after the fact with set_meal works the same.
        h.run { call, _, _ ->
            val logged = call("set_meal", """{"date":"2026-10-27","occasion":"snack1","people":["thomas"],"recipe_id":"kimchi-snack","eaten":true}""")
            assertFalse(logged.isError, logged.text)
        }
        assertTrue((h.service.snapshot.data.inventory.firstOrNull { it.id == "jar" }?.quantity?.amount ?: 0.0) < 830.0)
    }
}
