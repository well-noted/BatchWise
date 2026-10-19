package io.github.wellnoted.batchwise.core.importing

import io.github.wellnoted.batchwise.core.importing.web.SchemaOrgRecipeParser
import io.github.wellnoted.batchwise.core.importing.web.WebImportResult
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IngredientLineParserTest {
    private fun p(s: String) = IngredientLineParser.parse(s)

    @Test
    fun quantitiesUnitsAndPrep() {
        p("1 ½ cups (360 ml) whole milk, warmed").let {
            assertEquals(1.5, it.quantity)
            assertEquals(MeasureUnit.CUP, it.unit)
            assertEquals("whole milk", it.name)
            assertEquals("warmed, 360 ml", it.prep)
            assertEquals("1 ½ cups (360 ml) whole milk, warmed", it.sourceText)
        }
        p("1½ tbsp olive oil").let { assertEquals(1.5, it.quantity); assertEquals(MeasureUnit.TBSP, it.unit) }
        p("3 cloves garlic, minced").let {
            assertEquals(3.0, it.quantity); assertEquals(MeasureUnit.CLOVE, it.unit)
            assertEquals("garlic", it.name); assertEquals("minced", it.prep)
        }
        p("500g chicken thighs").let { assertEquals(500.0, it.quantity); assertEquals(MeasureUnit.G, it.unit); assertEquals("chicken thighs", it.name) }
        p("2-3 tbsp soy sauce").let { assertEquals(2.5, it.quantity) }
        p("1/4 tsp cayenne").let { assertEquals(0.25, it.quantity); assertEquals(MeasureUnit.TSP, it.unit) }
        p("2 fl oz lime juice").let { assertEquals(MeasureUnit.FL_OZ, it.unit); assertEquals("lime juice", it.name) }
        p("2 cups of flour (sifted)").let { assertEquals("flour", it.name); assertEquals("sifted", it.prep) }
    }

    @Test
    fun countsCansAndUnmeasured() {
        p("2 large eggs").let { assertEquals(MeasureUnit.ITEM, it.unit); assertEquals("large eggs", it.name) }
        p("1 (15 oz) can black beans, drained").let {
            assertEquals(1.0, it.quantity); assertEquals(MeasureUnit.CAN, it.unit)
            assertEquals("black beans", it.name); assertEquals("drained, 15 oz", it.prep)
        }
        p("Salt and pepper, to taste").let {
            assertNull(it.quantity); assertNull(it.unit)
            assertEquals("Salt and pepper", it.name); assertEquals("to taste", it.prep)
        }
        p("• Fresh cilantro (optional)").let { assertEquals("Fresh cilantro", it.name); assertTrue(it.optional) }
        p("1 cup sugar &amp; spice").let { assertEquals("sugar & spice", it.name) }
    }
}

/** A hand-written page shaped like a typical recipe site: JSON-LD inside a @graph, HowToSections, entities. */
private val PAGE = """
<html><head>
<script type="application/ld+json">{"@context":"https://schema.org","@type":"WebSite","name":"Example"}</script>
<script type='application/ld+json' class="yoast-schema-graph">
{"@context":"https://schema.org","@graph":[
  {"@type":"WebPage","name":"Weeknight Lentil Soup"},
  {"@type":["Recipe","NewsArticle"],
   "name":"Weeknight Lentil Soup &amp; Greens",
   "description":"<p>A test soup.</p>",
   "image":[{"@type":"ImageObject","url":"https://example.com/soup.jpg"}],
   "recipeYield":["6","6 bowls"],
   "prepTime":"PT15M","cookTime":"PT40M",
   "recipeCategory":"Dinner","keywords":"soup, vegan,  budget",
   "recipeIngredient":["1 tbsp olive oil","2 cups red lentils, rinsed","Salt, to taste"],
   "recipeInstructions":[
     {"@type":"HowToSection","name":"Soup","itemListElement":[
        {"@type":"HowToStep","text":"Dice the onion."},
        {"@type":"HowToStep","text":"Simmer the lentils in a pot for 25 minutes."}]},
     {"@type":"HowToStep","text":"Divide between containers."}],
   "nutrition":{"@type":"NutritionInformation","calories":"310 kcal","proteinContent":"18 g","fatContent":"6g","carbohydrateContent":"45 g","sodiumContent":"1,020 mg"}
  }
]}
</script></head><body>…</body></html>
"""

class SchemaOrgRecipeParserTest {
    @Test
    fun parsesGraphRecipe() {
        val result = SchemaOrgRecipeParser.parse(PAGE, "https://example.com/lentil-soup")
        assertIs<WebImportResult.Found>(result)
        val r = result.recipes.single()
        assertEquals("Weeknight Lentil Soup & Greens", r.title)
        assertEquals("A test soup.", r.intro)
        assertEquals(6.0, r.servings)
        assertEquals(55, r.prepMinutes)
        assertEquals("https://example.com/soup.jpg", r.imageRef)
        assertEquals(setOf("dinner", "soup", "vegan", "budget"), r.tags)
        assertEquals(listOf("olive oil", "red lentils", "Salt"), r.ingredients.map { it.name })
        assertEquals(3, r.steps.size)
        assertEquals(25, r.steps[1].annotation!!.minMinutes)
        assertEquals(1020.0, r.declaredNutritionPerServing!!.sodiumMg)
        assertEquals("url", r.source.kind)

        // Re-importing the same URL gives the same id.
        val again = (SchemaOrgRecipeParser.parse(PAGE, "https://example.com/lentil-soup") as WebImportResult.Found).recipes.single()
        assertEquals(r.id, again.id)
    }

    @Test
    fun plainStringInstructionsAndMissingYield() {
        val page = """<script type="application/ld+json">{"@type":"Recipe","name":"Toast","recipeIngredient":["1 slice bread"],
            "recipeInstructions":"Toast the bread.\nButter it."}</script>"""
        val r = (SchemaOrgRecipeParser.parse(page) as WebImportResult.Found).recipes.single()
        assertEquals(listOf("Toast the bread.", "Butter it."), r.steps.map { it.text })
        assertEquals(1.0, r.servings)
        assertTrue(r.servingsInferred)
        assertEquals(MeasureUnit.SLICE, r.ingredients.single().unit)
    }

    @Test
    fun noStructuredData() {
        assertEquals(WebImportResult.NoStructuredData, SchemaOrgRecipeParser.parse("<html><body>Just a blog</body></html>"))
        assertEquals(WebImportResult.NoStructuredData, SchemaOrgRecipeParser.parse("""<script type="application/ld+json">{ broken</script>"""))
    }

    @Test
    fun isoDurations() {
        assertEquals(90, SchemaOrgRecipeParser.minutes(JsonPrimitive("PT1H30M")))
        assertEquals(20, SchemaOrgRecipeParser.minutes(JsonPrimitive("P0DT0H20M")))
        assertEquals(1440, SchemaOrgRecipeParser.minutes(JsonPrimitive("P1D")))
        assertNull(SchemaOrgRecipeParser.minutes(JsonPrimitive("20 minutes")))
    }
}
