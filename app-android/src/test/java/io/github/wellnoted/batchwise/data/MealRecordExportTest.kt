package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.record.MealRecords
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Export my meals on the phone. The people and the recipe are invented. */
class MealRecordExportTest {
    private val foods = testFoods()

    @Test
    fun thePhonesPersonsEatenMealsAreWrittenAsAFile() {
        val store = memoryStore()
        val catalog = AppCatalog(store, foods)
        store.commit("People", listOf(Change.UpsertPerson(Person("jo", "Jo Test", kcalOverride = 2000.0)), Change.UpsertPerson(Person("lee", "Lee", kcalOverride = 1800.0))))
        val bowl = Recipe(
            "r1", "Test Bowl", 2.0,
            listOf(RecipeIngredient("Chicken", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN), RecipeIngredient("Rice", "usda:2", 500.0, MeasureUnit.G, role = Role.CARB)),
        )
        store.commit("Recipe", listOf(Change.UpsertRecipe(bowl)))
        val people = listOf(Attendee("jo"), Attendee("lee"))
        val entries = listOf("2026-10-19", "2026-10-20").map { Planning.entry(it, "lunch", "r1", people) }
        Planning.saveAll(store, entries, "Bowl")
        ThisPhone.set(store, "jo")
        store.setEaten(entries[0], "jo", true)
        store.commit("More chicken", listOf(Change.SetAttendeeAmounts(entries[0].id, "jo", mapOf("0" to Quantity(250.0, MeasureUnit.G)))))

        assertEquals("jo", MealRecordExport.defaultPerson(store))
        val record = MealRecordExport.build(store, catalog, "jo", "2026-10-19", "2026-10-20", today = "2026-10-21", generatedAt = "2026-10-21T08:00:00+01:00")
        val items = record.days.flatMap { it.items }
        assertEquals(listOf("2026-10-19"), items.map { it.date })
        assertEquals(250.0, items.single().ingredients[0].amount!!.value)
        assertTrue(items.single().amountsChangedByPerson)
        assertEquals(1, record.leftOut.plannedMealsNotEaten)

        val file = MealRecordExport.write(Files.createTempDirectory("bw-export").toFile().resolve("exports"), record)
        assertEquals("meals-jo-test-2026-10-19-to-2026-10-20.json", file.name)
        assertEquals(record, MealRecords.fromJson(file.readText()))
    }
}
