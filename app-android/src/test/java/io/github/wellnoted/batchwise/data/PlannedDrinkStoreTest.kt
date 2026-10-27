package io.github.wellnoted.batchwise.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlannedDrink
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.DrinkPairing
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.db.AppDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Drinks on the plan, and how many each person had, kept on the phone like any other synced record. */
class PlannedDrinkStoreTest {
    private val day = "2026-10-21"
    private val lemonade = PlannedDrink(
        PlannedDrink.idFor(day, "dinner", "Ginger lemonade"), day, "dinner",
        DrinkPairing("Ginger lemonade", servingMl = 250.0, kcal = 90.0), listOf("pip", "rowan"),
    )

    private fun storeWithPeople() = memoryStore().apply {
        commit("People", listOf(Change.UpsertPerson(Person("pip", "Pip", kcalOverride = 2000.0)), Change.UpsertPerson(Person("rowan", "Rowan", kcalOverride = 2400.0))))
    }

    @Test
    fun pulledDrinkIsStoredAndReadBack() {
        val s = storeWithPeople()
        val keys = s.applyRemote(listOf(Change.UpsertPlannedDrink(lemonade)))
        assertEquals(setOf("drink:${lemonade.id}"), keys)
        assertEquals(listOf(lemonade), s.plannedDrinks("2026-10-19", "2026-10-25"))
        assertTrue(s.plannedDrinks("2026-10-22", "2026-10-25").isEmpty())

        // A later edit from another phone replaces it, and a count isn't touched.
        s.applyRemote(listOf(Change.SetDrinkCount(lemonade.id, "pip", 1.0)))
        val renamed = lemonade.copy(drink = lemonade.drink.copy(note = "with lots of ice"))
        s.applyRemote(listOf(Change.UpsertPlannedDrink(renamed)))
        assertEquals(listOf(renamed), s.plannedDrinks(day, day))
        assertEquals(1.0, s.drinkCounts(day, day).single().count)
    }

    @Test
    fun setDrinkCountChangesTheCount() {
        val s = storeWithPeople()
        s.applyRemote(listOf(Change.UpsertPlannedDrink(lemonade), Change.SetDrinkCount(lemonade.id, "pip", 1.0)))
        s.applyRemote(listOf(Change.SetDrinkCount(lemonade.id, "pip", 2.0), Change.SetDrinkCount(lemonade.id, "rowan", 1.5)))
        assertEquals(mapOf("pip" to 2.0, "rowan" to 1.5), s.drinkCounts(day, day).associate { it.personId to it.count })
        s.applyRemote(listOf(Change.SetDrinkCount(lemonade.id, "rowan", 0.0)))
        assertEquals(mapOf("pip" to 2.0), s.drinkCounts(day, day).associate { it.personId to it.count })
    }

    @Test
    fun deletePlannedDrinkRemovesItAndItsCounts() {
        val s = storeWithPeople()
        s.applyRemote(listOf(Change.UpsertPlannedDrink(lemonade), Change.SetDrinkCount(lemonade.id, "pip", 1.0), Change.SetDrinkCount(lemonade.id, "rowan", 2.0)))
        s.applyRemote(listOf(Change.DeletePlannedDrink(lemonade.id)))
        assertTrue(s.plannedDrinks(day, day).isEmpty())
        assertTrue(s.drinkCounts(day, day).isEmpty())
        assertEquals(0L, s.db.appQueries.drinkCountsFor(lemonade.id).executeAsList().size.toLong())
    }

    @Test
    fun undoBringsBackCountsAndDeletedDrinks() {
        val s = storeWithPeople()
        s.applyRemote(listOf(Change.UpsertPlannedDrink(lemonade)))
        val first = s.setDrinkCount(lemonade, "pip", 1.0)!!
        val second = s.setDrinkCount(lemonade, "pip", 2.0)!!
        assertEquals("Pip had 2 Ginger lemonade", s.recentChanges(1).single().summary)
        s.undo(second)
        assertEquals(1.0, s.drinkCounts(day, day).single().count)
        s.undo(first)
        assertTrue(s.drinkCounts(day, day).isEmpty())

        s.setDrinkCount(lemonade, "rowan", 1.0)
        val removed = s.commit("Remove the lemonade", listOf(Change.DeletePlannedDrink(lemonade.id)))!!
        assertTrue(s.plannedDrinks(day, day).isEmpty())
        s.undo(removed)
        assertEquals(listOf(lemonade), s.plannedDrinks(day, day))
        assertEquals(listOf("rowan" to 1.0), s.drinkCounts(day, day).map { it.personId to it.count })

        // Adding a drink and undoing it takes it off again.
        val other = lemonade.copy(id = PlannedDrink.idFor(day, "lunch", "Iced tea"), occasionId = "lunch", drink = DrinkPairing("Iced tea"))
        val added = s.commit("Add iced tea", listOf(Change.UpsertPlannedDrink(other)))!!
        s.undo(added)
        assertEquals(listOf(lemonade), s.plannedDrinks(day, day))
    }

    @Test
    fun replacingWithAServerSnapshotKeepsItsDrinks() {
        val s = storeWithPeople()
        s.applyRemote(listOf(Change.UpsertPlannedDrink(lemonade), Change.SetDrinkCount(lemonade.id, "pip", 1.0)))
        val fresh = memoryStore()
        val snapshot = io.github.wellnoted.batchwise.core.state.Snapshot(
            data = io.github.wellnoted.batchwise.core.state.HouseholdData(
                household = s.household()!!, drinks = s.plannedDrinks(day, day), drinkCounts = s.drinkCounts(day, day),
            ),
        )
        fresh.replaceWith(snapshot)
        assertEquals(listOf(lemonade), fresh.plannedDrinks(day, day))
        assertEquals(1.0, fresh.drinkCounts(day, day).single().count)
    }

    @Test
    fun version4DatabaseUpgradesWithoutLosingData() {
        // A phone on schema 4: no drink tables yet, and a planned dinner that must survive.
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        AppDatabase.Schema.create(driver)
        listOf("DROP TABLE planned_drink", "DROP TABLE drink_count").forEach { driver.execute(null, it, 0) }
        val dinner = PlanEntry("$day:dinner:pip", day, "dinner", MealSource.FromRecipe("r1"), listOf(Attendee("pip")))
        Store(driver).commit("Plan dinner", listOf(Change.UpsertPlanEntry(dinner)))

        AppSchema.migrate(driver, 4, AppSchema.VERSION)
        AppSchema.migrate(driver, 4, AppSchema.VERSION) // safe to run twice
        assertEquals(5L, AppSchema.VERSION)
        val s = Store(driver)
        assertEquals(listOf(dinner), s.planEntries(day, day))
        assertEquals(1, s.recentChanges(10).size)
        s.commit("People", listOf(Change.UpsertPerson(Person("pip", "Pip", kcalOverride = 2000.0))))
        s.applyRemote(listOf(Change.UpsertPlannedDrink(lemonade.copy(people = listOf("pip"))), Change.SetDrinkCount(lemonade.id, "pip", 1.0)))
        assertEquals(1, s.plannedDrinks(day, day).size)
        assertEquals(1.0, s.drinkCounts(day, day).single().count)
    }
}
