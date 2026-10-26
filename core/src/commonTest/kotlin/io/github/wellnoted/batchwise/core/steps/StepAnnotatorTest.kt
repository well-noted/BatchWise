package io.github.wellnoted.batchwise.core.steps

import io.github.wellnoted.batchwise.core.cooking.CookScheduler
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.Step
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StepAnnotatorTest {
    private fun minutes(text: String): Pair<Int?, Int?> = StepAnnotator.annotate(text).let { it.minMinutes to it.maxMinutes }

    @Test
    fun timesWrittenInWords() {
        assertEquals(60 to 60, minutes("Simmer for an hour, stirring now and then."))
        assertEquals(30 to 30, minutes("Bake for half an hour until golden."))
        assertEquals(30 to 30, minutes("Chill for a half hour."))
        assertEquals(2 to 2, minutes("Cook for a couple of minutes."))
        assertEquals(2 to 2, minutes("Rest for a couple minutes."))
        assertEquals(3 to 3, minutes("Toast the spices for a few minutes."))
        assertEquals(1 to 2, minutes("Stir for a minute or two."))
        assertEquals(2 to 3, minutes("Fry for two to three minutes per side."))
        assertEquals(2 to 3, minutes("Roast for two or three hours.").let { (a, b) -> a!! / 60 to b!! / 60 })
        assertEquals(45 to 45, minutes("Braise for forty-five minutes."))
        assertEquals(25 to 25, minutes("Bake for twenty five minutes."))
        assertEquals(90 to 90, minutes("Roast for an hour and a half."))
        assertEquals(90 to 90, minutes("Roast for one and a half hours."))
        assertEquals(150 to 150, minutes("Slow cook for 2 and a half hours."))
        assertEquals(10 to 10, minutes("Let it stand ten minutes."))
        assertEquals(1 to 1, minutes("Microwave for half a minute, then stir and microwave half a minute more."))
    }

    @Test
    fun wordsThatAreNotTimesAreLeftAlone() {
        assertEquals(null to null, minutes("Stir a second time and add one onion."))
        assertEquals(null to null, minutes("Cook to a minimum internal temperature."))
        assertEquals(5 to 5, minutes("Add one onion and fry for 5 minutes."))
        assertNull(StepAnnotator.annotate("Toss the salad with a few herbs.").minMinutes)
        assertEquals("1 to 2 minutes, 1.5 hour", StepAnnotator.digitTimes("a minute or two, an hour and a half"))
    }

    @Test
    fun aSpelledOutSlowStepGoesFirstInTheTimeline() {
        // With digits only this was the 5-minute default and started after the 20-minute bake.
        val soup = Recipe("soup", "Soup", 4.0, emptyList(), steps = listOf(Step("Cook the beans in a slow cooker for an hour.")))
        val bake = Recipe("bake", "Bake", 4.0, emptyList(), steps = listOf(Step("Bake at 400°F for 20 minutes.")))
        val s = CookScheduler.schedule(listOf(bake, soup))
        assertEquals("soup", s.tasks.first().task.recipeId)
        assertEquals(60, s.tasks.first().task.minutes)
        assertTrue(s.totalMinutes < s.sequentialMinutes)
    }
}
