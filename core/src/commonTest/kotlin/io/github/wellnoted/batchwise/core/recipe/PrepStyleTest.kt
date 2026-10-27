package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.cooking.PrepSession
import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.interchange.BatchWiseJson
import io.github.wellnoted.batchwise.core.inventory.Cooking
import io.github.wellnoted.batchwise.core.inventory.ThawPlan
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.planning.PlanGenerator
import io.github.wellnoted.batchwise.core.planning.PlanRequest
import io.github.wellnoted.batchwise.core.planning.PlannedChunk
import io.github.wellnoted.batchwise.core.planning.RecipeCandidate
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Domain
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Recipes, foods and people invented for the test. */
class PrepStyleTest {
    private val egg = Food("t:egg", "Egg", Nutrients(kcal = 143.0, proteinG = 12.6, fatG = 9.5, carbsTotalG = 0.7), unitWeightsG = mapOf("item" to 50.0), defaultRole = Role.PROTEIN, storeSection = "Dairy & eggs")
    private val bread = Food("t:bread", "Sourdough bread", Nutrients(kcal = 270.0, proteinG = 9.0, fatG = 2.0, carbsTotalG = 52.0), unitWeightsG = mapOf("item" to 40.0), defaultRole = Role.CARB, storeSection = "Bakery")
    private val lentils = Food("t:lentils", "Lentils, cooked", Nutrients(kcal = 116.0, proteinG = 9.0, fatG = 0.4, carbsTotalG = 20.0), defaultRole = Role.PROTEIN, storeSection = "Canned & dry goods")
    private val thighs = Food("t:thighs", "Chicken thighs, boneless", Nutrients())
    private val catalog = MapFoodCatalog(listOf(egg, bread, lentils, thighs))

    private val eggToast = Recipe(
        "egg-toast", "Fried egg on toast", 1.0,
        listOf(
            RecipeIngredient("Eggs", egg.id, 2.0, MeasureUnit.ITEM, prep = "fried", role = Role.PROTEIN),
            RecipeIngredient("Sourdough", bread.id, 2.0, MeasureUnit.ITEM, prep = "toasted", role = Role.CARB),
        ),
        tags = setOf("meal:breakfast"), prepMinutes = 10, prep = PrepStyle.FRESH,
    )
    private val dal = Recipe(
        "dal", "Red lentil dal", 4.0,
        listOf(RecipeIngredient("Lentils", lentils.id, 800.0, MeasureUnit.G, prep = "rinsed", role = Role.PROTEIN)),
        tags = setOf("meal:main"), prepMinutes = 40,
    )

    private val household = Household(people = listOf(Person("a", "A", kcalOverride = 2200.0), Person("b", "B", kcalOverride = 1600.0)))
    private val seeded = listOf(Change.UpsertRecipe(dal), Change.UpsertRecipe(eggToast.copy(prep = PrepStyle.BULK))).fold(Snapshot()) { s, c -> c.apply(s) }
    private fun Snapshot.recipe(id: String) = library.recipes.first { it.id == id }

    @Test
    fun oldRecipesDecodeUnchangedAndOnlyFreshIsWritten() {
        val old = """{"format":"batchwise","version":1,"recipes":[{"id":"dal","title":"Red lentil dal","servings":4.0,"ingredients":[]}]}"""
        val doc = BatchWiseJson.decode(old)
        assertEquals(PrepStyle.BULK, doc.recipes.single().prep)
        assertFalse("prep\"" in BatchWiseJson.encode(doc), "a bulk recipe is written without the field")

        val fresh = BatchWiseDocument(recipes = listOf(eggToast))
        val text = BatchWiseJson.encode(fresh)
        assertTrue(Regex(""""prep":\s*"FRESH"""").containsMatchIn(text), text)
        assertEquals(fresh.recipes, BatchWiseJson.decode(text).recipes)
    }

    @Test
    fun setRecipePrepAppliesUndoesAndTravels() {
        val set = Change.SetRecipePrep("egg-toast", PrepStyle.FRESH)
        assertEquals(Domain.RECIPES, set.domain)
        assertEquals(setOf("recipe:egg-toast"), set.keys(seeded))
        val after = set.apply(seeded)
        assertEquals(PrepStyle.FRESH, after.recipe("egg-toast").prep)
        assertEquals(PrepStyle.BULK, after.recipe("dal").prep)
        assertEquals(listOf<Change>(Change.SetRecipePrep("egg-toast", PrepStyle.BULK)), set.inverse(seeded))
        assertEquals(seeded, set.inverse(seeded).fold(after) { s, inv -> inv.apply(s) })

        // Nothing to do for a missing recipe or the same choice again; phones get the whole recipe.
        assertEquals(seeded, Change.SetRecipePrep("nope", PrepStyle.FRESH).apply(seeded))
        assertEquals(after, set.apply(after))
        assertEquals(emptyList(), set.wholeRecords(after))
        assertEquals(listOf<Change>(Change.UpsertRecipe(after.recipe("egg-toast"))), set.wholeRecords(seeded))

        val wire = Json { classDiscriminator = "kind" }
        val c: Change = set
        val text = wire.encodeToString(Change.serializer(), c)
        assertTrue(""""kind":"set_recipe_prep"""" in text, text)
        assertEquals(c, wire.decodeFromString(Change.serializer(), text))
    }

    private fun plan(recipes: List<Recipe>, portionsPerCook: Int = 3) = PlanGenerator.generate(
        recipes.map(RecipeCandidate::of), recipes.associateBy { it.id }::get, catalog, household, emptySet(), emptyList(), emptyList(),
        PlanRequest(IsoDates.range("2026-10-26", "2026-10-31"), listOf("breakfast", "dinner"), mapOf("a" to listOf("breakfast", "dinner"), "b" to listOf("dinner")), portionsPerCook = portionsPerCook),
    )

    @Test
    fun theGeneratorNeverSpreadsAFreshRecipeOverDays() {
        val generated = plan(listOf(eggToast, dal))
        val (fresh, bulk) = generated.chunks.partition { it.recipeId == eggToast.id }
        assertEquals(6, fresh.size, "one cook a day for six breakfasts")
        assertTrue(fresh.all { it.days.size == 1 && it.fresh })
        assertEquals(IsoDates.range("2026-10-26", "2026-10-31"), fresh.map { it.days.single() })
        // The bulk dinner is still cooked once for three days.
        assertTrue(bulk.all { it.days.size == 3 && !it.fresh })
        assertEquals(12, generated.entries().size)
        assertTrue(generated.notes.any { "made fresh" in it }, generated.notes.toString())
        assertEquals("Create plan: 3 recipes over 6 days", generated.summary())

        // Whatever portionsPerCook says.
        assertTrue(plan(listOf(eggToast, dal), portionsPerCook = 7).chunks.filter { it.fresh }.all { it.days.size == 1 })

        // A bulk chunk is written as before; a fresh one says so.
        val json = Json { encodeDefaults = true }
        assertFalse("fresh" in json.encodeToString(PlannedChunk.serializer(), bulk.first()))
        assertTrue(""""fresh":true""" in json.encodeToString(PlannedChunk.serializer(), fresh.first()))
    }

    private val prepPlan = listOf("2026-10-26", "2026-10-27").flatMap { d ->
        listOf(PlanEntry.ofRecipe(d, "breakfast", "egg-toast", listOf(Attendee("a"))), PlanEntry.ofRecipe(d, "dinner", "dal", listOf(Attendee("a"), Attendee("b"))))
    }

    @Test
    fun prepSessionsLeaveFreshRecipesOutWithANote() {
        val byId = listOf(eggToast, dal).associateBy { it.id }
        val session = PrepSession.build(listOf("egg-toast", "dal"), "2026-10-26", "2026-11-01", prepPlan, byId::get, household, catalog)
        assertEquals(listOf("dal"), session.recipes.map { it.recipe.id })
        assertEquals(listOf("Lentils, cooked"), session.gather.map { it.name })
        assertEquals(listOf("Lentils, cooked"), session.prep.map { it.name })
        assertTrue((session.schedule.tasks.map { it.task } + session.schedule.excluded).none { it.recipeId == eggToast.id })
        assertTrue("Made fresh on the day: Fried egg on toast." in session.notes, session.notes.toString())

        // Only fresh recipes: an empty session that says why.
        val none = PrepSession.build(listOf("egg-toast"), "2026-10-26", "2026-11-01", prepPlan, byId::get, household, catalog)
        assertTrue(none.recipes.isEmpty() && none.gather.isEmpty())
        assertEquals(listOf("Made fresh on the day: Fried egg on toast."), none.notes)
    }

    @Test
    fun cookingAFreshRecipeBoxesNothingForLaterDays() {
        val eggs = InventoryItem("eggs", "Eggs", egg.id, Quantity(12.0, MeasureUnit.ITEM))
        val s = Snapshot(
            library = BatchWiseDocument(recipes = listOf(eggToast, dal)),
            data = HouseholdData(household = household, plan = prepPlan, inventory = listOf(eggs)),
        )
        val ids = prepPlan.filter { it.occasionId == "breakfast" }.map { it.id }
        val cooked = Cooking.cookEntries(ids, "2026-10-26", s, catalog)
        val after = cooked.changes.fold(s) { acc, c -> c.apply(acc) }
        assertTrue(cooked.leftovers.isEmpty())
        assertTrue(after.data.inventory.none { it.isLeftover })
        // Only Monday's breakfast is cooked: its eggs come out, Tuesday's stay for Tuesday.
        fun eggsLeft(x: Snapshot) = x.data.inventory.single { it.id == "eggs" }.quantity!!.amount
        val monday = 12.0 - eggsLeft(after)
        assertTrue(monday > 0)
        assertEquals(mapOf("2026-10-26" to "2026-10-26", "2026-10-27" to null), after.data.plan.filter { it.occasionId == "breakfast" }.associate { it.date to it.cookedOn })
        assertTrue(cooked.notes.any { "made fresh" in it && "2026-10-27" in it }, cooked.notes.toString())

        // On Tuesday it's cooked like any meal.
        val tuesday = Cooking.cookEntries(ids, "2026-10-27", after, catalog)
        assertTrue(tuesday.leftovers.isEmpty())
        val both = tuesday.changes.fold(after) { acc, c -> c.apply(acc) }
        assertTrue(both.data.plan.all { it.occasionId != "breakfast" || it.cookedOn != null })
        assertEquals(monday, eggsLeft(after) - eggsLeft(both), 0.01)

        // A bulk recipe still boxes Tuesday's dinner.
        val dinners = Cooking.cookEntries(prepPlan.filter { it.occasionId == "dinner" }.map { it.id }, "2026-10-26", s, catalog)
        assertTrue(dinners.leftovers.isNotEmpty())
    }

    @Test
    fun freshMealsOnNextDaysThawTheirOwnIngredients() {
        val traybake = Recipe("traybake", "Test thigh traybake", 1.0, listOf(RecipeIngredient("Chicken thighs", thighs.id, 600.0, MeasureUnit.G)), prepMinutes = 30)
        val packs = InventoryItem("thighs", "Chicken thighs", thighs.id, Quantity(6.0, MeasureUnit.ITEM), StorageLocation.FREEZER, unitSize = Quantity(500.0, MeasureUnit.G), added = "2026-10-01")
        val meals = listOf("2026-10-27", "2026-10-28").map { d -> PlanEntry.ofRecipe(d, "dinner", "traybake", listOf(Attendee("a"))) }
        fun steps(r: Recipe) = ThawPlan.forRange(
            "2026-10-26", "2026-11-01",
            Snapshot(BatchWiseDocument(foods = listOf(thighs), recipes = listOf(r)), HouseholdData(household = household, plan = meals, inventory = listOf(packs))),
            catalog, "2026-10-26T09:00",
        ).steps
        // Cooked in bulk on Tuesday: 1200 g at once, three packs. Made fresh: two packs for each day's 600 g.
        assertEquals(3.0, steps(traybake).sumOf { it.count ?: 6.0 })
        val fresh = steps(traybake.copy(prep = PrepStyle.FRESH))
        assertEquals(4.0, fresh.sumOf { it.count ?: 6.0 })
        assertEquals(meals.map { it.id }, fresh.flatMap { it.meals }.map { it.entryId })
    }

    @Test
    fun theGuessLeansFreshForMadeToOrderDishesAndBulkForTheRest() {
        for (t in listOf("Fried Egg and Hot Sauce Toast", "Poached eggs on rye", "Scrambled eggs", "Turkey club sandwich", "Green salad with vinaigrette", "Roast beef sandwich")) {
            assertEquals(PrepStyle.FRESH, PrepStyle.guess(t), t)
        }
        for (t in listOf("Beef stew", "Chickpea curry", "Turkey chili", "Herbed quinoa", "Roast chicken thighs", "Lentil and farro salad", "Chicken traybake")) {
            assertEquals(PrepStyle.BULK, PrepStyle.guess(t), t)
        }
        assertEquals(PrepStyle.FRESH, PrepStyle.guess(eggToast.copy(prep = PrepStyle.BULK)))
        assertEquals(PrepStyle.FRESH, PrepStyle.parse(" Fresh "))
        assertEquals(PrepStyle.BULK, PrepStyle.parse("bulk"))
        assertEquals(null, PrepStyle.parse("sometimes"))
    }
}
