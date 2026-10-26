package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.interchange.BatchWiseDocument
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Storage
import io.github.wellnoted.batchwise.core.state.EatenMark
import io.github.wellnoted.batchwise.core.state.HouseholdData
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Thaw planning. Foods, recipes and items are invented. The foods carry no
 * nutrition, so recipes are scaled by servings and the amounts below are
 * exactly as written.
 */
class ThawPlanTest {
    private val thighs = Food("food:thighs", "Chicken thighs, boneless", Nutrients())
    private val wholeChicken = Food("food:whole-chicken", "Whole chicken", Nutrients())
    private val salmon = Food("food:salmon", "Salmon fillet", Nutrients(), thawHours = 10)
    private val peas = Food("food:peas", "Green peas", Nutrients())
    private val foods = listOf(thighs, wholeChicken, salmon, peas)
    private val catalog = MapFoodCatalog(foods)

    private val traybake = Recipe(
        "traybake", "Test thigh traybake", 1.0,
        listOf(
            RecipeIngredient("Chicken thighs", thighs.id, 600.0, MeasureUnit.G),
            RecipeIngredient("Peas", peas.id, 150.0, MeasureUnit.G),
        ),
        prepMinutes = 30,
    )
    private val roast = Recipe("roast", "Test roast chicken", 4.0, listOf(RecipeIngredient("Whole chicken", wholeChicken.id, 1800.0, MeasureUnit.G)), prepMinutes = 90)
    private val fish = Recipe("fish", "Test salmon supper", 1.0, listOf(RecipeIngredient("Salmon", salmon.id, 200.0, MeasureUnit.G)), prepMinutes = 20)
    private val chili = Recipe("chili", "Test bean chili", 4.0, emptyList(), storage = Storage(freezable = true, fridgeDays = 3))

    private val household = Household(people = listOf(Person("thomas", "Thomas", kcalOverride = 2200.0), Person("ande", "Ande", kcalOverride = 1600.0)))

    private val frozenThighs = InventoryItem(
        "thighs", "Chicken thighs", thighs.id, Quantity(3.0, MeasureUnit.ITEM), StorageLocation.FREEZER,
        unitSize = Quantity(500.0, MeasureUnit.G), added = "2026-10-01",
    )
    private val frozenPeas = InventoryItem("peas", "Frozen peas", peas.id, Quantity(1.0, MeasureUnit.ITEM), StorageLocation.FREEZER, added = "2026-10-01")

    private fun dinner(id: String, date: String, recipe: String, vararg people: String = arrayOf("thomas")) =
        PlanEntry(id, date, "dinner", MealSource.FromRecipe(recipe), people.map { Attendee(it) })

    private fun snapshot(inventory: List<InventoryItem>, plan: List<PlanEntry>, eaten: List<EatenMark> = emptyList()) = Snapshot(
        BatchWiseDocument(foods = foods, recipes = listOf(traybake, roast, fish, chili)),
        HouseholdData(household = household, plan = plan, inventory = inventory, eaten = eaten),
    )

    @Test
    fun movesJustTheUnitsNeededTheEveningBefore() {
        val s = snapshot(listOf(frozenThighs, frozenPeas), listOf(dinner("tue", "2026-10-27", "traybake")))
        val plan = ThawPlan.forRange("2026-10-26", "2026-11-01", s, catalog, "2026-10-26T09:00")
        val step = plan.steps.single()
        assertEquals("thighs", step.itemId)
        assertEquals("ingredient", step.kind)
        assertEquals(2.0, step.count) // 600 g from 500 g packs
        assertEquals("2 of 3", step.amount)
        assertEquals(StorageLocation.FRIDGE, step.to)
        assertEquals("2026-10-26T20:00", step.moveBy)
        assertEquals("2026-10-27T17:30", step.neededBy) // dinner at 18:00, less 30 minutes' cooking
        assertEquals(16, step.thawHours)
        assertEquals("raw poultry", step.thawBasis)
        assertEquals("planned", step.status)
        assertNull(step.quickThaw)
        assertEquals(listOf("tue"), step.meals.map { it.entryId })
        assertEquals("Test thigh traybake", step.meals.single().title)
        // Peas go in from frozen: listed, nothing to move.
        assertEquals(listOf("peas"), plan.fromFrozen.map { it.itemId })
    }

    @Test
    fun slowThingsGoEarlierAndFoodsOwnThawTimeWins() {
        val bird = InventoryItem("bird", "Whole chicken", wholeChicken.id, Quantity(1800.0, MeasureUnit.G), StorageLocation.FREEZER, added = "2026-10-01")
        val fillets = InventoryItem("salmon", "Salmon fillets", salmon.id, Quantity(2.0, MeasureUnit.ITEM), StorageLocation.FREEZER, unitSize = Quantity(150.0, MeasureUnit.G), added = "2026-10-01")
        val s = snapshot(listOf(bird, fillets), listOf(dinner("thu", "2026-10-29", "roast"), dinner("wed", "2026-10-28", "fish")))
        val plan = ThawPlan.forRange("2026-10-26", "2026-10-31", s, catalog, "2026-10-26T09:00")
        val roastStep = plan.steps.first { it.itemId == "bird" }
        assertEquals("whole poultry", roastStep.thawBasis)
        assertEquals(24, roastStep.thawHours)
        assertNull(roastStep.count) // a measured bird thaws whole
        assertEquals("all of it", roastStep.amount)
        // Needed Thursday 16:30, so in by Wednesday 16:30: the evening before that is Tuesday's.
        assertEquals("2026-10-27T20:00", roastStep.moveBy)
        assertEquals("2026-10-28T16:30", roastStep.latest)

        val fishStep = plan.steps.first { it.itemId == "salmon" }
        assertEquals("food", fishStep.thawBasis)
        assertEquals(10, fishStep.thawHours)
        assertEquals("2026-10-27T20:00", fishStep.moveBy)
        assertEquals(listOf("salmon", "bird"), plan.steps.map { it.itemId }) // the same evening, by name

        // Whole birds take longer than mince, and small portions go overnight.
        val turkey = InventoryItem("t", "Turkey")
        val mince = InventoryItem("m", "Ground beef")
        val portion = InventoryItem("p", "Lentil stew", recipeId = "stew")
        val hours = { i: InventoryItem -> ThawPlan.thawTime(i, null, ShelfLife.categoryFor(i, null))!!.hours }
        assertEquals(72, hours(turkey))
        assertEquals(16, hours(mince))
        assertEquals(12, hours(portion))
        assertTrue(hours(turkey) > hours(mince) && hours(mince) > hours(portion))
        // A big bird is a day per 2 kg.
        assertEquals(48, ThawPlan.thawTime(turkey, null, ShelfCategory.RAW_POULTRY, grams = 4000.0)!!.hours)
    }

    @Test
    fun tooLateSuggestsColdWaterThenTheMicrowave() {
        val s = snapshot(listOf(frozenThighs), listOf(dinner("tue", "2026-10-27", "traybake")))
        val late = ThawPlan.forRange("2026-10-27", "2026-10-27", s, catalog, "2026-10-27T15:00").steps.single()
        assertEquals("too_late", late.status)
        assertTrue(late.quickThaw!!.contains("cold water"), late.quickThaw)
        assertTrue(late.quickThaw!!.contains("about 67 minutes"), late.quickThaw) // 1 kg at 30 minutes per 450 g
        val later = ThawPlan.forRange("2026-10-27", "2026-10-27", s, catalog, "2026-10-27T17:00").steps.single()
        assertTrue(later.quickThaw!!.startsWith("There isn't time for a cold-water thaw"), later.quickThaw)
        // Between the evening and the last moment, it's due.
        assertEquals("due", ThawPlan.forRange("2026-10-27", "2026-10-27", s, catalog, "2026-10-26T21:00").steps.single().status)
        // Once the meal has passed, it's not in the plan.
        assertTrue(ThawPlan.forRange("2026-10-27", "2026-10-27", s, catalog, "2026-10-27T19:00").steps.isEmpty())
    }

    @Test
    fun theFridgeGoesFirstAndEarlierMealsTakeTheirShare() {
        val fresh = InventoryItem("fresh", "Chicken thighs", thighs.id, Quantity(1.0, MeasureUnit.ITEM), StorageLocation.FRIDGE, unitSize = Quantity(500.0, MeasureUnit.G), added = "2026-10-25")
        // Tuesday's 600 g: 500 g from the fridge, so one pack from the freezer. Friday's takes the other two.
        val s = snapshot(listOf(fresh, frozenThighs), listOf(dinner("tue", "2026-10-27", "traybake"), dinner("fri", "2026-10-30", "traybake")))
        val steps = ThawPlan.forRange("2026-10-26", "2026-11-01", s, catalog, "2026-10-26T09:00").steps
        // Thawed chicken keeps two days, so Friday's is its own thaw, on Thursday evening.
        assertEquals(listOf(1.0, 2.0), steps.map { it.count })
        assertEquals(listOf("2026-10-26T20:00", "2026-10-29T20:00"), steps.map { it.moveBy })

        // Meals between today and the range still take their share; a range starting Friday sees what's left.
        val fridayOnly = ThawPlan.forRange("2026-10-30", "2026-10-30", snapshot(listOf(frozenThighs), listOf(dinner("tue", "2026-10-27", "traybake"), dinner("fri", "2026-10-30", "traybake"))), catalog, "2026-10-26T09:00").steps.single()
        assertEquals(1.0, fridayOnly.count) // Tuesday takes 2 packs; Friday needs 2 but only 1 is left
        assertEquals(listOf("fri"), fridayOnly.meals.map { it.entryId })

        // An unlinked item is found by name, like the shopping list finds it.
        val unlinked = frozenThighs.copy(foodId = null, name = "chicken thigh")
        val byName = ThawPlan.forRange("2026-10-26", "2026-10-31", snapshot(listOf(unlinked), listOf(dinner("tue", "2026-10-27", "traybake"))), catalog, "2026-10-26T09:00")
        assertEquals(listOf("thighs"), byName.steps.map { it.itemId })
    }

    @Test
    fun frozenLeftoversThawPerMealsThatKeepTogether() {
        val frozen = InventoryItem(
            "chili-freezer", "Test bean chili", recipeId = "chili", personId = "thomas",
            quantity = Quantity(3.0, MeasureUnit.ITEM), location = StorageLocation.FREEZER, added = "2026-10-20", storedOn = "2026-10-20",
        )
        val fridge = InventoryItem("chili", "Test bean chili", recipeId = "chili", personId = "thomas", quantity = Quantity(1.0, MeasureUnit.ITEM), location = StorageLocation.FRIDGE, added = "2026-10-20")
        val plan = listOf(
            // Cooked ahead: Monday's comes from the fridge container, the rest from the freezer.
            dinner("mon", "2026-10-26", "chili").copy(cookedOn = "2026-10-20"),
            PlanEntry("tue", "2026-10-27", "lunch", MealSource.Leftover("chili-freezer"), listOf(Attendee("thomas"))),
            dinner("wed", "2026-10-28", "chili").copy(cookedOn = "2026-10-20"),
            dinner("sat", "2026-10-31", "chili").copy(cookedOn = "2026-10-20"),
        )
        val steps = ThawPlan.forRange("2026-10-26", "2026-11-01", snapshot(listOf(frozen, fridge), plan), catalog, "2026-10-26T09:00").steps
        assertEquals(2, steps.size)
        val first = steps[0]
        assertEquals("leftover", first.kind)
        assertEquals(listOf("tue", "wed"), first.meals.map { it.entryId })
        assertEquals(2.0, first.count)
        assertEquals("2 of 3 containers", first.amount)
        assertEquals("2026-10-26T20:00", first.moveBy) // lunch at noon, 12 hours: in by midnight
        assertEquals(12, first.thawHours)
        assertEquals("a cooked portion", first.thawBasis)
        // Saturday is past three days' fridge life after Monday night: its own thaw.
        assertEquals(listOf("sat"), steps[1].meals.map { it.entryId })
        assertEquals("2026-10-30T20:00", steps[1].moveBy)
        assertEquals(1.0, steps[1].count)

        // Already eaten, or cooked fresh: nothing to thaw.
        val eaten = listOf(EatenMark("tue", "thomas", "2026-10-27"), EatenMark("wed", "thomas", "2026-10-28"), EatenMark("sat", "thomas", "2026-10-31"))
        assertTrue(ThawPlan.forRange("2026-10-26", "2026-11-01", snapshot(listOf(frozen, fridge), plan, eaten), catalog, "2026-10-26T09:00").steps.isEmpty())
        val cookedFresh = snapshot(listOf(frozenThighs), listOf(dinner("tue", "2026-10-27", "traybake").copy(cookedOn = "2026-10-27")))
        assertTrue(ThawPlan.forRange("2026-10-26", "2026-11-01", cookedFresh, catalog, "2026-10-26T09:00").steps.isEmpty())
        // Too late for a leftover: reheat it from frozen.
        val late = ThawPlan.forRange("2026-10-27", "2026-10-27", snapshot(listOf(frozen, fridge), plan), catalog, "2026-10-27T10:00").steps.single()
        assertTrue(late.quickThaw!!.startsWith("Reheat it from frozen"))
    }

    @Test
    fun theResultSerializes() {
        val s = snapshot(listOf(frozenThighs, frozenPeas), listOf(dinner("tue", "2026-10-27", "traybake", "thomas", "ande")))
        val plan = ThawPlan.forRange("2026-10-26", "2026-11-01", s, catalog, "2026-10-26T09:00")
        assertEquals(listOf("thomas", "ande"), plan.steps.single().meals.single().people)
        assertEquals(null, plan.steps.single().count) // two people: 1.2 kg, all three packs
        assertEquals("all 3", plan.steps.single().amount)
        val json = Json.encodeToString(ThawSchedule.serializer(), plan)
        assertEquals(plan, Json.decodeFromString(ThawSchedule.serializer(), json))
        assertTrue(json.contains("\"moveBy\":\"2026-10-26T20:00\""), json)
        assertEquals(ThawPlan.parse("2026-10-26T09:00"), ThawPlan.parse("2026-10-26T09:00:00"))
    }
}
