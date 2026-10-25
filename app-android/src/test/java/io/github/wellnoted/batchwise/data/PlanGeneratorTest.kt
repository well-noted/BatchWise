package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.DietRule
import io.github.wellnoted.batchwise.core.food.Restriction
import io.github.wellnoted.batchwise.core.food.Severity
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Recipes invented for the test. testFoods: usda:1 chicken, usda:2 rice, usda:5 greek yogurt (dairy), usda:7 banana. */
class PlanGeneratorTest {
    private fun main(id: String, title: String, vararg ing: RecipeIngredient) = Recipe(id, title, 2.0, ing.toList(), tags = setOf("meal:main"), prepMinutes = 20)

    private fun setup(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit(
            "People",
            listOf(
                Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)),
                Change.UpsertPerson(Person("b", "B", kcalOverride = 1200.0, restrictions = listOf(Restriction(DietRule.ALLERGEN_MILK, Severity.ALLERGY)))),
            ),
        )
        val chicken = RecipeIngredient("Chicken breast", "usda:1", 300.0, MeasureUnit.G, role = Role.PROTEIN)
        val rice = RecipeIngredient("White rice, cooked", "usda:2", 300.0, MeasureUnit.G, role = Role.CARB)
        val yogurt = RecipeIngredient("Greek yogurt", "usda:5", 200.0, MeasureUnit.G, role = Role.FAT)
        store.commit(
            "Recipes",
            listOf(
                main("m1", "Chicken rice", chicken, rice),
                main("m2", "Chicken rice bowl two", chicken, rice),
                main("m3", "Creamy chicken", chicken, yogurt), // milk: B can't eat it
                main("m4", "Mushroom rice", rice, RecipeIngredient("Mushroom", null, 100.0, MeasureUnit.G)),
                Recipe("b1", "Banana oats", 1.0, listOf(RecipeIngredient("Banana", "usda:7", 120.0, MeasureUnit.G)), tags = setOf("meal:breakfast")),
            ).map { Change.UpsertRecipe(it) },
        )
        return store to catalog
    }

    @Test
    fun fillsDaysInBatchesAndRespectsAllergiesAndDislikes() {
        val (store, catalog) = setup()
        PlanGenerator.setDislikes(store, listOf("Mushroom"))
        val days = (26..31).map { "2026-10-$it" }
        val plan = PlanGenerator.generate(
            store, catalog,
            PlanRequest(days, listOf("lunch", "dinner"), mapOf("a" to listOf("lunch", "dinner"), "b" to listOf("dinner")), portionsPerCook = 3),
        )
        // Six days in batches of three: two recipes per occasion.
        assertEquals(4, plan.chunks.size, plan.notes.toString())
        assertTrue(plan.chunks.all { it.days.size == 3 })
        val dinner = plan.chunks.filter { it.occasionId == "dinner" }
        assertTrue(dinner.none { it.recipeId == "m3" }, "B is allergic to milk")
        assertTrue(plan.chunks.none { it.recipeId == "m4" }, "mushroom is disliked")
        assertEquals(listOf("a", "b"), dinner.first().people)
        assertEquals(listOf("a"), plan.chunks.first { it.occasionId == "lunch" }.people)
        // Only two recipes suit both eaters, so dinner repeats one, but never lunch's recipe on the same days.
        plan.chunks.filter { it.occasionId == "lunch" }.forEach { l -> assertTrue(dinner.none { d -> d.days == l.days && d.recipeId == l.recipeId }) }
        assertTrue(plan.notes.any { "repeat" in it }, plan.notes.toString())
        // Breakfast recipes stay out of lunch and dinner.
        assertTrue(plan.chunks.none { it.recipeId == "b1" })

        val undo = PlanGenerator.save(store, plan)!!
        assertEquals(6 * 2, store.planEntries(days.first(), days.last()).size)
        store.undo(undo)
        assertTrue(store.planEntries(days.first(), days.last()).isEmpty())
    }

    @Test
    fun keepsWhatsAlreadyPlannedAndPrefersFavourites() {
        val (store, catalog) = setup()
        store.setFavorite("m2", true)
        store.commit("Plan", listOf(Change.UpsertPlanEntry(Planning.entry("2026-10-26", "lunch", "m1", listOf(Attendee("a"))))))
        val plan = PlanGenerator.generate(store, catalog, PlanRequest(listOf("2026-10-26", "2026-10-27"), listOf("lunch"), mapOf("a" to listOf("lunch")), portionsPerCook = 1))
        assertEquals(listOf(listOf("2026-10-27")), plan.chunks.map { it.days })
        assertEquals("m2", plan.chunks.single().recipeId, "the favourite comes first")
        assertTrue(plan.notes.any { "Kept 1" in it })
        assertTrue(plan.chunks.single().alternatives.isNotEmpty(), "swaps are offered")
    }
}
