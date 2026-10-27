package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.ActivityLevel
import io.github.wellnoted.batchwise.core.people.Body
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.people.Sex
import io.github.wellnoted.batchwise.core.planning.BalanceSettings
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Calorie balancing on the phone: the Day view's targets, the assistant's tools, boxes and suggested calories. People and meals are invented. */
class BalancingTest {
    private val today = LocalDate.now().toString()
    private val yesterday = LocalDate.now().minusDays(1).toString()
    private fun obj(json: String) = Json.parseToJsonElement(json).jsonObject

    private val stew = Recipe("stew", "Quillon stew", 4.0, listOf(RecipeIngredient("Chicken breast", "usda:1", 800.0, MeasureUnit.G, role = Role.PROTEIN)))

    /** A and B; A had a big takeaway yesterday. */
    private fun setUp(): Triple<Store, AppCatalog, AgentTools> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1800.0))))
        store.commit("Recipe", listOf(Change.UpsertRecipe(stew)))
        store.commit("Takeaway", listOf(Change.UpsertPlanEntry(PlanEntry(
            "$yesterday:dinner:a", yesterday, "dinner", MealSource.External("Test takeaway", Nutrients(kcal = 1900.0)), listOf(Attendee("a")),
        ))))
        return Triple(store, catalog, AgentTools(store, catalog, Matching(store, catalog)))
    }

    @Test
    fun turningItOnLowersTodaysTargetAndPortionsOnTheDay() {
        val (store, catalog, _) = setUp()
        Planning.saveAll(store, listOf(Planning.entry(today, "dinner", "stew", listOf(Attendee("a"), Attendee("b")))), "Stew")
        val before = PlanView.build(store, catalog, today, today)
        assertEquals(2200.0, before.dayTarget("a", today)!!.kcal, 1e-6)
        val plainKcal = before.on(today).single().kcalFor("a")!!

        assertNotNull(Balance.set(store, "a", BalanceSettings(enabled = true)))
        assertNull(Balance.set(store, "a", BalanceSettings(enabled = true)), "nothing changed")
        val after = PlanView.build(store, catalog, today, today)
        assertTrue(after.dayTarget("a", today)!!.kcal < 2200.0)
        assertTrue(after.on(today).single().kcalFor("a")!! < plainKcal)
        assertEquals(before.on(today).single().kcalFor("b"), after.on(today).single().kcalFor("b"), "B doesn't balance")
        // Shopping is for the normal portions.
        val shop = io.github.wellnoted.batchwise.core.household.PlanCalculator(store.household()!!, store::recipe, catalog).demands(store.planEntries(today, today))
        assertEquals(before.on(today).size, store.planEntries(today, today).size)
        assertTrue(shop.isNotEmpty())
    }

    @Test
    fun theAssistantReadsAndSetsBalancing() {
        val (_, _, tools) = setUp()
        val shown = tools.execute("set_balancing", obj("""{"person_id":"a"}"""))
        assertFalse(shown.isError, shown.result.toString())
        assertEquals("unchanged", shown.result.jsonObject["status"]!!.jsonPrimitive.content)
        assertTrue(shown.result.jsonObject["wouldBe"]!!.jsonPrimitive.content.startsWith("−"))

        val on = tools.execute("set_balancing", obj("""{"person_id":"a","on":true,"spread_days":4,"lowest_percent":60}"""))
        assertFalse(on.isError, on.result.toString())
        val r = on.result.jsonObject
        assertEquals("applied", r["status"]!!.jsonPrimitive.content)
        assertEquals(4, r["spreadDays"]!!.jsonPrimitive.int)
        assertEquals(60, r["lowestPercent"]!!.jsonPrimitive.int)
        assertTrue(r["ahead"]!!.jsonPrimitive.content.endsWith("a day for 4 days"))
        assertNotNull(on.undoId)

        val people = tools.execute("get_household", obj("{}")).result.jsonObject["people"]!!.jsonArray.map { it.jsonObject }
        val a = people.first { it["id"]!!.jsonPrimitive.content == "a" }["balancing"]!!.jsonObject
        assertTrue(a["on"]!!.jsonPrimitive.boolean)
        assertTrue(a["todayKcal"]!!.jsonPrimitive.int < a["todayNormalKcal"]!!.jsonPrimitive.int)

        assertTrue(tools.execute("set_balancing", obj("""{"person_id":"a","spread_days":2}""")).isError)
        assertTrue(tools.execute("set_balancing", obj("""{"person_id":"a","lowest_percent":85}""")).isError)
    }

    @Test
    fun getRecipeSaysWhenAPortionIsBalanced() {
        val (store, _, tools) = setUp()
        fun portions() = tools.execute("get_recipe", obj("""{"id":"stew","people":["a","b"],"date":"$today","occasion":"lunch"}""")).result.jsonObject["portions"]!!.jsonArray.map { it.jsonObject }
        assertTrue(portions().all { it["balancing"] == null })
        Balance.set(store, "a", BalanceSettings(enabled = true))
        val a = portions().first { it["personId"]!!.jsonPrimitive.content == "a" }
        assertTrue(a["targetKcal"]!!.jsonPrimitive.int < a["normalTargetKcal"]!!.jsonPrimitive.int)
        assertTrue("less" in a["balancing"]!!.jsonPrimitive.content)
        assertNull(portions().first { it["personId"]!!.jsonPrimitive.content == "b" }["balancing"])
    }

    @Test
    fun eatingFromABoxLeavesTheRestOfItWhenBalanced() {
        val (store, catalog, tools) = setUp()
        Balance.set(store, "a", BalanceSettings(enabled = true))
        val meal = PlanEntry("$today:lunch:a", today, "lunch", MealSource.FromRecipe("stew"), listOf(Attendee("a")), cookedOn = yesterday)
        store.commit("Boxed", listOf(
            Change.UpsertPlanEntry(meal),
            Change.UpsertInventoryItem(InventoryItem("leftover-stew-a", "Quillon stew", quantity = Quantity(2.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, recipeId = "stew", personId = "a")),
        ))
        val share = Balance.forPerson(store, catalog, "a")!!.factor(today)
        assertTrue(share < 1.0)
        val ate = tools.execute("mark_eaten", obj("""{"entry_id":"${meal.id}"}"""))
        assertFalse(ate.isError, ate.result.toString())
        val left = store.inventory().single { it.id == "leftover-stew-a" }.quantity!!.amount
        assertEquals(2.0 - io.github.wellnoted.batchwise.core.inventory.Leftovers.containerShare(share), left, 1e-9)
    }

    @Test
    fun workingOutCaloriesKeepsTheDetailsAndSetsTheNumber() {
        val (store, _, _) = setUp()
        val body = Body(Sex.FEMALE, 165.0, 60.0, 30, ActivityLevel.MODERATE)
        assertNotNull(Balance.useSuggested(store, "b", body))
        val b = store.household()!!.person("b")!!
        assertEquals(body, b.body)
        assertEquals(Math.round(b.suggestedKcal()!!).toDouble(), b.kcalOverride!!)
        assertTrue(b.dailyKcal() in 1800.0..2400.0)
    }

    @Test
    fun runningOverForTwoWeeksBringsAGentleNoticeThatCanBeDismissed() {
        val (store, catalog, _) = setUp()
        ThisPhone.set(store, "a")
        store.commit("Takeaways", (1..12).map { d ->
            val date = LocalDate.now().minusDays(d.toLong()).toString()
            Change.UpsertPlanEntry(PlanEntry("$date:lunch:a", date, "lunch", MealSource.External("Test pie", Nutrients(kcal = 1400.0)), listOf(Attendee("a"))))
        })
        val notice = Inbox.notices(store, catalog, today).single { it.kind == Inbox.Kind.CALORIES }
        assertEquals(Inbox.Target.Calories("a"), notice.target)
        assertTrue(notice.dismissable)
        Inbox.dismiss(store, notice.id)
        assertTrue(Inbox.notices(store, catalog, today).none { it.kind == Inbox.Kind.CALORIES })
    }
}
