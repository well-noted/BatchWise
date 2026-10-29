package io.github.wellnoted.batchwise.core.importing

import io.github.wellnoted.batchwise.core.importing.appexport.DietVariantGrouper
import io.github.wellnoted.batchwise.core.importing.appexport.AppExportImporter
import io.github.wellnoted.batchwise.core.importing.appexport.AppExportOptions
import io.github.wellnoted.batchwise.core.importing.appexport.VariantKind
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeSource
import io.github.wellnoted.batchwise.core.steps.Equipment
import io.github.wellnoted.batchwise.core.steps.Phase
import io.github.wellnoted.batchwise.core.steps.StepAnnotator
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val P = AppExportImporter.ID_PREFIX

class JsonObjectScannerTest {
    private val doc = """[ {"a": "x}{\"y", "b": [1, {"c": 2}]}, {"d": "]"} ,{"e":3} ]"""

    @Test
    fun yieldsObjectsAcrossAnyChunking() {
        for (size in listOf(1, 2, 3, 7, doc.length)) {
            val s = JsonObjectScanner()
            val out = doc.chunked(size).flatMap { s.feed(it) }
            assertEquals(listOf("""{"a": "x}{\"y", "b": [1, {"c": 2}]}""", """{"d": "]"}""", """{"e":3}"""), out, "chunk $size")
            assertFalse(s.finish().truncated)
        }
    }

    @Test
    fun toleratesTruncation() {
        val s = JsonObjectScanner()
        val out = s.feed(doc.substring(0, doc.indexOf("{\"e\"") + 4))
        assertEquals(2, out.size)
        val t = s.finish()
        assertTrue(t.truncated)
        assertTrue(t.partialObjectChars > 0)
    }

    @Test
    fun rejectsNonArrays() {
        assertFailsWith<IllegalArgumentException> { JsonObjectScanner().feed("""{"a":1}""") }
    }
}

/** A hand-written file in the shape of another app's export. The recipes are invented. */
private val EXPORT_FIXTURE = """
[
  {
    "id": 10, "title": "Test Yogurt Bowl", "intro": "Invented.", "prep_time_minutes": 5, "servings": 1,
    "is_freezable": false, "is_meal_preppable": true, "image": "images\\recipe_10.jpg",
    "nutrition_batch": {"calories": 1980.0, "protein_g": 150.0, "fat_g": 60.0, "net_carbs_g": 190.0, "total_carbs_g": 210.0, "fiber_g": 20.0, "sodium_mg": 300.0, "sugar_g": 80.0},
    "nutrition_per_serving": {"calories": 1980.0, "protein_g": 150.0, "fat_g": 60.0, "net_carbs_g": 190.0, "total_carbs_g": 210.0, "fiber_g": 20.0, "sodium_mg": 300.0, "sugar_g": 80.0},
    "macro_variants": [
      {"variant_id": 1, "variant_name": "p40-c30-f30", "target_ratio": {"protein_pct": 40, "carbs_pct": 30, "fat_pct": 30}, "nutrition": {"calories": 1980}}
    ],
    "ingredients": [
      {"ingredient_id": 1, "ingredient": "Greek yogurt, nonfat", "quantity": 600.0, "unit": "g", "prep": null},
      {"ingredient_id": 2, "ingredient": "Banana", "quantity": 3.0, "unit": "items", "prep": "sliced"},
      {"ingredient_id": 3, "ingredient": "Cinnamon", "quantity": null, "unit": null, "prep": "to taste"}
    ],
    "steps": ["Slice the banana.", "Divide between 3 containers and refrigerate."]
  },
  {
    "id": 11, "title": "Test Yogurt Bowl", "servings": 1, "image": "images/recipe_11.png",
    "nutrition_batch": {"calories": 2100.0, "protein_g": 120.0, "fat_g": 70.0, "total_carbs_g": 200.0, "fiber_g": 18.0},
    "macro_variants": [],
    "ingredients": [
      {"ingredient_id": 4, "ingredient": "Coconut yogurt, dairy-free", "quantity": 540.0, "unit": "g", "prep": null},
      {"ingredient_id": 5, "ingredient": "Banana", "quantity": 3.0, "unit": "items", "prep": "sliced"},
      {"ingredient_id": 6, "ingredient": "Cinnamon", "quantity": null, "unit": null, "prep": "to taste"}
    ],
    "steps": []
  },
  {"id": 1000000, "title": "Placeholder", "servings": 1, "image": null,
   "nutrition_batch": {"calories": 100, "protein_g": 10, "fat_g": 10, "total_carbs_g": 10, "fiber_g": 10},
   "ingredients": [], "steps": []},
  {
    "id": 13, "title": "Test Yogurt Bowl", "servings": 1,
    "nutrition_batch": {"calories": 1320.0, "protein_g": 100.0, "fat_g": 40.0, "total_carbs_g": 140.0, "fiber_g": 14.0},
    "ingredients": [
      {"ingredient_id": 7, "ingredient": "Greek yogurt, nonfat", "quantity": 400.0, "unit": "g", "prep": null},
      {"ingredient_id": 8, "ingredient": "Banana", "quantity": 2.0, "unit": "items", "prep": "sliced"},
      {"ingredient_id": 9, "ingredient": "Cinnamon", "quantity": null, "unit": null, "prep": "to taste"}
    ],
    "steps": []
  },
  {
    "id": 12, "title": "Cut Off Recipe", "servings": 1, "ingredients": [{"ingredient": "Oats", "quan
""".trimIndent()

class AppExportImporterTest {
    @Test
    fun importsStreamingAndReportsTruncation() {
        val importer = AppExportImporter()
        val recipes = EXPORT_FIXTURE.chunked(64).flatMap { importer.feed(it) }
        val report = importer.finish()

        assertEquals(3, recipes.size)
        assertTrue(report.truncated)
        assertEquals(1, report.skippedEmpty)
        // Net-carb Atwater for recipe 11 is 120×4 + 182×4 + 70×9 = 1838, 12% under its declared 2100.
        assertEquals(listOf("${P}11"), report.atwaterOutliers)
        assertEquals(listOf("p40-c30-f30"), report.macroPresets.map { it.id })

        val r = recipes[0]
        assertEquals("${P}10", r.id)
        assertEquals(3.0, r.servings) // 1980 ÷ 660 = 3
        assertEquals(2.0, recipes[2].servings) // 1320 ÷ 660

        // With the household's combined dinner (Thomas 660 + Ande 360 = 1020), 1320 kcal reads as 1.5 servings.
        val household = AppExportImporter(AppExportOptions(servingKcal = 1020.0)).feed(EXPORT_FIXTURE)
        assertEquals(1.5, household.first { it.id == "${P}13" }.servings)
        assertTrue(r.servingsInferred)
        assertEquals(660.0, r.declaredNutritionPerServing!!.kcal, 1e-9)
        assertEquals("images/recipe_10.jpg", r.imageRef)
        assertEquals(MeasureUnit.ITEM, r.ingredients[1].unit)
        assertNull(r.ingredients[2].quantity)
        assertEquals("to taste", r.ingredients[2].prep)
        assertEquals(Phase.PACK, r.steps[1].annotation!!.phase)
    }

    @Test
    fun findsCopiesSavedUnderAnEarlierId() {
        val fresh = AppExportImporter().feed(EXPORT_FIXTURE)
        val saved = fresh.map { it.copy(id = it.id.replace(P, "old-"), source = it.source.copy(kind = "old")) } +
            Recipe("web-10", "A web page's recipe", 1.0, emptyList(), source = RecipeSource("url", url = "https://recipes.example/10")) +
            Recipe("soup-11", "Someone's own soup", 1.0, emptyList(), source = RecipeSource("manual"))
        val byId = saved.associateBy { it.id }
        val earlier = AppExportImporter.earlierCopies(byId.keys, byId::get)
        assertEquals(mapOf("10" to "old-10", "11" to "old-11", "13" to "old-13"), earlier.mapValues { it.value.id })

        val again = AppExportImporter.underEarlierId(fresh[0], earlier)
        assertEquals("old-10", again.id)
        assertEquals("old", again.source.kind)
        assertEquals(fresh[0].title, again.title)
        assertEquals("${P}99", AppExportImporter.underEarlierId(fresh[0].copy(id = "${P}99", source = fresh[0].source.copy(externalId = "99")), earlier).id)
    }

    @Test
    fun groupsDietVariantsAndMinesSwaps() {
        val importer = AppExportImporter()
        val recipes = importer.feed(EXPORT_FIXTURE)
        val groups = DietVariantGrouper.group(recipes)
        assertEquals(1, groups.size)
        assertEquals("${P}10", groups.single().canonical.id)
        assertEquals(mapOf("${P}11" to VariantKind.DIET, "${P}13" to VariantKind.SIZE), groups.single().kinds)

        val swap = DietVariantGrouper.mineSubstitutions(groups).single()
        assertEquals("Greek yogurt, nonfat", swap.from)
        assertEquals("Coconut yogurt, dairy-free", swap.to)
        // Per serving: 540 g / 3 servings vs 600 g / 3 servings.
        assertEquals(0.9, swap.ratios.single(), 1e-9)
    }
}

class StepAnnotatorTest {
    @Test
    fun microwaveWithAlternative() {
        val a = StepAnnotator.annotate("Microwave the potatoes for 8-10 minutes until soft. Alternatively, roast in the oven at 400°F for 40 minutes.")
        assertEquals(8, a.minMinutes)
        assertEquals(10, a.maxMinutes)
        assertEquals(setOf(Equipment.MICROWAVE), a.equipment)
        assertTrue(a.passive)
        assertNull(a.tempF)
        assertNotNull(a.alternative)
    }

    @Test
    fun ovenInCelsiusAndHours() {
        val a = StepAnnotator.annotate("Bake at 200°C for 1 hour.")
        assertEquals(60, a.minMinutes)
        assertEquals(392, a.tempF)
        assertTrue(Equipment.OVEN in a.equipment)
        assertTrue(a.passive)
    }

    @Test
    fun phases() {
        assertEquals(Phase.PREP, StepAnnotator.annotate("Dice the onion and mince the garlic.").phase)
        val sear = StepAnnotator.annotate("Sear the steak in a hot pan for 3-4 minutes per side.")
        assertEquals(Phase.COOK, sear.phase)
        assertFalse(sear.passive)
        assertEquals(Phase.PACK, StepAnnotator.annotate("Divide between 4 containers and refrigerate.").phase)
        assertEquals(Phase.SERVE, StepAnnotator.annotate("When it's time to eat, reheat for 2 minutes.").phase)
        // "Preheat" contains "reheat" but is a cooking step, not a serve-time one.
        assertEquals(Phase.COOK, StepAnnotator.annotate("Preheat air fryer to 375°F / 190°C.").phase)
        assertFalse(Equipment.MICROWAVE in StepAnnotator.annotate("Mix the sauce in a microwave-safe bowl.").equipment)
    }

    @Test
    fun overnight() {
        val a = StepAnnotator.annotate("Soak the oats overnight in the fridge.")
        assertEquals(480, a.minMinutes)
        assertTrue(a.passive)
    }
}
