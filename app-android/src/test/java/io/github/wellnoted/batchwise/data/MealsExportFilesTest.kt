package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.agent.AgentTools
import io.github.wellnoted.batchwise.core.export.ExportSheet
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.state.TripChanges
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.UnitSystem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The phone's spreadsheet export: the household's meals without the traveller, a trip's own, the files and the assistant tool. */
class MealsExportFilesTest {
    private val day = "2026-11-10"

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1800.0))))
        store.commit("Recipe", listOf(Change.UpsertRecipe(Recipe("bowl", "Quillon bowl", 2.0, listOf(RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN))))))
        Planning.saveAll(store, listOf(Planning.entry(day, "dinner", "bowl", listOf(Attendee("a"), Attendee("b")))), "Bowl")
        store.commit("Travel", TripChanges.start(store.household()!!, "a"))
        val trip = store.household()!!.person("a")!!.tripId!!
        store.commit("Guest", TripChanges.addGuest(store.household()!!, trip, io.github.wellnoted.batchwise.core.household.Trips.genericGuest(store.household()!!, trip)))
        Planning.saveAll(store, listOf(Planning.entry(day, "lunch", "bowl", listOf(Attendee("a"), Attendee("guest-a")))), "Bowl")
        return store to catalog
    }

    @Test
    fun theHouseholdAndTheTripEachExportTheirOwnMealsAsThreeFiles() {
        val (store, catalog) = setUp()
        val trip = PlanScope.of(store.household()!!.person("a")!!.tripId)
        val home = MealsExportFiles.build(store, catalog, day, day, PlanScope.Home, UnitSystem.METRIC)
        assertTrue(",B," in home.meals && ",A," !in home.meals && "Guest A" !in home.meals, home.meals)
        val away = MealsExportFiles.build(store, catalog, day, day, trip, UnitSystem.US)
        assertTrue(",A," in away.meals && "Guest A" in away.meals && ",B," !in away.meals, away.meals)
        assertTrue(",oz," in away.ingredients, "US amounts are ounces")

        val dir = createTempDirectory("bw-export").toFile()
        val files = MealsExportFiles.write(dir, away)
        assertEquals(3, files.size)
        assertEquals(ExportSheet.entries.map { away.fileName(it) }, files.map { it.name })
        assertTrue(files.all { it.readText(Charsets.UTF_8).startsWith("﻿") && it.readBytes().size > 20 })
        dir.deleteRecursively()
    }

    @Test
    fun theAssistantToolGivesTheSameTablesAndFollowsThePhonesPerson() {
        val (store, catalog) = setUp()
        val tools = AgentTools(store, catalog, Matching(store, catalog))
        ThisPhone.set(store, "a")
        val mine = tools.execute("export_meals_csv", Json.parseToJsonElement("""{"from":"$day","sheet":"meals"}""").jsonObject)
        assertFalse(mine.isError, mine.result.toString())
        val csv = mine.result.jsonObject["files"]!!.jsonArray.single().jsonObject["csv"]!!.jsonPrimitive.content
        assertTrue("Guest A" in csv && ",B," !in csv, "left out, it's the trip of the person using this phone: $csv")
        val home = tools.execute("export_meals_csv", Json.parseToJsonElement("""{"from":"$day","trip":"home","units":"metric"}""").jsonObject)
        assertEquals(3, home.result.jsonObject["files"]!!.jsonArray.size)
        assertFalse("Guest A" in home.result.toString())
        assertTrue(tools.execute("export_meals_csv", Json.parseToJsonElement("""{"from":"$day","sheet":"cake"}""").jsonObject).isError)
    }

    @Test
    fun theWorkbookIsOneXlsxFileForTheTripWithItsSheets() {
        val (store, catalog) = setUp()
        val trip = PlanScope.of(store.household()!!.person("a")!!.tripId)
        val export = MealsExportFiles.build(store, catalog, day, day, trip, UnitSystem.US)
        val dir = createTempDirectory("bw-xlsx").toFile()
        val file = MealsExportFiles.writeWorkbook(dir, export, exportedOn = "2026-11-08 10:30")
        assertEquals(export.workbookName(), file.name)
        assertTrue(file.name.endsWith(".xlsx") && "trip" in file.name, file.name)
        val parts = linkedMapOf<String, String>()
        java.util.zip.ZipInputStream(file.inputStream()).use { z -> while (true) { val e = z.nextEntry ?: break; parts[e.name] = z.readBytes().decodeToString() } }
        assertTrue(parts.getValue("xl/workbook.xml").let { "Meals" in it && "Ingredients" in it && "Per person" in it && "Totals" in it && "Info" in it })
        assertTrue("Guest A" in parts.getValue("xl/sharedStrings.xml") && "2026-11-08 10:30" in parts.getValue("xl/sharedStrings.xml"))
        dir.deleteRecursively()
    }

    @Test
    fun theDayPickerRefusesABackwardsRangeAndMoreThanAYear() {
        val d = java.time.LocalDate.parse("2026-11-02")
        assertEquals(null, io.github.wellnoted.batchwise.ui.daysProblem(d, d.plusDays(6)))
        assertEquals(null, io.github.wellnoted.batchwise.ui.daysProblem(d, d.plusDays(365)))
        assertEquals("That's more than a year. Pick 366 days or fewer.", io.github.wellnoted.batchwise.ui.daysProblem(d, d.plusDays(366)))
        assertEquals("The last day is before the first.", io.github.wellnoted.batchwise.ui.daysProblem(d, d.minusDays(1)))
    }
}
