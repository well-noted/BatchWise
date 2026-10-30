package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.steps.StepAnnotator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CookingPlanTest {
    private fun ing(name: String, q: Double? = 100.0) = RecipeIngredient(name, quantity = q, unit = MeasureUnit.G)

    private val roast = Recipe(
        "roast", "Roast", 4.0,
        listOf(ing("sweet potatoes"), ing("olive oil"), ing("sesame oil"), ing("salt", null), ing("chicken breast")),
        listOf(
            "Chop the sweet potatoes.",
            "Toss with the olive oil and salt.",
            "Roast in the oven at 400°F for 40 minutes.",
            "Divide between 4 containers.",
            "When it's time to eat, reheat for 2 minutes.",
        ).map { Step(it) },
    )
    private val stirFry = Recipe(
        "stirfry", "Stir fry", 4.0, listOf(ing("chicken breast"), ing("peppers")),
        listOf("Slice the peppers.", "Sear the chicken in a pan for 8 minutes.", "Divide between 4 containers.").map { Step(it) },
    )

    @Test
    fun recipePagesFollowTheStepsWithTimeline() {
        val p = CookingPlan.forRecipe(roast)
        assertEquals(5, p.size)
        assertEquals(listOf(0, 5, 10, 50), p.pages.take(4).map { it.startMinute })
        assertEquals(55, p.totalMinutes) // the serve-time reheat is off the timeline
        assertEquals("At serving", p.pages.last().lead)
        assertEquals(0, p.pages.last().minutes)
        assertEquals(55, p.elapsedMinutes(4))
        assertEquals(50, p.remainingMinutes(1))
        assertEquals(p.pages[1], p.next(0))
        assertNull(p.next(4))
    }

    @Test
    fun stepsOnlyShowTheIngredientsTheyMention() {
        val p = CookingPlan.forRecipe(roast)
        assertEquals(listOf("sweet potatoes"), p.pages[0].ingredients.map { it.ingredient.name })
        // "olive oil" is named in full; "sesame oil" shares the word oil but isn't mentioned.
        assertEquals(listOf("olive oil", "salt"), p.pages[1].ingredients.map { it.ingredient.name })
        assertTrue(p.pages[2].ingredients.isEmpty())
        assertEquals(Quantity(100.0, MeasureUnit.G), p.pages[0].ingredients.single().quantity)
        assertNull(p.pages[1].ingredients[1].quantity) // "salt" has no amount
    }

    @Test
    fun amountsComeFromThePortionLookup() {
        val p = CookingPlan.forRecipe(roast, amount = { i -> Quantity(42.0, MeasureUnit.G).takeIf { i.name == "sweet potatoes" } })
        assertEquals(42.0, p.pages[0].ingredients.single().quantity!!.amount)
    }

    @Test
    fun segmentsMarkCurrentAndDone() {
        val p = CookingPlan.forRecipe(roast)
        val seg = p.segments(current = 2)
        assertEquals(listOf(SegmentState.DONE, SegmentState.DONE, SegmentState.CURRENT, SegmentState.TODO, SegmentState.TODO), seg.map { it.state })
        assertTrue(seg[2].weight > seg[0].weight) // the 40-minute roast is wider than the 5-minute chop
        assertTrue(seg[2].handsFree)
        assertEquals(SegmentState.DONE, p.segments(0, done = setOf(3))[3].state)
        assertEquals(4, p.clamp(99))
        assertEquals(0, p.clamp(-1))
    }

    @Test
    fun sceneFollowsEquipmentAndPhase() {
        fun scene(t: String) = StepScene.of(t, StepAnnotator.annotate(t))
        assertEquals(StepScene.OVEN, scene("Roast in the oven for 40 minutes."))
        assertEquals(StepScene.PAN, scene("Sear the chicken in a pan."))
        assertEquals(StepScene.SIMMER, scene("Simmer the sauce in a pot for 10 minutes."))
        assertEquals(StepScene.CHOP, scene("Dice the onion."))
        assertEquals(StepScene.PACK, scene("Divide between 4 containers."))
        assertEquals(StepScene.GENERIC, scene("Taste and adjust."))
    }

    @Test
    fun noStepImageYet() {
        assertNull(CookingPlan.forRecipe(roast).pages.first().imageRef)
        val p = CookingPlan.forRecipe(roast, stepImage = { r, i -> "photo/$r/$i" })
        assertEquals("photo/roast/2", p.pages[2].imageRef)
    }

    @Test
    fun sessionPagesFollowTheInterleavedSchedule() {
        val schedule = CookScheduler.schedule(listOf(roast, stirFry))
        val session = PrepSession(
            listOf(roast, stirFry).map { SessionRecipe(it, emptyList(), emptyList(), emptyList(), false) },
            emptyList(), emptyList(), schedule, emptyList(),
        )
        val p = CookingPlan.forSession(session)
        // Scheduled steps in the order they start, none of the serve-time ones.
        assertEquals(schedule.tasks.map { it.task.recipeId to it.task.stepIndex }, p.pages.map { it.recipeId to it.stepIndex })
        assertEquals(schedule.totalMinutes, p.totalMinutes)
        val sear = p.pages.first { it.recipeId == "stirfry" && it.stepIndex == 1 }
        val roastStep = p.pages.first { it.recipeId == "roast" && it.stepIndex == 2 }
        // The stir fry happens while the roast is in the oven.
        assertTrue(sear.startMinute in roastStep.startMinute until roastStep.endMinute)
        assertEquals(setOf("roast", "stirfry"), p.segments(0).map { it.recipeId }.toSet())
        assertEquals(listOf("roast" to "Roast", "stirfry" to "Stir fry"), p.recipes)
    }

    private val pizza = Recipe(
        "tt-chickpea-wheat-pizza", "Chickpea-Wheat Pizza with Mozzarella and Olives", 4.0,
        listOf(
            "Chickpea flour (besan)", "Bread flour", "Instant or active dry yeast", "Water, warm", "Olive oil, for the dough",
            "Olive oil, for the pan and crust", "Marinara sauce", "Mozzarella, low-moisture part-skim", "Green olives", "Black olives", "Dried oregano",
        ).map { ing(it) },
        listOf(
            "Pour the flour mixture and the dough olive oil into the yeast water.",
            "Oil a 12-inch pizza pan with part of the pan-and-crust olive oil.",
            "Spread the marinara over the crust, leaving a ½-inch border.",
            "Sprinkle on the mozzarella, then scatter the green and black olives over it and finish with oregano.",
        ).map { Step(it) },
    )

    private fun names(step: Int) = CookingPlan.forRecipe(pizza).pages[step].ingredients.map { it.ingredient.name }

    @Test
    fun marinaraStepNamesTheSauceNotTheCrustOil() {
        assertEquals(listOf("Marinara sauce"), names(2))
    }

    @Test
    fun mozzarellaStepListsCheeseOlivesAndOregano() {
        assertEquals(
            listOf("Mozzarella, low-moisture part-skim", "Green olives", "Black olives", "Dried oregano"),
            names(3),
        )
    }

    @Test
    fun sameHeadOilLinesAreToldApartByPurpose() {
        assertEquals(
            listOf("Chickpea flour (besan)", "Bread flour", "Instant or active dry yeast", "Water, warm", "Olive oil, for the dough"),
            names(0),
        )
        assertEquals(listOf("Olive oil, for the pan and crust"), names(1))
    }

    @Test
    fun modifierPicksBetweenSiblingsAndBareNounListsThemAll() {
        val r = Recipe(
            "r", "R", 2.0, listOf("Chickpea flour (besan)", "Bread flour", "Olive oil, for the dough", "Olive oil, for the pan").map { ing(it) },
            listOf("Whisk the bread flour.", "Add the flour.", "Add the olive oil.").map { Step(it) },
        )
        val p = CookingPlan.forRecipe(r)
        assertEquals(listOf("Bread flour"), p.pages[0].ingredients.map { it.ingredient.name })
        assertEquals(listOf("Chickpea flour (besan)", "Bread flour"), p.pages[1].ingredients.map { it.ingredient.name })
        assertEquals(listOf("Olive oil, for the dough", "Olive oil, for the pan"), p.pages[2].ingredients.map { it.ingredient.name })
    }
}
