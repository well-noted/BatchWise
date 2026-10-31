package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.Food
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.inventory.BeanTypes
import io.github.wellnoted.batchwise.core.inventory.PrepStatus
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Prep warnings on the phone: nothing until the household turns the setting on, then a notice in Notifications with a
 * one-tap start that makes the batch (and quiets the warning), and a shopping list that skips canned beans. Invented foods and recipes.
 */
class PrepWarningsTest {
    private val monday = "2026-10-26"
    private val morning = "2026-10-26T10:00"
    private val canned = Food("food:canned", "Beans, black, mature seeds, canned", Nutrients(kcal = 130.0, proteinG = 8.0, fatG = 0.5, carbsTotalG = 23.0), defaultRole = Role.PROTEIN)

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0))))
        store.commit("Food", listOf(Change.UpsertFood(canned)))
        store.commit("Recipe", listOf(Change.UpsertRecipe(Recipe("chili", "Test bean chili", 2.0, listOf(RecipeIngredient("Black beans", canned.id, 3.0, MeasureUnit.CAN, role = Role.PROTEIN))))))
        Planning.saveAll(store, listOf(Planning.entry("2026-10-29", "dinner", "chili", listOf(Attendee("a")))), "Chili")
        return store to catalog
    }

    @Test
    fun offByDefaultMeansNoPrompts() {
        val (store, catalog) = setUp()
        assertTrue(PrepWarnings.items(store, catalog, morning).isEmpty())
        assertTrue(Inbox.notices(store, catalog, monday, morning).none { it.kind == Inbox.Kind.PREP })
    }

    @Test
    fun onItWarnsAndOneTapStartsTheBatch() {
        val (store, catalog) = setUp()
        PrepWarnings.setHomemadeBeans(store, true)
        assertTrue(PrepWarnings.homemadeBeans(store))
        val item = PrepWarnings.items(store, catalog, morning).single()
        assertEquals("2026-10-29T17:00", item.neededBy) // when the recipe starts
        assertEquals(PrepStatus.UPCOMING, item.status)
        assertTrue(item.dryGrams > 0)

        val notice = Inbox.notices(store, catalog, monday, morning).single { it.kind == Inbox.Kind.PREP }
        assertEquals(Inbox.Target.Prep(item), notice.target)
        assertTrue(notice.title.contains("Test bean chili"), notice.title)
        assertTrue(notice.body.startsWith("Start by "), notice.body)
        assertNull(notice.personId, "prep is the household's")

        // One tap: a batch in progress, with nothing counted as cooked beans yet. The warning goes.
        val start = PrepWarnings.startChange(BeanTypes.BLACK, item.dryGrams, item.soak, monday, item.releaseMinutes)
        store.commit("Start ${start.item.name}", listOf(start))
        val batch = store.inventory().single { it.process != null }
        assertEquals("Cooked black beans", batch.name)
        assertNull(batch.quantity)
        assertEquals(listOf("Pressure cook", "Pressure release", "Cool and box"), batch.process!!.stages.map { it.name })
        assertTrue(PrepWarnings.items(store, catalog, morning).isEmpty())
        assertTrue(Inbox.notices(store, catalog, monday, morning).none { it.kind == Inbox.Kind.PREP })
    }

    @Test
    fun theNoticeFollowsTheUnitsOnThePhone() {
        val (store, catalog) = setUp()
        PrepWarnings.setHomemadeBeans(store, true)
        val item = PrepWarnings.items(store, catalog, morning).single()
        val us = Inbox.prepBody(item, monday, io.github.wellnoted.batchwise.core.units.UnitSystem.US)
        val metric = Inbox.prepBody(item, monday, io.github.wellnoted.batchwise.core.units.UnitSystem.METRIC)
        assertTrue(Regex("""\d+(\.\d)? (oz|lb) dry""").containsMatchIn(us), us)
        assertTrue(Regex("""\d+(\.\d)? (g|kg) dry""").containsMatchIn(metric), metric)
    }

    @Test
    fun theShoppingListSkipsCannedBeansOnlyWhenOn() {
        val (store, catalog) = setUp()
        val off = RangeList.build(store, catalog, "2026-10-26", "2026-11-01")
        assertTrue(off.list.items.any { it.foodId == canned.id })
        assertTrue(off.list.homeCooked.isEmpty())

        PrepWarnings.setHomemadeBeans(store, true)
        val on = RangeList.build(store, catalog, "2026-10-26", "2026-11-01")
        assertTrue(on.list.items.none { it.foodId == canned.id })
        assertEquals(canned.name, on.list.homeCooked.single().name)
    }
}
