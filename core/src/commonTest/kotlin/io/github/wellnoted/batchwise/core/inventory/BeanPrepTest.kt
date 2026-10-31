package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.food.MapFoodCatalog
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.StockLevel
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.shopping.Demand
import io.github.wellnoted.batchwise.core.shopping.RoutingRules
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.units.UnitSystem
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Cooking dried beans ahead of a meal: the template, the lead time, what at home covers it, and the shopping list. */
class BeanPrepTest {
    private fun food(id: String, name: String) = Food(id, name, Nutrients(kcal = 130.0, proteinG = 8.0, fatG = 0.5, carbsTotalG = 23.0))

    private val canned = food("f:canned-black", "Beans, black, mature seeds, canned")
    private val dried = food("f:dry-black", "Beans, black, mature seeds, raw")
    private val cooked = food("f:cooked-black", "Beans, black, mature seeds, cooked, boiled")
    private val chickpeas = food("f:chickpeas", "Chickpeas, canned")
    private val green = food("f:green", "Beans, snap, green, canned")
    private val rice = food("f:rice", "Rice")
    private val catalog = MapFoodCatalog(listOf(canned, dried, cooked, chickpeas, green, rice))

    private val rules = RoutingRules("walmart")

    // 2026-11-02 is a Monday.
    private val monday10am = "2026-11-02T10:00"

    private fun entry(date: String, occasion: String = "dinner", recipe: String = "chili") = PlanEntry.ofRecipe(date, occasion, recipe, listOf(Attendee("thomas")))

    private fun demand(entry: PlanEntry, name: String, foodId: String?, amount: Double?, unit: MeasureUnit = MeasureUnit.G) =
        Demand(name, foodId, amount?.let { Quantity(it, unit) }, entry.id, date = entry.date)

    private fun needs(entries: List<PlanEntry>, demands: List<Demand>, recipeMinutes: Int? = null) =
        UpcomingPrep.needs(entries, demands, { (it.source as io.github.wellnoted.batchwise.core.household.MealSource.FromRecipe).recipeId }, { "Chili" }, catalog, { recipeMinutes })

    private fun compute(
        entries: List<PlanEntry>, demands: List<Demand>, stock: List<UpcomingPrep.BeanStock> = emptyList(),
        now: String = monday10am, homemade: Boolean = true, daysAhead: Int = 7, soak: Boolean = false, release: Int = 20, recipeMinutes: Int? = null,
    ) = UpcomingPrep.compute(needs(entries, demands, recipeMinutes), stock, now, homemade, daysAhead, soak, release)

    // ---- Recognising beans ----

    @Test
    fun readsBeanLinesByFoodAndWords() {
        assertEquals(BeanKind(BeanTypes.BLACK, BeanForm.CANNED), Beans.parse("Beans, black, mature seeds, canned"))
        assertEquals(BeanKind(BeanTypes.BLACK, BeanForm.DRIED), Beans.parse("Beans, black, mature seeds, raw"))
        assertEquals(BeanKind(BeanTypes.BLACK, BeanForm.COOKED), Beans.parse("Beans, black, mature seeds, cooked, boiled"))
        assertEquals(BeanKind(BeanTypes.CHICKPEA, BeanForm.CANNED), Beans.parse("Chickpeas, canned"))
        assertEquals(BeanKind(BeanTypes.CHICKPEA, null), Beans.parse("garbanzo beans"))
        assertEquals(BeanKind(BeanTypes.KIDNEY, null), Beans.parse("Kidney beans"))
        assertEquals(BeanTypes.GENERIC, Beans.parse("beans")!!.type)
        // Not beans we cook.
        listOf("Green beans", "Beans, snap, green, canned", "Refried beans", "Vanilla bean", "Black-eyed peas", "Bean sprouts", "Baked beans", "Soybeans", "Black bean sauce", "Lentils")
            .forEach { assertNull(Beans.parse(it), it) }
        // A line in cans is canned even when it doesn't say.
        assertEquals(BeanForm.CANNED, Beans.kind(null, "black beans", MeasureUnit.CAN)!!.form)
        assertEquals(BeanForm.DRIED, Beans.kind(dried.name, "black beans", MeasureUnit.CAN)!!.form) // the food wins
    }

    @Test
    fun weighsLinesAsCookedBeans() {
        val cannedKind = BeanKind(BeanTypes.BLACK, BeanForm.CANNED)
        assertEquals(500.0, Beans.cookedGrams(Quantity(2.0, MeasureUnit.CAN), null, cannedKind)!!, 1e-6)
        assertEquals(300.0, Beans.cookedGrams(Quantity(300.0, MeasureUnit.G), null, cannedKind)!!, 1e-6)
        // Dry weight turns into more cooked weight.
        assertEquals(230.0, Beans.cookedGrams(Quantity(100.0, MeasureUnit.G), null, BeanKind(BeanTypes.BLACK, BeanForm.DRIED))!!, 1e-6)
        assertNull(Beans.cookedGrams(Quantity(2.0, MeasureUnit.PINCH), null, cannedKind))
    }

    @Test
    fun weightsFollowTheUnitSystem() {
        assertEquals("1.2 kg", Beans.weightText(1200.0, UnitSystem.METRIC))
        assertEquals("450 g", Beans.weightText(452.0, UnitSystem.METRIC))
        assertEquals("1 lb", Beans.weightText(453.6, UnitSystem.US))
        assertEquals("8.8 oz", Beans.weightText(250.0, UnitSystem.US))
    }

    // ---- The template ----

    @Test
    fun theTemplateIsCookReleaseAndBoxWithNoSoakAndLeavesTheOthersAlone() {
        val t = ProcessTemplates.byId(BeanPrep.TEMPLATE)!!
        assertEquals(listOf("Pressure cook", "Pressure release", "Cool and box"), t.stages.map { it.name })
        assertTrue(t.stages.none { it.optional })
        assertEquals(StorageLocation.FRIDGE, t.finishLocation)
        assertEquals(listOf("kombucha", "sauerkraut", "sourdough-starter", BeanPrep.TEMPLATE), ProcessTemplates.ALL.map { it.template })
        // The soak is there when asked for, as an optional first stage.
        val soaked = BeanPrep.spec(BeanTypes.BLACK, soak = true)
        assertEquals(listOf("Soak", "Pressure cook", "Pressure release", "Cool and box"), soaked.stages.map { it.name })
        assertTrue(soaked.stages.first().optional)
        // The older templates look exactly as they did: no hours, nothing optional, and neither shows in their JSON.
        val json = Json { encodeDefaults = true; explicitNulls = false }
        val kombucha = json.encodeToString(ProcessSpec.serializer(), ProcessTemplates.KOMBUCHA)
        assertFalse("hours" in kombucha || "optional" in kombucha, kombucha)
        assertTrue("hours" in json.encodeToString(ProcessSpec.serializer(), t))
    }

    @Test
    fun timesAreTypicalInstantPotTimesFromDryByBeanType() {
        val chick = BeanPrep.spec(BeanTypes.CHICKPEA)
        val black = BeanPrep.spec(BeanTypes.BLACK)
        assertTrue(chick.leadHours() > black.leadHours())
        // 10 minutes to pressure + 28 minutes of cooking, then 20 minutes of release. The box adds nothing.
        assertEquals((10 + 28 + 20) / 60.0, black.leadHours(), 1e-9)
        assertEquals(63L, BeanPrep.leadMinutes(BeanTypes.BLACK, soak = false, releaseMinutes = 20)) // plus a 5 minute buffer
        assertEquals((10 + 40 + 20) / 60.0, chick.leadHours(), 1e-9)
        assertTrue("about 40 minutes" in chick.stages.first().instructions!!)
        assertTrue("typical" in chick.stages.first().instructions!!)
        // The release time is the user's to set.
        assertEquals((10 + 28 + 35) / 60.0, BeanPrep.spec(BeanTypes.BLACK, releaseMinutes = 35).leadHours(), 1e-9)
        assertTrue("about 35 minutes" in BeanPrep.spec(BeanTypes.BLACK, releaseMinutes = 35).stages[1].instructions!!)
        // Soaking first adds the soak and cooks for less.
        val soaked = BeanPrep.spec(BeanTypes.BLACK, soak = true)
        assertEquals(8 + (10 + 8 + 20) / 60.0, soaked.leadHours(), 1e-9)
    }

    @Test
    fun aStartedBatchKeepsItsDryWeightInTheNoteAndCountsNothing() {
        val item = Processes.start(BeanPrep.spec(BeanTypes.BLACK, true), "p1", "Cooked black beans", "2026-11-02", notes = BeanPrep.note(BeanTypes.BLACK, 500.0, true))
        assertNull(item.quantity)
        assertEquals(1150.0, BeanPrep.expectedCookedGrams(item)!!, 1e-6)
        assertTrue(item.inProgress)
        // Finishing with an amount is what puts beans in stock.
        val s = Snapshot().let { it.copy(data = it.data.copy(inventory = listOf(item))) }
        val done = Change.FinishProcess("p1", "2026-11-03", quantity = Quantity(1100.0, MeasureUnit.G), foodId = cooked.id).apply(s).data.inventory.single()
        assertEquals(Quantity(1100.0, MeasureUnit.G), done.quantity)
        assertFalse(done.inProgress)
        assertEquals("2026-11-08", done.expires) // five days in the fridge
        // Into the freezer, the fridge days don't apply.
        val frozen = Change.FinishProcess("p1", "2026-11-03", StorageLocation.FREEZER, Quantity(1100.0, MeasureUnit.G)).apply(s).data.inventory.single()
        assertNull(frozen.expires)
        assertEquals(StorageLocation.FREEZER, frozen.location)
    }

    // ---- Lead time ----

    @Test
    fun leadTimeIsMeasuredToWhenTheRecipeStartsNotWhenItIsEaten() {
        val e = entry("2026-11-05")
        val items = compute(listOf(e), listOf(demand(e, "Black beans", canned.id, 2.0, MeasureUnit.CAN)))
        val item = items.single()
        assertEquals("2026-11-05T18:00", item.mealAt)
        // The recipe has no time of its own, so it is taken as an hour: it starts at 5 pm.
        assertEquals("2026-11-05T17:00", item.neededBy)
        // 10 min to pressure + 28 cook + 20 release + 5 buffer = 63 minutes before that.
        assertEquals("2026-11-05T15:57", item.startBy)
        assertEquals(63 / 60.0, item.leadHours, 1e-9)
        assertEquals(PrepStatus.UPCOMING, item.status)
        assertEquals("chili", item.forRecipeId)
        assertEquals("Chili", item.forRecipeTitle)
        assertEquals("2026-11-05", item.mealDate)
        assertEquals(500.0, item.neededCookedGrams, 1e-6)
        assertEquals(225.0, item.dryGrams, 1e-6) // 500 / 2.3 rounded up to 25 g
        assertFalse(item.soak) // dry beans straight into the pot unless asked
        assertEquals("black", item.beanType)
        assertEquals(BeanPrep.TEMPLATE, item.processTemplateId)
        assertEquals("start_process", item.start.tool)
        assertEquals(225.0, item.start.amount, 1e-6)
        assertEquals(20, item.start.releaseMinutes)
        assertTrue("start the pressure cook" in item.reason(UnitSystem.US))
    }

    @Test
    fun theRecipesOwnTimeAndTheReleaseTimeMoveTheStart() {
        val e = entry("2026-11-05")
        val d = listOf(demand(e, "Chickpeas", chickpeas.id, 300.0))
        // Chickpeas: 10 + 40 + 20 + 5 = 75 minutes. A recipe started at 6 pm means beans started at 4:45 pm.
        assertEquals("2026-11-05T16:45", compute(listOf(e), d, recipeMinutes = 0).single().startBy)
        // A recipe that takes 30 minutes starts at 5:30.
        val half = compute(listOf(e), d, recipeMinutes = 30).single()
        assertEquals("2026-11-05T17:30", half.neededBy)
        assertEquals("2026-11-05T16:15", half.startBy)
        // A longer release starts them earlier.
        assertEquals("2026-11-05T16:30", compute(listOf(e), d, recipeMinutes = 0, release = 35).single().startBy)
    }

    @Test
    fun aStartInTheSmallHoursMovesToTheEveningBefore() {
        val breakfast = entry("2026-11-03", "breakfast")
        val item = compute(listOf(breakfast), listOf(demand(breakfast, "Black beans", canned.id, 300.0))).single()
        assertEquals("2026-11-03T08:00", item.mealAt)
        assertEquals("2026-11-03T07:00", item.neededBy)
        assertEquals("2026-11-02T21:00", item.startBy) // not 5:57 am
        assertEquals(PrepStatus.DUE_SOON, item.status)
    }

    @Test
    fun aMissedStartIsOverdueUntilTheMealHasPassed() {
        val tonight = entry("2026-11-02")
        val demands = listOf(demand(tonight, "Black beans", canned.id, 300.0))
        // Start-by was 3:57 pm; at 4:30 it has passed but the recipe hasn't started.
        val item = compute(listOf(tonight), demands, now = "2026-11-02T16:30").single()
        assertEquals(PrepStatus.OVERDUE, item.status)
        assertEquals("2026-11-02T15:57", item.startBy)
        // Once dinner has passed there is nothing left to warn about.
        assertTrue(compute(listOf(tonight), demands, now = "2026-11-02T18:30").isEmpty())
    }

    @Test
    fun anOvernightSoakIsOptionalAndMovesTheStartToTheMorning() {
        val e = entry("2026-11-05")
        val item = compute(listOf(e), listOf(demand(e, "Black beans", canned.id, 300.0)), soak = true).single()
        assertTrue(item.soak)
        // 8 h soak + 10 min to pressure + 8 cook + 20 release + 5 buffer = 8 h 43 min before 5 pm.
        assertEquals("2026-11-05T08:17", item.startBy)
        assertEquals(PrepStatus.UPCOMING, item.status)
        assertTrue(item.start.soak)
        assertTrue("start the soak" in item.reason(UnitSystem.US))
    }

    // ---- Canned and dried lines ----

    @Test
    fun cannedAndDriedLinesBothNeedCookedBeans() {
        val e = entry("2026-11-05")
        val dry = compute(listOf(e), listOf(demand(e, "Black beans", dried.id, 200.0))).single()
        assertEquals(460.0, dry.neededCookedGrams, 1e-6) // 200 g dry
        val canLine = compute(listOf(e), listOf(demand(e, "Black beans", canned.id, 1.0, MeasureUnit.CAN))).single()
        assertEquals(250.0, canLine.neededCookedGrams, 1e-6)
        // Lines of one food for several people add up.
        val sum = compute(listOf(e), listOf(demand(e, "Black beans", canned.id, 150.0), demand(e, "Black beans", canned.id, 150.0))).single()
        assertEquals(300.0, sum.neededCookedGrams, 1e-6)
        // Different beans in one recipe are separate batches.
        val both = compute(listOf(e), listOf(demand(e, "Black beans", canned.id, 150.0), demand(e, "Chickpeas", chickpeas.id, 150.0)))
        assertEquals(setOf("black", "chickpea"), both.map { it.beanType }.toSet())
    }

    @Test
    fun linesThatAreNotBeansAreLeftAlone() {
        val e = entry("2026-11-05")
        val none = compute(
            listOf(e),
            listOf(
                demand(e, "Rice", rice.id, 300.0), demand(e, "Green beans", green.id, 200.0), demand(e, "Refried beans", null, 200.0),
                demand(e, "Black beans", canned.id, null), // no amount: nothing to work out
            ),
        )
        assertTrue(none.isEmpty())
    }

    // ---- What's at home ----

    private fun stock(name: String, foodId: String, grams: Double, location: StorageLocation = StorageLocation.FRIDGE, expires: String? = "2026-12-31") =
        InventoryItem(name.lowercase(), name, foodId, Quantity(grams, MeasureUnit.G), location, expires = expires, added = "2026-11-01")

    private fun atHome(vararg items: InventoryItem) = UpcomingPrep.stock(items.toList(), emptyMap(), catalog)

    @Test
    fun cookedBeansAtHomeCoverTheMeal() {
        val e = entry("2026-11-05")
        val d = listOf(demand(e, "Black beans", canned.id, 500.0))
        assertTrue(compute(listOf(e), d, atHome(stock("Cooked black beans", cooked.id, 500.0))).isEmpty())
        // Canned beans in the pantry count too.
        assertTrue(compute(listOf(e), d, atHome(stock("Black beans", canned.id, 600.0, StorageLocation.PANTRY))).isEmpty())
        // Not enough: cook the rest.
        val part = compute(listOf(e), d, atHome(stock("Cooked black beans", cooked.id, 200.0))).single()
        assertEquals(300.0, part.neededCookedGrams, 1e-6)
        assertEquals(200.0, part.atHomeGrams, 1e-6)
    }

    @Test
    fun thingsThatDontCoverIt() {
        val e = entry("2026-11-05")
        val d = listOf(demand(e, "Black beans", canned.id, 500.0))
        // Dry beans aren't cooked beans.
        assertEquals(1, compute(listOf(e), d, atHome(stock("Black beans, dry", dried.id, 1000.0, StorageLocation.PANTRY))).size)
        // Another kind of bean.
        assertEquals(1, compute(listOf(e), d, atHome(stock("Chickpeas", chickpeas.id, 1000.0, StorageLocation.PANTRY))).size)
        // Gone by the meal.
        assertEquals(1, compute(listOf(e), d, atHome(stock("Cooked black beans", cooked.id, 1000.0, expires = "2026-11-04"))).size)
        // Running low, out, or not counted: nothing is assumed.
        assertEquals(1, compute(listOf(e), d, atHome(stock("Cooked black beans", cooked.id, 1000.0).copy(level = StockLevel.LOW))).size)
        assertEquals(1, compute(listOf(e), d, atHome(stock("Cooked black beans", cooked.id, 1000.0).copy(level = StockLevel.OUT))).size)
        assertEquals(1, compute(listOf(e), d, atHome(stock("Cooked black beans", cooked.id, 1000.0).copy(quantity = null))).size)
    }

    @Test
    fun aBatchAlreadyBeingCookedCoversTheMeal() {
        val e = entry("2026-11-05")
        val d = listOf(demand(e, "Black beans", canned.id, 500.0))
        val batch = Processes.start(BeanPrep.spec(BeanTypes.BLACK, true), "p1", "Cooked black beans", "2026-11-02", notes = BeanPrep.note(BeanTypes.BLACK, 300.0, true))
        assertTrue(compute(listOf(e), d, atHome(batch)).isEmpty()) // 300 g dry makes 690 g
        val small = Processes.start(BeanPrep.spec(BeanTypes.BLACK, true), "p2", "Cooked black beans", "2026-11-02", notes = BeanPrep.note(BeanTypes.BLACK, 100.0, true))
        assertEquals(270.0, compute(listOf(e), d, atHome(small)).single().neededCookedGrams, 1e-6)
    }

    @Test
    fun earlierMealsTakeTheBeansAtHomeFirst() {
        val a = entry("2026-11-03")
        val b = entry("2026-11-04", recipe = "burritos")
        val d = listOf(demand(a, "Black beans", canned.id, 400.0), demand(b, "Black beans", canned.id, 400.0))
        val item = compute(listOf(a, b), d, atHome(stock("Cooked black beans", cooked.id, 500.0))).single()
        assertEquals("burritos", item.forRecipeId) // the first meal is covered
        assertEquals(300.0, item.neededCookedGrams, 1e-6)
    }

    // ---- Which meals, and how many batches ----

    @Test
    fun pastDatesAndFarOnesAreLeftOut() {
        val yesterday = entry("2026-11-01")
        val earlierToday = entry("2026-11-02", "breakfast")
        val far = entry("2026-11-20")
        val cooked = entry("2026-11-04").copy(cookedOn = "2026-11-02")
        val all = listOf(yesterday, earlierToday, far, cooked)
        assertTrue(compute(all, all.map { demand(it, "Black beans", canned.id, 400.0) }).isEmpty())
        // A longer look ahead reaches the far one.
        assertEquals("2026-11-20", compute(all, all.map { demand(it, "Black beans", canned.id, 400.0) }, daysAhead = 31).single().mealDate)
    }

    @Test
    fun mealsDaysApartShareABatchAndFarOnesDont() {
        val a = entry("2026-11-04")
        val b = entry("2026-11-06", recipe = "burritos")
        val c = entry("2026-11-12", recipe = "soup")
        val d = listOf(a, b, c).map { demand(it, "Black beans", canned.id, 400.0) }
        val items = compute(listOf(a, b, c), d, daysAhead = 14)
        assertEquals(2, items.size)
        val first = items.first()
        assertEquals("2026-11-04", first.mealDate)
        assertEquals(800.0, first.neededCookedGrams, 1e-6)
        assertEquals(listOf("burritos"), first.alsoFor.map { it.recipeId })
        assertEquals("soup", items.last().forRecipeId)
        assertEquals(items.map { it.startBy }.sorted(), items.map { it.startBy }) // soonest first
    }

    @Test
    fun nothingWithoutTheSettingOrWithoutBeans() {
        val e = entry("2026-11-05")
        val d = listOf(demand(e, "Black beans", canned.id, 400.0))
        assertTrue(compute(listOf(e), d, homemade = false).isEmpty())
        assertTrue(compute(listOf(e), listOf(demand(e, "Rice", rice.id, 300.0))).isEmpty())
        assertTrue(compute(emptyList(), emptyList()).isEmpty())
    }

    // ---- The setting ----

    @Test
    fun theSettingIsOffByDefaultAndSyncsAsAChange() {
        assertFalse(Household().homemadeBeans)
        val s = Snapshot()
        val on = Change.SetHomemadeBeans(true)
        val next = on.apply(s)
        assertTrue(next.data.household.homemadeBeans)
        // Undo puts it back, and the change survives the wire.
        assertFalse(on.inverse(s).single().apply(next).data.household.homemadeBeans)
        val wire = Json { classDiscriminator = "kind"; encodeDefaults = true }
        assertEquals(on, wire.decodeFromString(Change.serializer(), wire.encodeToString(Change.serializer(), on)))
        // Older household data, written before the field, reads as off.
        val old = Json { ignoreUnknownKeys = true }.decodeFromString(Household.serializer(), "{}")
        assertFalse(old.homemadeBeans)
    }

    // ---- The shopping list ----

    private fun shop(demands: List<Demand>, homemade: Boolean, stock: List<UpcomingPrep.BeanStock> = emptyList()): Pair<io.github.wellnoted.batchwise.core.shopping.ShoppingList, HomemadeBeans.Split> {
        val split = HomemadeBeans.split(demands, homemade, catalog, stock)
        return ShoppingListBuilder(catalog).build(split.demands, rules).copy(homeCooked = split.lines) to split
    }

    @Test
    fun withTheSettingOnCannedBeansLeaveTheListButStayVisible() {
        val e = entry("2026-11-05")
        val d = listOf(
            demand(e, "Black beans", canned.id, 2.0, MeasureUnit.CAN), demand(e, "Rice", rice.id, 300.0),
            demand(e, "Chickpeas", chickpeas.id, 1.0, MeasureUnit.CAN),
        )
        val (list, split) = shop(d, homemade = true)
        assertEquals(listOf("Rice"), list.items.map { it.name })
        assertEquals(listOf("Beans, black, mature seeds, canned", "Chickpeas, canned"), list.homeCooked.map { it.name })
        val black = list.homeCooked.first()
        assertEquals(500.0, black.neededCookedGrams, 1e-6)
        assertEquals(500.0, black.toCookGrams, 1e-6)
        assertEquals(225.0, black.dryGrams!!, 1e-6)
        assertTrue(black.text(UnitSystem.METRIC).startsWith("Covered by home-cooked beans: 500 g cooked black beans"), black.text(UnitSystem.METRIC))
        assertEquals(listOf(rice.id), split.demands.map { it.foodId })
    }

    @Test
    fun withTheSettingOffNothingChanges() {
        val e = entry("2026-11-05")
        val d = listOf(demand(e, "Black beans", canned.id, 2.0, MeasureUnit.CAN))
        val (list, split) = shop(d, homemade = false)
        assertEquals(listOf("Beans, black, mature seeds, canned"), list.items.map { it.name })
        assertTrue(list.homeCooked.isEmpty())
        assertEquals(d, split.demands)
    }

    @Test
    fun whatACookedBatchCantCoverStaysOnTheList() {
        val e = entry("2026-11-05")
        val d = listOf(
            demand(e, "Black beans", canned.id, null), // no amount
            demand(e, "Black beans", canned.id, 3.0, MeasureUnit.PINCH), // can't be weighed
            demand(e, "Dried black beans", dried.id, 200.0), // bought dry, as before
            demand(e, "Green beans", green.id, 200.0),
        )
        val (list, split) = shop(d, homemade = true)
        assertTrue(split.lines.isEmpty())
        assertEquals(d.size, split.demands.size)
        assertTrue(list.items.isNotEmpty())
        assertTrue(list.items.any { it.name == dried.name })
        assertTrue(list.items.any { it.name == green.name })
    }

    @Test
    fun cookedBeansAtHomeShowOnTheCoveredLine() {
        val e = entry("2026-11-05")
        val d = listOf(demand(e, "Black beans", canned.id, 500.0))
        val line = shop(d, true, atHome(stock("Cooked black beans", cooked.id, 200.0))).second.lines.single()
        assertEquals(200.0, line.atHomeGrams, 1e-6)
        assertEquals(300.0, line.toCookGrams, 1e-6)
        assertTrue("200 g already at home" in line.text(UnitSystem.METRIC))
        val all = shop(d, true, atHome(stock("Cooked black beans", cooked.id, 900.0))).second.lines.single()
        assertNull(all.dryGrams)
        assertTrue("dry" !in all.text(UnitSystem.METRIC))
    }

    @Test
    fun identicalLinesForSeveralPeopleAreAllCovered() {
        val e = entry("2026-11-05")
        val one = demand(e, "Black beans", canned.id, 150.0)
        val split = HomemadeBeans.split(listOf(one, one, demand(e, "Rice", rice.id, 100.0)), true, catalog, emptyList())
        assertEquals(1, split.demands.size)
        assertEquals(300.0, split.lines.single().neededCookedGrams, 1e-6)
        assertNotNull(split.lines.single().dryGrams)
    }
}
