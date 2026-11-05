package io.github.wellnoted.batchwise.core.cooking

import io.github.wellnoted.batchwise.core.kitchen.Durations
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.steps.StepAnnotator
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Things found cooking for real: a seasoning step listing stock and olive oil, a spices step listing nothing, pasta with no timer. */
class StepIngredientsFieldTest {
    private fun ing(name: String) = RecipeIngredient(name, quantity = 1.0, unit = MeasureUnit.G)
    private fun names(text: String, vararg ings: String) = StepIngredients.mentioned(text, ings.map(::ing)).map { it.name }

    private val chicken = arrayOf(
        "Red potato", "Cooking oil spray", "Sea salt", "Black pepper", "Chicken thigh, boneless, skinless", "Smoked paprika", "Ground cumin",
        "Carrot", "Olive oil", "Chicken stock, low sodium",
    )

    @Test
    fun seasoningStepDoesNotPickUpStockOrOliveOil() {
        val got = names("Season the chicken with smoked paprika, cumin, salt and pepper. Spray with oil and rub the seasoning in.", *chicken)
        assertEquals(setOf("Cooking oil spray", "Sea salt", "Black pepper", "Smoked paprika", "Ground cumin"), got.toSet())
    }

    @Test
    fun mashStepStillTakesOliveOilAndStock() {
        val got = names("Mash the potatoes with olive oil and chicken stock until smooth. Season to taste.", *chicken)
        assertTrue("Olive oil" in got && "Chicken stock, low sodium" in got)
    }

    @Test
    fun aStepThatSaysSpicesTakesEverySpice() {
        val dahl = arrayOf("Olive oil", "Onion", "Curry powder", "Ground cumin", "Turmeric", "Cayenne pepper", "Red lentils, uncooked", "Vegetable stock", "Black pepper")
        val got = names("Add the spices and cook for a further 3-4 minutes to bring out their aromas.", *dahl)
        assertEquals(setOf("Curry powder", "Ground cumin", "Turmeric", "Cayenne pepper"), got.toSet())
    }

    @Test
    fun pastaByThePacketOffersATenMinuteTimer() {
        val text = "While the meatballs are cooking, cook pasta in boiling water according to package instructions and set aside."
        val span = assertNotNull(Durations.find(text).singleOrNull())
        assertEquals(600, span.seconds)
        assertTrue(span.implied)
        assertEquals(10, StepAnnotator.annotate(text).minMinutes)
        // A stored annotation with no time gets it too, and a stated time is left alone.
        assertEquals(10, StepAnnotator.withImplied(io.github.wellnoted.batchwise.core.steps.StepAnnotation(), text).minMinutes)
        assertEquals(1, Durations.find("Cook the pasta for 9 minutes according to package instructions.").size)
        assertNull(Durations.impliedByPacket("Season according to package instructions."))
    }

    @Test
    fun brownRiceIsLongerThanPasta() {
        assertEquals(40 * 60, Durations.find("Cook brown rice according to package instructions. Drain and set aside.").single().seconds)
    }

    @Test
    fun packetWordingVariants() {
        assertEquals(600, Durations.find("Cook the pasta according to packet instructions.").single().seconds)
        assertEquals(600, Durations.find("Cook your pasta as per packet instructions.").single().seconds)
        assertEquals(900, Durations.find("Cook your rice as per packet instructions. Once drained, add frozen peas.").single().seconds)
    }

    @Test
    fun preheatAndBoilStepIsNotAServeTimeStep() {
        val a = StepAnnotator.annotate("Preheat oven to 425°F / 220°C / Gas 7. Bring a large pot of water to a boil over high heat.")
        assertTrue(a.phase != io.github.wellnoted.batchwise.core.steps.Phase.SERVE, "was ${a.phase}")
        assertEquals(425, a.tempF)
    }

    @Test
    fun aStoredServeTimePreheatIsReadAgain() {
        val old = io.github.wellnoted.batchwise.core.steps.StepAnnotation(phase = io.github.wellnoted.batchwise.core.steps.Phase.SERVE, tempF = 425)
        val now = StepAnnotator.effective(old, "Preheat oven to 425°F. Bring a large pot of water to a boil over high heat.")
        assertTrue(now.phase != io.github.wellnoted.batchwise.core.steps.Phase.SERVE)
        // A real serve step is left alone.
        assertEquals(io.github.wellnoted.batchwise.core.steps.Phase.SERVE, StepAnnotator.effective(old, "When ready to eat, reheat in the microwave.").phase)
    }
}
