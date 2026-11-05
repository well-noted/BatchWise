package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.Snapshot
import io.github.wellnoted.batchwise.core.steps.Phase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CookSchedulerTest {
    private fun recipe(id: String, vararg steps: String) =
        Recipe(id = id, title = id, servings = 4.0, ingredients = emptyList(), steps = steps.map { Step(it) })

    private val roast = recipe(
        "roast",
        "Chop the sweet potatoes.",
        "Roast in the oven at 400°F for 40 minutes.",
        "Divide between 4 containers.",
        "When it's time to eat, reheat for 2 minutes.",
    )
    private val stirFry = recipe(
        "stirfry",
        "Slice the peppers and mince the garlic.",
        "Sear the chicken in a pan for 8 minutes.",
        "Add the peppers and fry for 5 minutes.",
        "Divide between 4 containers.",
    )

    @Test
    fun interleavesActiveWorkIntoPassiveTime() {
        val s = CookScheduler.schedule(listOf(roast, stirFry))
        // The serve-time reheat step is not part of the cook session.
        assertEquals(listOf(Phase.SERVE), s.excluded.map { it.annotation.phase })

        val ovenStart = s.tasks.first { it.task.recipeId == "roast" && it.task.stepIndex == 1 }.start
        val searStart = s.tasks.first { it.task.recipeId == "stirfry" && it.task.stepIndex == 1 }.start
        // The roast has the longest chain, so it's prepped and in the oven first, and the stir fry happens while it roasts.
        assertTrue(ovenStart < searStart, "oven $ovenStart, sear $searStart")
        assertTrue(s.totalMinutes < s.sequentialMinutes, "parallel ${s.totalMinutes} vs sequential ${s.sequentialMinutes}")
        assertEquals(5 + 40 + 5, s.totalMinutes) // chop, roast, pack. Everything else fits inside the roast.
    }

    @Test
    fun keepsEachRecipesOrderAndNeverDoublebooksTheCook() {
        val s = CookScheduler.schedule(listOf(roast, stirFry))
        for (id in listOf("roast", "stirfry")) {
            val mine = s.tasks.filter { it.task.recipeId == id }.sortedBy { it.task.stepIndex }
            mine.zipWithNext().forEach { (a, b) -> assertTrue(b.start >= a.end, "$id step ${b.task.stepIndex} starts before ${a.task.stepIndex} ends") }
        }
        val handsOn = s.tasks.map { it.start until it.handsOnUntil }.sortedBy { it.first }
        handsOn.zipWithNext().forEach { (a, b) -> assertTrue(b.first >= a.last + 1, "cook double-booked: $a and $b") }
    }

    @Test
    fun ovenTemperatureConflictsSerialise() {
        val cake = recipe("cake", "Bake in the oven at 350°F for 30 minutes.")
        val veg = recipe("veg", "Roast in the oven at 425°F for 30 minutes.")
        val s = CookScheduler.schedule(listOf(cake, veg))
        val (a, b) = s.tasks.sortedBy { it.start }
        assertTrue(b.start >= a.end, "one oven can't hold two temperatures at once")

        val twoOvens = CookScheduler.schedule(listOf(cake, veg), KitchenSetup(ovens = 2))
        assertEquals(32, twoOvens.totalMinutes) // the second dish goes in after 2 min of setup
    }

    @Test
    fun overnightStepsAreDoneAhead() {
        val oats = recipe("oats", "Mix the oats and milk.", "Soak overnight in the fridge.")
        val s = CookScheduler.schedule(listOf(oats))
        assertEquals(1, s.tasks.size)
        assertEquals(1, s.excluded.size)
        assertTrue(s.tasks.single().task.miseEnPlace)
    }

    @Test
    fun stepsOffTheTimelineSayWhenTheyHappen() {
        val oats = recipe("oats", "Mix the oats and milk.", "Soak overnight in the fridge.")
        val marinated = recipe("marinated", "Marinate the chicken in the fridge overnight.", "Sear the chicken in a pan for 8 minutes.")
        val s = CookScheduler.schedule(listOf(oats, marinated, roast))
        // Soaking follows the mixing, so it's left going after the session; marinating comes first, so the day before.
        assertEquals(listOf("oats"), s.overnightAfter.map { it.recipeId })
        assertEquals(listOf("marinated" to 0), s.dayBefore.map { it.recipeId to it.stepIndex })
        assertEquals(listOf("roast" to 3), s.atServing.map { it.recipeId to it.stepIndex })
        assertEquals(s.excluded.toSet(), (s.dayBefore + s.overnightAfter + s.atServing).toSet())
    }

    @Test
    fun twoCooksShareTheWork() {
        val a = recipe("a", "Dice the onions.", "Sear the beef in a pan for 10 minutes.")
        val b = recipe("b", "Chop the carrots.", "Fry the carrots in a pan for 10 minutes.")
        assertEquals(30, CookScheduler.schedule(listOf(a, b)).totalMinutes)
        assertEquals(15, CookScheduler.schedule(listOf(a, b), KitchenSetup(cooks = 2)).totalMinutes)
    }

    @Test
    fun twoDishesAtOneTemperatureGoInStaggeredSoTheyFinishTogether() {
        val chicken = recipe("chicken", "Roast the chicken in the oven at 425°F for 25 minutes.")
        val squash = recipe("squash", "Roast the squash in the oven at 425°F for 15 minutes.")
        val s = CookScheduler.schedule(listOf(chicken, squash), KitchenSetup(ovens = 2, doubleOven = true))
        val c = s.tasks.single { it.task.recipeId == "chicken" }
        val q = s.tasks.single { it.task.recipeId == "squash" }
        assertEquals(c.end, q.end, "both come out together")
        assertEquals(10, q.start - c.start, "the squash goes in after the chicken has cooked 10 minutes")
        assertTrue(c.note!!.startsWith("Preheat the double oven to 425°F"), c.note)
        assertTrue(q.note!!.contains("10 min after chicken went in") && q.note!!.contains("finish together"), q.note)
        // A one-oven household is told "oven", and different temperatures are not staggered.
        assertTrue(CookScheduler.schedule(listOf(chicken, squash)).tasks.any { it.note?.startsWith("Preheat the oven to 425") == true })
        val other = recipe("other", "Roast the potatoes in the oven at 350°F for 15 minutes.")
        assertTrue(CookScheduler.schedule(listOf(chicken, other), KitchenSetup(ovens = 2)).tasks.all { it.note == null })
    }

    @Test
    fun aPreheatStepIsNeverHeldBackToFinishWithABake() {
        val a = recipe("a", "Preheat the oven to 425°F.", "Roast the chicken in the oven at 425°F for 25 minutes.")
        val b = recipe("b", "Preheat the oven to 425°F.", "Roast the squash in the oven at 425°F for 15 minutes.")
        val s = CookScheduler.schedule(listOf(a, b), KitchenSetup(ovens = 2))
        assertTrue(s.tasks.filter { it.task.stepIndex == 0 }.all { it.start <= 2 }, "preheats start straight away")
        assertEquals(s.tasks.single { it.task.recipeId == "a" && it.task.stepIndex == 1 }.end, s.tasks.single { it.task.recipeId == "b" && it.task.stepIndex == 1 }.end)
    }

    @Test
    fun noMorePansThanLargeBurners() {
        val pans = listOf("a", "b", "c").map { recipe(it, "Sear the meat in a large pan for 10 minutes.") }
        fun overlap(s: CookSchedule) = s.tasks.maxOf { t -> s.tasks.count { o -> o.start < t.end && t.start < o.end } }
        val two = CookScheduler.schedule(pans, KitchenSetup(cooks = 3, burners = 2))
        assertEquals(2, overlap(two))
        assertEquals(20, two.totalMinutes)
        assertEquals(3, overlap(CookScheduler.schedule(pans, KitchenSetup(cooks = 3, burners = 4))))
    }

    @Test
    fun theHouseholdsEquipmentBecomesTheKitchenSetup() {
        val standard = Household().kitchenSetup()
        assertEquals(KitchenSetup(), standard, "nothing is assumed about anyone's kitchen until they list it")
        val mine = Household(
            appliances = listOf(Appliance(ApplianceType.DOUBLE_OVEN), Appliance(ApplianceType.LARGE_BURNER, 2), Appliance(ApplianceType.INSTANT_POT)),
            instantPotBeans = true,
        ).kitchenSetup()
        assertEquals(2, mine.ovens)
        assertTrue(mine.doubleOven)
        assertEquals(2, mine.burners)
        assertEquals(1, mine.instantPots)
        assertTrue(mine.instantPotBeans)
        // The Instant Pot choice means nothing without an Instant Pot.
        assertEquals(false, Household(appliances = listOf(Appliance(ApplianceType.OVEN)), instantPotBeans = true).kitchenSetup().instantPotBeans)
        assertEquals(1, Household(appliances = listOf(Appliance(ApplianceType.MICROWAVE))).kitchenSetup().ovens, "never zero ovens")
    }

    @Test
    fun applianceChangesApplyAndUndo() {
        val before = Snapshot()
        val two = Change.SetAppliance(ApplianceType.DOUBLE_OVEN, 1).apply(before)
        assertEquals(listOf(Appliance(ApplianceType.DOUBLE_OVEN, 1)), two.data.household.appliances)
        val more = Change.SetAppliance(ApplianceType.INSTANT_POT, 1).apply(two)
        assertEquals(listOf(ApplianceType.DOUBLE_OVEN, ApplianceType.INSTANT_POT), more.data.household.appliances.map { it.type })
        val undone = Change.SetAppliance(ApplianceType.INSTANT_POT, 1).inverse(two).fold(more) { acc, c -> c.apply(acc) }
        assertEquals(two.data.household.appliances, undone.data.household.appliances)
        assertEquals(emptyList(), Change.SetAppliance(ApplianceType.DOUBLE_OVEN, 0).apply(two).data.household.appliances)
        assertTrue(Change.SetInstantPotBeans(true).apply(before).data.household.instantPotBeans)
    }

    @Test
    fun driedBeansGoInTheInstantPotWhenTheHouseholdAlwaysDoesThat() {
        val chili = recipe("chili", "Cook the dried black beans until tender.", "Stir in the spices and simmer for 10 minutes.")
        val pot = KitchenSetup(instantPots = 1, instantPotBeans = true)
        val s = CookScheduler.schedule(listOf(chili), pot)
        val beans = s.tasks.single { it.task.stepIndex == 0 }
        assertEquals(28 + 15 + CookScheduler.POT_COMES_UP_MINUTES, beans.end - beans.start)
        assertTrue(beans.task.annotation.passive)
        assertTrue(beans.note!!.contains("Instant Pot") && beans.note!!.contains("28 min"), beans.note)
        // The setting off, or canned beans, leaves the step alone.
        assertEquals(null, CookScheduler.schedule(listOf(chili), KitchenSetup()).tasks.first().note)
        val canned = recipe("canned", "Add the black beans and simmer for 10 minutes.")
        assertEquals(null, CookScheduler.schedule(listOf(canned), pot).tasks.single().note)
    }

    @Test
    fun onlyAsManyPotsAsTheHouseholdHas() {
        val a = recipe("a", "Cook the dried chickpeas until tender.")
        val b = recipe("b", "Cook the dried lentils until tender.")
        val one = CookScheduler.schedule(listOf(a, b), KitchenSetup(cooks = 2, instantPots = 1, instantPotBeans = true))
        val (x, y) = one.tasks.sortedBy { it.start }
        assertTrue(y.start >= x.end, "one pot, one batch at a time")
        val two = CookScheduler.schedule(listOf(a, b), KitchenSetup(cooks = 2, instantPots = 2, instantPotBeans = true))
        assertTrue(two.totalMinutes < one.totalMinutes)
    }

    @Test
    fun theReferenceTableKnowsCommonStaples() {
        assertEquals("brown-rice", CookingReference.find("Cook the brown rice")!!.id)
        assertEquals(StapleKind.PASTA, CookingReference.find("cook brown rice noodles")!!.kind)
        assertEquals("red-lentil", CookingReference.find("Simmer the red lentils")!!.id)
        assertEquals("chickpea", CookingReference.find("drain the chickpeas")!!.id)
        assertEquals(null, CookingReference.find("Chop the onions"))
        assertTrue(CookingReference.ALL.all { it.stovetopMinutes > 0 })
        assertTrue(CookingReference.ALL.map { it.id }.let { it.size == it.toSet().size }, "ids are unique")
    }
}
