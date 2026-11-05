package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.inventory.ProcessTemplates
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.recipe.Role
import io.github.wellnoted.batchwise.core.state.Change
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The notifications panel: addressed is household-wide (the notice goes when
 * the thing is done), read is per phone, and a container's thaw is its owner's.
 * Recipes invented for the test.
 */
class InboxTest {
    private val monday = "2026-10-26"
    private val tuesday = "2026-10-27"
    private val morning = "2026-10-26T10:00"

    private fun setUp(): Pair<Store, AppCatalog> {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("a", "A", kcalOverride = 2200.0)), Change.UpsertPerson(Person("b", "B", kcalOverride = 1200.0))))
        store.commit("Recipe", listOf(Change.UpsertRecipe(Recipe("stew", "Quillon stew", 2.0, listOf(RecipeIngredient("Chicken breast", "usda:1", 400.0, MeasureUnit.G, role = Role.PROTEIN))))))
        Planning.saveAll(store, listOf(monday, tuesday).map { Planning.entry(it, "dinner", "stew", listOf(Attendee("a"), Attendee("b"))) }, "Stew")
        Cook.commit(store, Cook.plan(store, catalog, store.planEntries(monday, tuesday).map { it.id }, monday), "Cooked")
        // A's container goes in the freezer, so it needs taking out tonight for tomorrow.
        val box = store.inventory().first { it.isLeftover && it.personId == "a" }
        store.commit("Freeze", listOf(Change.MoveInventory(box.id, StorageLocation.FREEZER, monday)))
        // Kimchi due a taste today, and something with no food yet.
        store.commit("Batch", listOf(Batches.startChange(Batches.custom("Kimchi", 0, 7, 1, 60), "", monday)))
        store.commit("Zorp", listOf(Change.UpsertInventoryItem(InventoryItem("z", "Zorp", quantity = Quantity(1.0, MeasureUnit.CAN), location = StorageLocation.PANTRY, added = monday))))
        return store to catalog
    }

    @Test
    fun noticesAreScopedReadPerPhoneAndGoWhenDone() {
        val (store, catalog) = setUp()
        ThisPhone.set(store, "a")
        val notices = Inbox.notices(store, catalog, monday, morning)
        assertEquals(setOf(Inbox.Kind.THAW, Inbox.Kind.BATCH, Inbox.Kind.NAME), notices.map { it.kind }.toSet())
        val thaw = notices.single { it.kind == Inbox.Kind.THAW }
        assertEquals("a", thaw.personId, "a container's thaw is its owner's")
        assertTrue(thaw.target is Inbox.Target.Prepped)
        assertTrue(notices.filter { it.kind != Inbox.Kind.THAW }.all { it.personId == null }, "batches and names are the household's")

        // Reading one leaves the rest unread on this phone.
        Inbox.markRead(store, listOf(thaw.id), notices.map { it.id })
        assertEquals(setOf(thaw.id), Inbox.read(store))

        // Doing it (by anyone, on any phone) addresses it: the notice is gone.
        store.commit("Moved", listOf(Change.MoveInventory((thaw.target as Inbox.Target.Prepped).itemId, StorageLocation.FRIDGE, monday)))
        assertTrue(Inbox.notices(store, catalog, monday, morning).none { it.kind == Inbox.Kind.THAW })
    }

    @Test
    fun anotherPersonsContainerIsntOnThisPhoneUnlessShowingEveryone() {
        val (store, catalog) = setUp()
        ThisPhone.set(store, "b")
        assertTrue(Inbox.notices(store, catalog, monday, morning).none { it.kind == Inbox.Kind.THAW }, "A's container is A's business")
        assertTrue(Inbox.notices(store, catalog, monday, morning).any { it.kind == Inbox.Kind.BATCH }, "the kimchi is everyone's")
        Kitchen.setShowEveryone(store, true)
        assertEquals("A", Inbox.notices(store, catalog, monday, morning).single { it.kind == Inbox.Kind.THAW }.personName)
    }

    @Test
    fun aProposalWaitingIsANoticeUntilItsDecided() {
        val (store, catalog) = setUp()
        SyncClient.setPending(store, listOf(SyncClient.Companion.Pending("p1", "Save recipe 'Egg toast'", "assistant")))
        val notice = Inbox.notices(store, catalog, monday, morning).single { it.kind == Inbox.Kind.PROPOSAL }
        assertEquals(Inbox.Target.Proposal("p1"), notice.target)
        assertEquals(null, notice.personId, "anyone in the household can approve it")
        SyncClient.dropPending(store, "p1")
        assertTrue(Inbox.notices(store, catalog, monday, morning).none { it.kind == Inbox.Kind.PROPOSAL })
        assertEquals(0, SyncClient.pendingCount(store))
    }

    @Test
    fun quickChecksGatherUnderOneParentWhereTheFirstWas() {
        fun n(id: String, kind: Inbox.Kind, title: String) = Inbox.Notice(id, kind, title, "body", Inbox.Target.NameThis("x"))
        val list = listOf(
            n("t", Inbox.Kind.THAW, "Take out tonight: stew"),
            n("c1", Inbox.Kind.CHECK, "Quick check: Sauerkraut"),
            n("b", Inbox.Kind.BATCH, "Kimchi needs attention"),
            n("c2", Inbox.Kind.CHECK, "Quick check: Ground turkey"),
        )
        val g = Inbox.grouped(list)
        assertEquals(3, g.size)
        val group = g[1] as Inbox.Entry.Group
        assertEquals("Quick check", group.title)
        assertEquals(listOf("Sauerkraut", "Ground turkey"), group.children.map { it.title })
        assertEquals(listOf("c1", "c2"), group.children.map { it.id })
        assertTrue(g[0] is Inbox.Entry.Single && g[2] is Inbox.Entry.Single)
        assertTrue(Inbox.grouped(list.filter { it.kind != Inbox.Kind.CHECK }).all { it is Inbox.Entry.Single })
    }
}
