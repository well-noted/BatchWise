package io.github.wellnoted.batchwise.core.interchange

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.macros.MacroProfile
import io.github.wellnoted.batchwise.core.macros.MacroSplit
import io.github.wellnoted.batchwise.core.planning.DayTemplate
import io.github.wellnoted.batchwise.core.recipe.Step
import io.github.wellnoted.batchwise.core.recipe.Substitution
import io.github.wellnoted.batchwise.core.steps.StepAnnotator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BatchWiseJsonTest {
    @Test
    fun roundTripsALibrary() {
        val recipe = Fixtures.bowl.copy(steps = listOf(Step("Bake at 400°F for 20 minutes.", StepAnnotator.annotate("Bake at 400°F for 20 minutes."))))
        val doc = BatchWiseDocument(
            generator = "test",
            foods = listOf(Fixtures.chicken, Fixtures.egg, Fixtures.oil),
            recipes = listOf(recipe, recipe.fork("bowl-lc", "Lower-carb bowl")),
            substitutions = listOf(Substitution("s1", "greek_yogurt", "coconut_yogurt", 0.9, satisfies = setOf("dairy_free"))),
            macroProfiles = listOf(MacroProfile.HIGH_PROTEIN, MacroProfile("g", "Grams", MacroSplit.Grams(180.0, 200.0, 70.0))),
            dayTemplates = listOf(DayTemplate.SIXTEEN_EIGHT),
        )
        val text = BatchWiseJson.encode(doc)
        assertTrue(text.contains("\"format\": \"batchwise\""))
        assertTrue(text.contains("\"kind\": \"grams\""))
        assertEquals(doc, BatchWiseJson.decode(text))
        assertEquals("bowl", BatchWiseJson.decode(text).recipes[1].parentId)
    }

    @Test
    fun toleratesUnknownFieldsAndRejectsNewerVersions() {
        val minimal = """{"format":"batchwise","version":1,"futureField":true,"recipes":[
            {"id":"r","title":"Plain","servings":2,"ingredients":[{"name":"Water","shinyNewThing":1}]}]}"""
        assertEquals("Water", BatchWiseJson.decode(minimal).recipes.single().ingredients.single().name)

        assertFailsWith<UnsupportedDocumentException> { BatchWiseJson.decode("""{"format":"batchwise","version":99}""") }
        assertFailsWith<UnsupportedDocumentException> { BatchWiseJson.decode("""{"format":"paprika","version":1}""") }
        assertFailsWith<UnsupportedDocumentException> { BatchWiseJson.decode("[1,2]") }
    }
}
