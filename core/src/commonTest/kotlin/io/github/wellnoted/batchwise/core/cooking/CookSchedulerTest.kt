package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Step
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
}
