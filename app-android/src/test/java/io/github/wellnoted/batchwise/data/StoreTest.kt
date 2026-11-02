package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoreTest {
    private fun entry(date: String, recipeId: String = "r1") =
        PlanEntry("$date:dinner:ande+thomas", date, "dinner", MealSource.FromRecipe(recipeId), listOf(Attendee("thomas"), Attendee("ande")))

    private val bowl = Recipe(
        "r1", "Test Bowl", 2.0,
        listOf(
            RecipeIngredient("Chicken breast", quantity = 300.0, unit = MeasureUnit.G),
            RecipeIngredient("Greek yogurt", quantity = 100.0, unit = MeasureUnit.G),
        ),
    )

    @Test
    fun commitWritesRowsAndLogsInverse() {
        val s = memoryStore()
        val id = assertNotNull(s.commit("Plan dinner", listOf(Change.UpsertPlanEntry(entry("2026-10-20")))))
        assertEquals(1, s.planEntries("2026-10-19", "2026-10-25").size)
        val logged = s.recentChanges(10).single()
        assertEquals(id, logged.localId)
        assertEquals("Plan dinner", logged.summary)
        assertTrue(s.loggedChanges(id).single() is Change.UpsertPlanEntry)
        // The log is the same wire format as the server's sync push.
        val raw = s.db.appQueries.changeEntry(id).executeAsOne()
        assertTrue(raw.changes_json.contains("\"kind\":\"upsert_plan_entry\""), raw.changes_json)
        assertTrue(raw.inverse_json.contains("\"kind\":\"delete_plan_entry\""), raw.inverse_json)
        assertEquals("[\"plan:2026-10-20:dinner:ande+thomas\"]", raw.keys)
    }

    @Test
    fun undoRemovesThePlanEntryAndRefusesPastLaterEdits() {
        val s = memoryStore()
        val first = s.commit("Plan Tuesday", listOf(Change.UpsertPlanEntry(entry("2026-10-20"))))!!
        assertEquals(first, s.latestUndoable()?.localId)
        s.undo(first)
        assertTrue(s.planEntries("2026-10-19", "2026-10-25").isEmpty())
        assertFailsWith<UndoRefused> { s.undo(first) }
        assertNull(s.latestUndoable(), "an undo isn't itself offered for undo")

        // A later edit to the same record blocks undoing the earlier one.
        val a = s.commit("Plan Wednesday", listOf(Change.UpsertPlanEntry(entry("2026-10-21"))))!!
        val b = s.commit("Swap Wednesday", listOf(Change.UpsertPlanEntry(entry("2026-10-21", "r2"))))!!
        assertFailsWith<UndoRefused> { s.undo(a) }
        s.undo(b)
        assertEquals("r1", (s.planEntries("2026-10-21", "2026-10-21").single().source as MealSource.FromRecipe).recipeId)
        // Once the later edit is undone, the earlier one can be undone too.
        s.undo(a)
        assertTrue(s.planEntries("2026-10-19", "2026-10-25").isEmpty())
    }

    @Test
    fun householdEditsGoThroughChanges() {
        val s = memoryStore()
        s.commit(
            "Set up household",
            listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1200.0))),
        )
        assertEquals(listOf("thomas", "ande"), s.household()!!.people.map { it.id })
        s.undo(s.latestUndoable()!!.localId)
        assertTrue(s.household()!!.people.isEmpty())
    }

    @Test
    fun rememberMatchAppliesToEveryRecipeWithTheNameAndUndoes() {
        val s = memoryStore()
        val other = bowl.copy(id = "r2", ingredients = listOf(RecipeIngredient("greek  yogurt", quantity = 50.0, unit = MeasureUnit.G)))
        val unrelated = bowl.copy(id = "r3", ingredients = listOf(RecipeIngredient("Oats", quantity = 50.0, unit = MeasureUnit.G)))
        s.commit("Import", listOf(Change.UpsertRecipe(bowl), Change.UpsertRecipe(other), Change.UpsertRecipe(unrelated)))
        assertEquals(2, s.summaries().first { it.id == "r1" }.unmatchedCount)

        val id = s.commit("Match yogurt", listOf(Change.RememberMatch("Greek yogurt", "usda:5", "Yogurt, Greek", Role.PROTEIN)))!!
        assertEquals("usda:5", s.recipe("r1")!!.ingredients[1].foodId)
        assertEquals(Role.PROTEIN, s.recipe("r1")!!.ingredients[1].role)
        assertEquals("usda:5", s.recipe("r2")!!.ingredients[0].foodId)
        assertNull(s.recipe("r1")!!.ingredients[0].foodId, "other lines untouched")
        assertEquals(mapOf("greek yogurt" to "usda:5"), s.confirmedMatches())
        assertEquals(1, s.summaries().first { it.id == "r1" }.unmatchedCount)
        val keys = s.db.appQueries.changeEntry(id).executeAsOne().keys
        assertTrue("recipe:r1" in keys && "recipe:r2" in keys && "recipe:r3" !in keys, keys)

        s.undo(id)
        assertNull(s.recipe("r1")!!.ingredients[1].foodId)
        assertTrue(s.confirmedMatches().isEmpty())
    }

    @Test
    fun multiDayAddIsOneUndoableBatch() {
        val s = memoryStore()
        val people = listOf(Attendee("thomas"), Attendee("ande"))
        val days = listOf("2026-10-21", "2026-10-22").map { Planning.entry(it, "lunch", "r1", people) }
        Planning.saveAll(s, days, "Tray Bake")
        assertEquals(listOf("2026-10-21:lunch:ande+thomas", "2026-10-22:lunch:ande+thomas"), s.planEntries("2026-10-19", "2026-10-25").map { it.id })
        assertEquals("Plan Tray Bake for 2 days", s.recentChanges(1).single().summary)
        s.undo(s.latestUndoable()!!.localId)
        assertTrue(s.planEntries("2026-10-19", "2026-10-25").isEmpty())
    }

    @Test
    fun earlyDatabasesAreRepairedOnUpgrade() {
        // An early build's database: no avatar/favorite/eaten tables, and change_log without server_seq.
        val driver = app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver(app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.IN_MEMORY)
        io.github.wellnoted.batchwise.db.AppDatabase.Schema.create(driver)
        listOf("DROP TABLE avatar", "DROP TABLE favorite", "DROP TABLE eaten", "DROP TABLE change_log",
            "CREATE TABLE change_log (local_id INTEGER PRIMARY KEY AUTOINCREMENT, at TEXT NOT NULL, summary TEXT NOT NULL, changes_json TEXT NOT NULL, inverse_json TEXT NOT NULL, keys TEXT NOT NULL, pushed INTEGER NOT NULL DEFAULT 0, undo_of INTEGER)",
        ).forEach { driver.execute(null, it, 0) }
        AppSchema.migrate(driver, 1, AppSchema.VERSION)
        AppSchema.migrate(driver, 1, AppSchema.VERSION) // safe to run twice
        val s = Store(driver)
        assertTrue(s.avatars().isEmpty())
        val id = s.commit("Plan", listOf(Change.UpsertPlanEntry(entry("2026-10-20"))))!!
        s.markPushed(listOf(id to 7L))
        assertEquals(setOf("plan:2026-10-20:dinner:ande+thomas"), s.keysForServerSeq(7L))
    }

    @Test
    fun avatarsPickedOnThisPhoneMoveOntoTheirPeopleOnce() {
        val s = memoryStore()
        val thomas = Person("thomas", "Thomas", kcalOverride = 2200.0)
        val ande = Person("ande", "Ande", kcalOverride = 1800.0, avatar = "🦄")
        s.commit("People", listOf(Change.UpsertPerson(thomas), Change.UpsertPerson(ande), Change.UpsertPerson(Person("guest", "Guest", kcalOverride = 2000.0))))
        // An earlier build kept picks here; Ande's synced pick wins over the old local one.
        s.setAvatar("thomas", "🦖")
        s.setAvatar("ande", "🐙")
        assertEquals(mapOf("thomas" to "🦖", "ande" to "🦄"), s.avatars())

        s.migrateLocalAvatars()
        val batch = s.recentChanges(1).single()
        assertEquals("Share avatars picked on this phone", batch.summary)
        assertEquals(listOf<Change>(Change.UpsertPerson(thomas.copy(avatar = "🦖"))), s.loggedChanges(batch.localId))
        assertEquals("🦖", s.household()!!.person("thomas")!!.avatar)
        assertEquals("🦄", s.household()!!.person("ande")!!.avatar)
        assertNull(s.household()!!.person("guest")!!.avatar)

        // Once: a later pick made elsewhere isn't overwritten by the old local one.
        s.commit("Edit Thomas", listOf(Change.UpsertPerson(thomas.copy(avatar = "🐧"))))
        s.migrateLocalAvatars()
        assertEquals("Edit Thomas", s.recentChanges(1).single().summary)
        assertEquals("🐧", s.avatars()["thomas"])
    }

    @Test
    fun deviceBookkeepingIsNotLogged() {
        val s = memoryStore()
        s.setChecked("2026-10-19..2026-10-25", "usda:1", true)
        assertEquals(setOf("usda:1"), s.checkedItems("2026-10-19..2026-10-25"))
        assertTrue(s.recentChanges(10).isEmpty())
    }
}
