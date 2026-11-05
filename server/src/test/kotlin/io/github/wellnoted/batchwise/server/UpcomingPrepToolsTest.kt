package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.server.auth.Principal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Cooking dried beans ahead of a meal, over MCP: the template, upcoming_prep, the setting and the shopping list. Foods, recipes and people are invented. */
class UpcomingPrepToolsTest {
    private val admin = Principal.admin("phone", "phone")

    // 2026-10-26 is a Monday.
    private val now = "2026-10-26T09:00:00"

    private fun food(id: String, name: String) = Food(id, name, Nutrients(kcal = 130.0, proteinG = 8.0, fatG = 0.5, carbsTotalG = 23.0), defaultRole = Role.PROTEIN)
    private val canned = food("food:canned-black", "Beans, black, mature seeds, canned")
    private val cooked = food("food:cooked-black", "Beans, black, mature seeds, cooked, boiled")
    private val rice = food("food:rice", "Rice, cooked")
    private val chili = Recipe(
        "chili", "Test bean chili", 4.0,
        listOf(
            RecipeIngredient("Canned black beans", canned.id, 3.0, MeasureUnit.CAN, role = Role.PROTEIN),
            RecipeIngredient("Cooked rice", rice.id, 400.0, MeasureUnit.G, role = Role.CARB),
        ),
    )

    private fun dinner(date: String) = PlanEntry.ofRecipe(date, "dinner", "chili", listOf(Attendee("robin")))

    private fun seeded(vararg more: Change): ToolHarness {
        val h = ToolHarness(now)
        runBlocking {
            h.service.submit(
                admin, "seed",
                listOf<Change>(
                    Change.UpsertPerson(Person("robin", "Robin", kcalOverride = 2100.0)),
                    Change.UpsertFood(canned), Change.UpsertFood(cooked), Change.UpsertFood(rice), Change.UpsertRecipe(chili),
                    Change.UpsertPlanEntry(dinner("2026-10-29")),
                ) + more,
            )
        }
        return h
    }

    private fun ToolHarness.item(id: String) = service.snapshot.data.inventory.first { it.id == id }
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    @Test
    fun theTemplateIsListedAndTheOldOnesAreUnchanged() {
        seeded().run { call, _, _ ->
            val templates = call("process_templates", "{}").json.jsonArray.map { it.jsonObject }
            assertEquals(listOf("kombucha", "sauerkraut", "sourdough-starter", "cook-dried-beans"), templates.map { it.str("template") })
            val beans = templates.last()
            assertEquals(listOf("Pressure cook", "Pressure release", "Cool and box"), beans["stages"]!!.jsonArray.map { it.jsonObject.str("name") })
            // The older templates carry no hours and no optional flag.
            assertTrue(templates.first()["stages"]!!.jsonArray.all { it.jsonObject["hours"] == null && it.jsonObject["optional"] == null })
        }
    }

    @Test
    fun nothingIsPromptedUntilTheHouseholdTurnsItOn() {
        seeded().run { call, _, _ ->
            assertEquals("false", call("get_household", "{}").obj.str("homemadeBeans"))
            val off = call("upcoming_prep", "{}").obj
            assertEquals("false", off.str("enabled"))
            assertTrue(off["items"]!!.jsonArray.isEmpty())
            assertTrue(off.str("note")!!.contains("hasn't turned on"))
            // The shopping list still has the canned beans, and no home-cooked section.
            val list = call("build_shopping_list", """{"from":"2026-10-26","to":"2026-11-01"}""").obj
            assertTrue(list.toString().contains("canned"))
            assertTrue(list["homeCooked"]!!.jsonArray.isEmpty())
        }
    }

    @Test
    fun equipmentIsSetAndReadByAssistants() {
        seeded().run { call, _, _ ->
            val before = call("get_household", "{}").obj
            assertEquals("false", before.str("equipmentSet"))
            assertEquals("applied", call("set_appliance", """{"type":"double oven","count":1}""").obj["status"]?.jsonPrimitive?.content)
            assertEquals("applied", call("set_appliance", """{"type":"instant_pot","count":1}""").obj["status"]?.jsonPrimitive?.content)
            assertEquals("applied", call("set_instant_pot_beans", """{"on":true}""").obj["status"]?.jsonPrimitive?.content)
            val h = call("get_household", "{}").obj
            assertEquals("true", h.str("equipmentSet"))
            assertEquals("true", h.str("instantPotBeans"))
            val counts = h["equipment"]!!.jsonArray.associate { it.jsonObject.str("type") to it.jsonObject.str("count") }
            assertEquals("1", counts["double_oven"])
            assertEquals("1", counts["instant_pot"])
            assertEquals("0", counts["oven"])
            val times = call("cooking_times", """{"query":"black beans"}""").json.jsonArray.first().jsonObject
            assertEquals("28", times.str("instant_pot_high_pressure_minutes"))
        }
    }

    @Test
    fun upcomingPrepForAPlannedMeal() {
        seeded().run { call, _, _ ->
            val set = call("set_homemade_beans", """{"on":true}""")
            assertEquals("applied", set.obj["status"]?.jsonPrimitive?.content)
            assertEquals("true", call("get_household", "{}").obj.str("homemadeBeans"))

            val out = call("upcoming_prep", "{}").obj
            assertEquals("true", out.str("enabled"))
            val item = out["items"]!!.jsonArray.single().jsonObject
            assertEquals("cook_beans", item.str("kind"))
            assertEquals("cook-dried-beans", item.str("process_template_id"))
            assertEquals("chili", item.str("for_recipe_id"))
            assertEquals("Test bean chili", item.str("for_recipe_name"))
            assertEquals("2026-10-29", item.str("meal_date"))
            assertEquals("dinner", item.str("occasion"))
            assertEquals("2026-10-29T18:00", item.str("meal_at"))
            assertEquals("2026-10-29T17:00", item.str("needed_by")) // the recipe starts an hour before dinner
            assertEquals("2026-10-29T15:57", item.str("start_by")) // 10 min to pressure + 28 cook + 20 release + 5 buffer before that
            assertEquals("upcoming", item.str("status"))
            assertEquals("black", item.str("bean_type"))
            val cookedG = item.str("needed_cooked_grams")!!.toDouble()
            val dryG = item.str("dry_grams")!!.toDouble()
            assertTrue(cookedG > 0)
            assertTrue(dryG * 2.3 >= cookedG - 1e-6 && dryG * 2.3 < cookedG + 60)

            // A ready-made call to start_process.
            val start = item["start_process"]!!.jsonObject
            assertEquals("start_process", start.str("tool"))
            val args = start["arguments"]!!.jsonObject
            assertEquals("cook-dried-beans", args.str("template"))
            assertEquals("black", args.str("bean_type"))
            assertEquals("G", args.str("unit"))
            assertEquals("false", args.str("soak"))
            assertEquals("20", args.str("release_minutes"))
            assertEquals(dryG, args.str("amount")!!.toDouble(), 1e-6)

            // Weights in the units asked for; the default is imperial.
            assertTrue(Regex("""\d+(\.\d)? (oz|lb)""").containsMatchIn(item.str("dry_text")!!), item.str("dry_text"))
            val metric = call("upcoming_prep", """{"units":"metric"}""").obj["items"]!!.jsonArray.single().jsonObject
            assertTrue(Regex("""\d+(\.\d)? (g|kg)""").containsMatchIn(metric.str("dry_text")!!), metric.str("dry_text"))
            assertTrue(metric.str("reason")!!.contains("Test bean chili"))

            // Looking only a day ahead doesn't reach Thursday; the user's clock decides what is overdue.
            assertTrue(call("upcoming_prep", """{"days_ahead":1}""").obj["items"]!!.jsonArray.isEmpty())
            val late = call("upcoming_prep", """{"now":"2026-10-29T16:30"}""").obj["items"]!!.jsonArray.single().jsonObject
            assertEquals("overdue", late.str("status"))
            assertTrue(call("upcoming_prep", """{"now":"2026-10-29T19:00"}""").obj["items"]!!.jsonArray.isEmpty())
            assertTrue(call("upcoming_prep", """{"days_ahead":99}""").text.contains("days_ahead"))
            // A longer release, or a soak, moves the start earlier.
            val slow = call("upcoming_prep", """{"release_minutes":35}""").obj["items"]!!.jsonArray.single().jsonObject
            assertEquals("2026-10-29T15:42", slow.str("start_by"))
            assertEquals("35", slow["start_process"]!!.jsonObject["arguments"]!!.jsonObject.str("release_minutes"))
            val soaked = call("upcoming_prep", """{"soak":true}""").obj["items"]!!.jsonArray.single().jsonObject
            assertEquals("2026-10-29T08:17", soaked.str("start_by"))
            assertEquals("true", soaked["start_process"]!!.jsonObject["arguments"]!!.jsonObject.str("soak"))
        }
    }

    @Test
    fun cookedBeansAtHomeCoverTheMeal() {
        val enough = InventoryItem("cooked", "Cooked black beans", cooked.id, Quantity(5000.0, MeasureUnit.G), StorageLocation.FRIDGE, expires = "2026-12-31", added = "2026-10-25")
        seeded(Change.SetHomemadeBeans(true), Change.UpsertInventoryItem(enough)).run { call, _, _ ->
            assertTrue(call("upcoming_prep", "{}").obj["items"]!!.jsonArray.isEmpty())
        }
    }

    @Test
    fun startingTheBatchFromTheItemAndFinishingItWithAnAmount() {
        val h = seeded(Change.SetHomemadeBeans(true))
        h.run { call, _, _ ->
            val item = call("upcoming_prep", "{}").obj["items"]!!.jsonArray.single().jsonObject
            val args = item["start_process"]!!.jsonObject["arguments"]!!.jsonObject.toString()

            val started = call("start_process", args)
            assertTrue(!started.isError, started.text)
            val id = started.obj["item"]!!.jsonObject.str("id")!!
            val batch = started.obj["item"]!!.jsonObject
            assertEquals("Cooked black beans", batch.str("name"))
            // Nothing is counted yet: no quantity, and the dry weight is only in the note.
            assertEquals(null, batch["quantity"])
            assertTrue(batch["process"]!!.jsonObject.str("notes")!!.contains("g dry"))
            assertEquals("cook-dried-beans", batch["process"]!!.jsonObject.str("templateId"))
            assertEquals("Pressure cook", batch["process"]!!.jsonObject["stages"]!!.jsonArray.first().jsonObject.str("name"))

            // Being cooked, it covers the meal, so the warning goes away.
            assertTrue(call("upcoming_prep", "{}").obj["items"]!!.jsonArray.isEmpty())

            // Soaking is an option: the soak comes first.
            val quick = call("start_process", """{"template":"cook-dried-beans","bean_type":"chickpea","soak":true,"release_minutes":30,"amount":8,"unit":"OZ"}""")
            assertTrue(!quick.isError, quick.text)
            assertEquals("Soak", quick.obj["item"]!!.jsonObject["process"]!!.jsonObject["stages"]!!.jsonArray.first().jsonObject.str("name"))
            assertTrue(quick.obj["item"]!!.jsonObject["process"]!!.jsonObject.str("notes")!!.contains("227 g dry"))
            assertTrue(quick.obj["item"]!!.jsonObject["process"]!!.jsonObject["stages"]!!.jsonArray.map { it.jsonObject.str("name") } == listOf("Soak", "Pressure cook", "Pressure release", "Cool and box"))
            assertTrue(call("start_process", """{"template":"cook-dried-beans","bean_type":"banana"}""").text.contains("bean_type is"))
            assertTrue(call("start_process", """{"template":"cook-dried-beans","amount":2,"unit":"CUP"}""").text.contains("dry weight"))

            // Finishing says how much it made; only then is it stock.
            assertTrue(!call("advance_process", """{"id":"$id"}""").isError)
            assertTrue(!call("advance_process", """{"id":"$id"}""").isError)
            val done = call("finish_process", """{"id":"$id","amount":900,"unit":"G","food_id":"${cooked.id}"}""")
            assertTrue(!done.isError, done.text)
            val stock = call("get_inventory", """{"location":"fridge"}""").json.jsonArray.map { it.jsonObject }.first { it.str("id") == id }
            assertEquals("fridge", stock.str("location")?.lowercase())
            assertEquals("900.0", h.item(id).quantity!!.amount.toString())
            assertTrue(h.item(id).process!!.finished != null)
        }
    }

    @Test
    fun theShoppingListLeavesOutCannedBeansACookedBatchCovers() {
        seeded(Change.SetHomemadeBeans(true)).run { call, _, _ ->
            val list = call("build_shopping_list", """{"from":"2026-10-26","to":"2026-11-01"}""").obj
            val text = list["stores"].toString()
            assertTrue(!text.contains("canned"), text) // not bought
            assertTrue(text.contains("Rice")) // the rest of the list is as before
            val covered = list["homeCooked"]!!.jsonArray.single().jsonObject
            assertTrue(covered.str("text")!!.startsWith("Covered by home-cooked beans"), covered.toString())
            assertTrue(covered.str("neededCookedGrams")!!.toDouble() > 0)
            assertTrue(covered["dryGramsToCook"] != null)
        }
    }
}
