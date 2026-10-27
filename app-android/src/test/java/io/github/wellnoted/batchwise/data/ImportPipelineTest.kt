package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.importing.appexport.AppExportImporter
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.shopping.ShoppingListBuilder
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.importing.AppExportImport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val P = AppExportImporter.ID_PREFIX

/** A hand-written file in the shape of another app's export. Every recipe here is invented for the test. */
private val FIXTURE = """
[
  {
    "id": 501, "title": "Paprika Chicken Rice", "intro": "Invented for tests.", "prep_time_minutes": 30, "servings": 1,
    "is_freezable": true, "is_meal_preppable": true, "image": "images\\recipe_501.jpg",
    "nutrition_batch": {"calories": 2000.0, "protein_g": 160.0, "fat_g": 40.0, "net_carbs_g": 240.0, "total_carbs_g": 245.0, "fiber_g": 5.0},
    "ingredients": [
      {"ingredient_id": 1, "ingredient": "Chicken breast", "quantity": 700.0, "unit": "g", "prep": "diced"},
      {"ingredient_id": 2, "ingredient": "White rice, cooked", "quantity": 800.0, "unit": "g", "prep": null},
      {"ingredient_id": 3, "ingredient": "Olive oil", "quantity": 2.0, "unit": "tbsp", "prep": null},
      {"ingredient_id": 4, "ingredient": "Smoked paprika", "quantity": 2.0, "unit": "tsp", "prep": null},
      {"ingredient_id": 5, "ingredient": "Salt", "quantity": null, "unit": null, "prep": "to taste"}
    ],
    "steps": ["Brown the chicken for 8 minutes.", "Stir through the rice and paprika."]
  },
  {
    "id": 502, "title": "Paprika Chicken Rice", "servings": 1, "image": "images\\recipe_502.jpg",
    "nutrition_batch": {"calories": 1000.0, "protein_g": 80.0, "fat_g": 20.0, "net_carbs_g": 120.0, "total_carbs_g": 122.0, "fiber_g": 2.0},
    "ingredients": [
      {"ingredient_id": 6, "ingredient": "Chicken breast", "quantity": 350.0, "unit": "g", "prep": "diced"},
      {"ingredient_id": 7, "ingredient": "White rice, cooked", "quantity": 400.0, "unit": "g", "prep": null},
      {"ingredient_id": 8, "ingredient": "Olive oil", "quantity": 1.0, "unit": "tbsp", "prep": null},
      {"ingredient_id": 9, "ingredient": "Smoked paprika", "quantity": 1.0, "unit": "tsp", "prep": null},
      {"ingredient_id": 10, "ingredient": "Salt", "quantity": null, "unit": null, "prep": "to taste"}
    ],
    "steps": []
  },
  {"id": 1000000, "title": "Placeholder", "servings": 1, "ingredients": [], "steps": []},
  {
    "id": 503, "title": "Yogurt Banana Cup", "servings": 1, "image": "images\\recipe_503.jpg",
    "nutrition_batch": {"calories": 700.0, "protein_g": 50.0, "fat_g": 3.0, "net_carbs_g": 110.0, "total_carbs_g": 118.0, "fiber_g": 8.0},
    "ingredients": [
      {"ingredient_id": 11, "ingredient": "Greek yogurt", "quantity": 500.0, "unit": "g", "prep": null},
      {"ingredient_id": 12, "ingredient": "Banana", "quantity": 2.0, "unit": "items", "prep": "sliced"},
      {"ingredient_id": 13, "ingredient": "Black beans", "quantity": 1.0, "unit": "can", "prep": "drained"}
    ],
    "steps": ["Layer and chill."]
  }
]
""".trimIndent()

class ImportPipelineTest {
    private val household = Household(
        people = listOf(Person("thomas", "Thomas", kcalOverride = 2200.0), Person("ande", "Ande", kcalOverride = 1200.0)),
    )

    private fun setup(): Triple<Store, AppCatalog, Matching> {
        val store = memoryStore()
        store.commit("Set up household", household.people.map { Change.UpsertPerson(it) })
        val catalog = AppCatalog(store, testFoods())
        return Triple(store, catalog, Matching(store, catalog))
    }

    @Test
    fun importsIdempotentlyAndHidesSizeVariants() {
        val (store, _, _) = setup()
        val (summary, photos) = AppExportImport(store).run(FIXTURE.reader(), store.household())
        assertEquals(3, summary.recipes)
        assertEquals(1, summary.skippedEmpty)
        assertEquals(1020.0, summary.servingKcal, 1e-9)
        assertEquals(listOf("images/recipe_501.jpg", "images/recipe_502.jpg", "images/recipe_503.jpg"), photos.map { it.imageRef })
        assertEquals(1, summary.sizeVariants)
        assertEquals("${P}501", store.summaries().first { it.id == "${P}502" }.variantOf)
        assertTrue(store.recipe("${P}501")!!.servingsInferred)
        assertTrue("smoked paprika" in store.summaries().first { it.id == "${P}501" }.searchText)

        val logged = store.recentChanges(100).size
        val (again, _) = AppExportImport(store).run(FIXTURE.reader(), store.household())
        assertEquals(3, again.recipes)
        assertEquals(0, again.changed, "re-import writes nothing new")
        assertEquals(logged, store.recentChanges(100).size)
        assertEquals(3, store.recipeCount())
    }

    @Test
    fun reImportUpdatesCopiesSavedUnderAnEarlierId() {
        val (store, _, _) = setup()
        AppExportImport(store).run(FIXTURE.reader(), store.household())
        // As an earlier version saved them: another prefix and source kind, same export ids.
        val earlier = store.summaries().map { store.recipe(it.id)!! }.map { r ->
            r.copy(id = r.id.replace(P, "old-"), source = r.source.copy(kind = "old"))
        }
        store.commit("seed", store.summaries().map { Change.DeleteRecipe(it.id) } + earlier.map { Change.UpsertRecipe(it) })

        val (again, _) = AppExportImport(store).run(FIXTURE.reader(), store.household())
        assertEquals(0, again.changed, "the earlier copies are the same recipes")
        assertEquals(setOf("old-501", "old-502", "old-503"), store.summaries().map { it.id }.toSet())
        assertEquals("old", store.recipe("old-501")!!.source.kind)
    }

    @Test
    fun matchingThenConfirmingMakesRecipesPortionablePerPerson() {
        val (store, catalog, matching) = setup()
        AppExportImport(store).run(FIXTURE.reader(), store.household())
        val pass = matching.runFullPass()
        // Chicken, rice, oil and banana are unambiguous. Plain "Greek yogurt" could be either fat level.
        assertTrue(pass.automatic >= 4, pass.toString())
        val queue = store.reviewQueue().map { it.name }
        assertTrue("greek yogurt" in queue, queue.toString())
        assertTrue(store.unitProblems().any { it.name == "Black beans" && it.unit == "can" }, store.unitProblems().toString())
        assertTrue(store.confirmedMatches().isEmpty(), "automatic picks aren't saved as confirmations")
        assertTrue(matching.isPortionable(store.recipe("${P}501")!!))

        // Re-importing after matching keeps the matches.
        val (again, _) = AppExportImport(store).run(FIXTURE.reader(), store.household())
        assertEquals(0, again.changed)
        assertEquals("usda:1", store.recipe("${P}501")!!.ingredients[0].foodId)

        matching.confirm("Greek yogurt", "usda:5")
        assertEquals("usda:5", store.recipe("${P}503")!!.ingredients[0].foodId)
        assertTrue("greek yogurt" !in store.reviewQueue().map { it.name })

        val calc = PlanCalculator(store.household()!!, store::recipe, catalog)
        val problems = mutableListOf<PlanProblem>()
        val entry = PlanEntry(
            "2026-10-20:dinner:ande+thomas", "2026-10-20", "dinner", MealSource.FromRecipe("${P}501"),
            listOf(Attendee("thomas"), Attendee("ande")),
        )
        val ep = calc.portions(entry, problems)!!
        assertTrue(problems.isEmpty(), problems.toString())
        val kcal = ep.portions.associate { it.attendee.personId to it.solution.nutrients.kcal }
        assertEquals(660.0, kcal.getValue("thomas"), 660 * 0.05)
        assertEquals(360.0, kcal.getValue("ande"), 360 * 0.05)

        val planId = store.commit("Plan dinner", listOf(Change.UpsertPlanEntry(entry)))!!
        val demands = calc.demands(store.planEntries("2026-10-19", "2026-10-25"), problems)
        val list = ShoppingListBuilder(catalog).build(demands, store.household()!!.routing, products = store.household()!!.products)
        assertEquals("Meat", list.items.first { it.foodId == "usda:1" }.section)
        assertTrue(list.items.any { it.pantryCheck && it.name == "Salt" }, list.items.toString())

        // A wrong automatic match can be fixed everywhere: "Banana" re-pointed to rice in every recipe line.
        assertEquals("usda:7", store.recipe("${P}503")!!.ingredients[1].foodId)
        assertEquals(1, matching.rematch("Banana", "usda:2"))
        assertEquals("usda:2", store.recipe("${P}503")!!.ingredients[1].foodId)
        assertEquals("usda:2", store.confirmedMatches()["banana"])
        assertTrue(matching.matchedNames().any { it.name == "banana" && it.foodId == "usda:2" })

        // Undo takes it off the week, and so off the list.
        store.undo(planId)
        assertTrue(calc.demands(store.planEntries("2026-10-19", "2026-10-25")).isEmpty())
    }
}
