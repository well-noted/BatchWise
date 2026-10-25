package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.bridgeProblem
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.ui.Measures
import io.github.wellnoted.batchwise.ui.WeightUnits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UnitsAndErrorsTest {
    @Test
    fun bridgeErrorsSayWhatToDo() {
        val claude = bridgeProblem("claude-code", "HTTP 502 from /assistant/turn: {\n    \"error\": \"Claude Code didn't finish the turn: Failed to authenticate: OAuth session expired and could not be refreshed\"\n}")
        assertTrue(claude.startsWith("Claude Code on your computer is signed out"), claude)
        assertTrue("/login" in claude)
        val codex = bridgeProblem("codex", "HTTP 502 from /assistant/turn: {\n    \"error\": \"Codex exited early: no output\"\n}")
        assertTrue("npm install -g @openai/codex@latest" in codex, codex)
        assertEquals("Codex on your computer couldn't answer: something else", bridgeProblem("codex", """HTTP 502: {"error": "something else"}"""))
    }

    @Test
    fun shoppingAmountsFollowTheChosenSystem() {
        assertEquals("1.1 lb", Measures.amount(Quantity(500.0, MeasureUnit.G), WeightUnits.OUNCES))
        assertEquals("1 kg", Measures.amount(Quantity(1000.0, MeasureUnit.G), WeightUnits.GRAMS))
        assertEquals("454 g", Measures.amount(Quantity(1.0, MeasureUnit.LB), WeightUnits.GRAMS))
        assertTrue(Measures.amount(Quantity(1.0, MeasureUnit.L), WeightUnits.OUNCES).endsWith("fl oz"))
        assertEquals("237 ml", Measures.amount(Quantity(1.0, MeasureUnit.CUP), WeightUnits.GRAMS))
        assertEquals(Measures.amount(Quantity(2.0, MeasureUnit.TBSP), WeightUnits.GRAMS), Measures.amount(Quantity(2.0, MeasureUnit.TBSP), WeightUnits.OUNCES), "spoons stay spoons")

        val store = memoryStore()
        WeightUnits.set(store, WeightUnits.OUNCES)
        assertEquals(WeightUnits.OUNCES, WeightUnits.of(store))
    }
}
