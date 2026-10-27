package io.github.wellnoted.batchwise.core.recipe

import io.github.wellnoted.batchwise.core.cooking.CookScheduler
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
import io.github.wellnoted.batchwise.core.inventory.Leftovers
import io.github.wellnoted.batchwise.core.inventory.ThawPlan
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.scaling.rounded
import io.github.wellnoted.batchwise.core.planning.PlanGenerator
import io.github.wellnoted.batchwise.core.planning.PlanRequest
import io.github.wellnoted.batchwise.core.planning.RecipeCandidate
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Things eaten straight from the pack, like kimchi from the jar. Foods and people invented for the test. */
class ReadyToEatTest {
    private val kimchi = Food("t:kimchi", "Cabbage kimchi", Nutrients(kcal = 26.0, proteinG = 1.0, fatG = 0.5, carbsTotalG = 4.0), storeSection = "International")
    private val lentils = Food("t:lentils", "Lentils, cooked", Nutrients(kcal = 116.0, proteinG = 9.0, fatG = 0.4, carbsTotalG = 20.0), defaultRole = Role.PROTEIN)
    private val catalog = MapFoodCatalog(listOf(kimchi, lentils))

    /** The way the assistant saved it: one food, scooped from the jar. */
    private val snack = Recipe(
        "kimchi-snack", "Sliced cabbage kimchi", 1.0,
        listOf(RecipeIngredient("Sliced cabbage kimchi", kimchi.id, 70.0, MeasureUnit.G, role = Role.FIXED)),
        steps = listOf(Step("Scoop the kimchi from the jar"), Step("Serve cold")),
        tags = setOf("meal:snack"), prep = PrepStyle.READY_TO_EAT,
    )
    private val dal = Recipe(
        "dal", "Red lentil dal", 4.0,
        listOf(RecipeIngredient("Lentils", lentils.id, 800.0, MeasureUnit.G, prep = "rinsed", role = Role.PROTEIN)),
        steps = listOf(Step("Rinse the lentils"), Step("Simmer the lentils in a pot for 25 minutes")),
        tags = setOf("meal:main"), prepMinutes = 40,
    )
    private val household = Household(people = listOf(Person("a", "A", kcalOverride = 2200.0)))
    private val days = listOf("2026-10-26", "2026-10-27", "2026-10-28")
    private val plan = days.flatMap { d ->
        // What was had, as set_portion records it: 70 g from the jar.
        listOf(PlanEntry.ofRecipe(d, "snack1", snack.id, listOf(Attendee("a", amounts = mapOf("0" to Quantity(70.0, MeasureUnit.G))))), PlanEntry.ofRecipe(d, "dinner", dal.id, listOf(Attendee("a"))))
    }
    private val jar = InventoryItem("jar", "Kimchi", kimchi.id, Quantity(900.0, MeasureUnit.G), StorageLocation.FRIDGE, added = "2026-10-20")
    private val snapshot = Snapshot(
        BatchWiseDocument(foods = listOf(kimchi, lentils), recipes = listOf(snack, dal)),
        HouseholdData(household = household, plan = plan, inventory = listOf(jar)),
    )

    @Test
    fun itsWrittenReadAndSetLikeTheOtherStyles() {
        val text = BatchWiseJson.encode(BatchWiseDocument(recipes = listOf(snack)))
        assertTrue(Regex(""""prep":\s*"READY_TO_EAT"""").containsMatchIn(text), text)
        assertEquals(snack, BatchWiseJson.decode(text).recipes.single())
        for (s in listOf("ready_to_eat", "Ready to eat", "ready-to-eat", " READY ")) assertEquals(PrepStyle.READY_TO_EAT, PrepStyle.parse(s), s)
        assertEquals("ready_to_eat", PrepStyle.READY_TO_EAT.key)
        assertEquals("Ready to eat, no prep", PrepStyle.READY_TO_EAT.label)
        assertTrue(PrepStyle.READY_TO_EAT.onTheDay && PrepStyle.FRESH.onTheDay && !PrepStyle.BULK.onTheDay)

        val set = Change.SetRecipePrep(dal.id, PrepStyle.READY_TO_EAT)
        assertEquals("Mark recipe dal ready to eat, no prep", set.describe())
        val after = set.apply(snapshot)
        assertEquals(PrepStyle.READY_TO_EAT, after.library.recipes.first { it.id == dal.id }.prep)
        assertEquals(listOf<Change>(Change.SetRecipePrep(dal.id, PrepStyle.BULK)), set.inverse(snapshot))
    }

    @Test
    fun prepSessionsLeaveItOutWithoutANote() {
        val byId = listOf(snack, dal).associateBy { it.id }
        val session = PrepSession.build(listOf(snack.id, dal.id), days.first(), days.last(), plan, byId::get, household, catalog)
        assertEquals(listOf(dal.id), session.recipes.map { it.recipe.id })
        assertEquals(listOf("Lentils, cooked"), session.gather.map { it.name })
        assertTrue(session.prep.flatMap { it.uses }.none { it.recipeTitle == snack.title })
        assertTrue((session.schedule.tasks.map { it.task } + session.schedule.excluded).none { it.recipeId == snack.id })
        assertTrue(session.notes.none { snack.title in it }, session.notes.toString())

        val alone = PrepSession.build(listOf(snack.id), days.first(), days.last(), plan, byId::get, household, catalog)
        assertTrue(alone.recipes.isEmpty() && alone.gather.isEmpty() && alone.schedule.tasks.isEmpty() && alone.notes.isEmpty())
    }

    @Test
    fun theSchedulerHasNothingToCook() {
        val schedule = CookScheduler.schedule(listOf(snack, dal))
        assertTrue(schedule.tasks.isNotEmpty())
        assertTrue((schedule.tasks.map { it.task } + schedule.excluded).none { it.recipeId == snack.id })
        val alone = CookScheduler.schedule(listOf(snack))
        assertEquals(0, alone.totalMinutes)
        assertTrue(alone.tasks.isEmpty() && alone.excluded.isEmpty())
    }

    @Test
    fun nothingIsThawedForIt() {
        val frozen = InventoryItem("tubs", "Kimchi", kimchi.id, Quantity(4.0, MeasureUnit.ITEM), StorageLocation.FREEZER, unitSize = Quantity(100.0, MeasureUnit.G), added = "2026-10-01")
        val s = snapshot.copy(data = snapshot.data.copy(inventory = listOf(frozen)))
        // Thawed ahead or used from frozen: either way the freezer is named for the meal.
        fun named(x: Snapshot) = ThawPlan.forRange(days.first(), days.last(), x, catalog, "2026-10-25T18:00")
            .let { t -> t.steps.flatMap { it.meals } + t.fromFrozen.flatMap { it.meals } }.map { it.title }
        assertTrue(snack.title !in named(s), named(s).toString())
        // The same thing as a bulk recipe would be.
        assertTrue(snack.title in named(s.copy(library = s.library.copy(recipes = listOf(snack.copy(prep = PrepStyle.BULK), dal)))))
    }

    @Test
    fun cookingNeverBoxesIt() {
        val ids = plan.map { it.id }
        val cooked = Cooking.cookEntries(ids, days.first(), snapshot, catalog)
        assertTrue(cooked.leftovers.none { it.recipeId == snack.id })
        assertTrue(cooked.notes.any { "ready to eat" in it && snack.title in it }, cooked.notes.toString())
        val after = cooked.changes.fold(snapshot) { acc, c -> c.apply(acc) }
        // Later snacks wait for the day they're eaten; the dal is boxed as usual.
        assertEquals(listOf(days.first()), after.data.plan.filter { it.occasionId == "snack1" && it.cookedOn != null }.map { it.date })
        assertTrue(cooked.leftovers.any { it.recipeId == dal.id })
    }

    @Test
    fun eatingItTakesItOutOfTheKitchen() {
        val monday = plan.first { it.occasionId == "snack1" }
        val changes = Leftovers.eatenChanges(monday, "a", true, snapshot, catalog)
        val after = changes.fold(snapshot) { acc, c -> c.apply(acc) }
        assertEquals(830.0, after.data.inventory.single { it.id == jar.id }.quantity!!.amount, 0.01)
        assertEquals(days.first(), after.data.plan.first { it.id == monday.id }.cookedOn)
        assertTrue(after.data.eaten.any { it.entryId == monday.id && it.personId == "a" })
        // Once is enough: marking it again takes nothing more.
        assertEquals(after, Leftovers.eatenChanges(after.data.plan.first { it.id == monday.id }, "a", true, after, catalog).fold(after) { acc, c -> c.apply(acc) })
        // Without a catalog (older callers) it's only marked, as before.
        assertEquals(snapshot.data.inventory, Leftovers.eatenChanges(monday, "a", true, snapshot).fold(snapshot) { acc, c -> c.apply(acc) }.data.inventory)
        // A dal nobody cooked yet is only marked cooked: its ingredients came out when it was cooked, or never.
        val dinner = plan.first { it.occasionId == "dinner" }
        assertTrue(Leftovers.eatenChanges(dinner, "a", true, snapshot, catalog).none { it is Change.AdjustInventory || it is Change.UpsertInventoryItem })
    }

    @Test
    fun itStillCountsForNutritionAndShopping() {
        val calc = PlanCalculator(household, snapshot.library.recipes.associateBy { it.id }::get, catalog)
        val problems = mutableListOf<PlanProblem>()
        val monday = plan.first { it.occasionId == "snack1" }
        assertTrue((calc.portions(monday, problems)?.portions?.single()?.solution?.rounded()?.nutrients?.kcal ?: 0.0) > 0)
        val list = ShoppingListBuilder(catalog).build(calc.demands(plan.filter { it.occasionId == "snack1" }, problems), household.routing)
        assertTrue(list.items.any { it.name == kimchi.name }, list.items.toString())
    }

    @Test
    fun thePlannerGivesItOneDayEachWithoutTheFreshNote() {
        val generated = PlanGenerator.generate(
            listOf(snack, dal).map(RecipeCandidate::of), listOf(snack, dal).associateBy { it.id }::get, catalog, household, emptySet(), emptyList(), emptyList(),
            PlanRequest(IsoDates.range(days.first(), days.last()), listOf("snack1"), mapOf("a" to listOf("snack1")), portionsPerCook = 3),
        )
        val chunks = generated.chunks.filter { it.recipeId == snack.id }
        assertTrue(chunks.isNotEmpty() && chunks.all { it.days.size == 1 }, generated.chunks.toString())
        assertTrue(generated.notes.none { "made fresh" in it })
    }

    @Test
    fun theGuessSpotsOneFoodWithNothingDoneToIt() {
        assertEquals(PrepStyle.READY_TO_EAT, PrepStyle.guess(snack.copy(prep = PrepStyle.FRESH)))
        assertEquals(PrepStyle.READY_TO_EAT, PrepStyle.guess(snack.copy(steps = emptyList())))
        // Cooked, prepped, several foods, or an imported outline with no steps yet: not ready to eat.
        assertEquals(PrepStyle.BULK, PrepStyle.guess(dal))
        assertEquals(PrepStyle.BULK, PrepStyle.guess(dal.copy(ingredients = dal.ingredients.map { it.copy(prep = null) }, steps = listOf(Step("Simmer in a pot for 25 minutes")))))
        assertEquals(PrepStyle.BULK, PrepStyle.guess(dal.copy(ingredients = dal.ingredients + snack.ingredients, steps = emptyList())))
    }
}
