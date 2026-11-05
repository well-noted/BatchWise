package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Step
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlanOrderTest {
    private fun recipe(id: String, vararg steps: String) = Recipe(id = id, title = id, servings = 4.0, ingredients = emptyList(), steps = steps.map { Step(it) })

    @Test
    fun aStepDraggedAboveOneItNeedsStaysBelowIt() {
        val keys = listOf("a/0", "b/0", "a/1", "b/1")
        assertEquals(listOf("b/0", "a/0", "a/1", "b/1"), PlanOrder.move(keys, 1, 0), "an independent recipe's step moves freely")
        // a/1 dragged to the very top can't precede a/0: the recipe's own steps keep their order.
        val up = PlanOrder.move(keys, 2, 0)
        assertTrue(up.indexOf("a/0") < up.indexOf("a/1"))
        // a/0 dragged to the bottom can't follow a/1.
        val down = PlanOrder.move(keys, 0, 3)
        assertTrue(down.indexOf("a/0") < down.indexOf("a/1"))
        assertEquals(keys.toSet(), down.toSet())
    }

    @Test
    fun reconcileDropsGoneStepsAndAppendsNewOnes() {
        assertEquals(listOf("b/0", "a/0", "a/1"), PlanOrder.reconcile(listOf("b/0", "a/0", "x/9"), listOf("a/0", "a/1", "b/0")))
        assertEquals(emptyList(), PlanOrder.reconcile(listOf("x/1"), listOf("a/0")))
    }

    @Test
    fun theCooksOrderDecidesWhichOfTwoIndependentStepsGoesFirst() {
        val a = recipe("a", "Dice the onions for 5 minutes.")
        val b = recipe("b", "Chop the carrots for 5 minutes.")
        val first = CookScheduler.schedule(listOf(a, b), order = listOf("b/0", "a/0"))
        assertEquals("b", first.tasks.minBy { it.start }.task.recipeId)
        val other = CookScheduler.schedule(listOf(a, b), order = listOf("a/0", "b/0"))
        assertEquals("a", other.tasks.minBy { it.start }.task.recipeId)
    }

    @Test
    fun aTimedStepKeepsRunningWhileOthersHappen() {
        val roast = recipe("roast", "Roast in the oven at 400°F for 40 minutes.")
        val prep = recipe("prep", "Dice the onions for 5 minutes.", "Slice the peppers for 5 minutes.")
        val s = CookScheduler.schedule(listOf(roast, prep), order = listOf("prep/0", "prep/1", "roast/0"))
        val oven = s.tasks.single { it.task.recipeId == "roast" }
        assertEquals(40, oven.end - oven.start)
        // The oven step is passive, so the prep still happens during it.
        assertTrue(s.tasks.filter { it.task.recipeId == "prep" }.all { it.start < oven.end })
    }
}
