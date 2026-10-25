package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.state.Change
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ThisPhoneTest {
    @Test
    fun thePhonesPersonComesFirstAndForgetsSomeoneRemoved() {
        val store = memoryStore()
        val catalog = AppCatalog(store, testFoods())
        store.commit("People", listOf(Change.UpsertPerson(Person("thomas", "Thomas", kcalOverride = 2200.0)), Change.UpsertPerson(Person("ande", "Ande", kcalOverride = 1800.0))))
        assertNull(ThisPhone.personId(store), "a shared phone until someone picks")

        ThisPhone.set(store, "ande")
        assertEquals("ande", ThisPhone.personId(store))
        assertEquals(listOf("ande", "thomas"), ThisPhone.firstPeople(store.household()!!.people, "ande").map { it.id })
        assertEquals("ande", PlanView.build(store, catalog, "2026-10-19", "2026-10-25").me)

        store.commit("Remove Ande", listOf(Change.DeletePerson("ande")))
        assertNull(ThisPhone.personId(store), "a removed person no longer owns the phone")
        ThisPhone.set(store, null)
        assertNull(ThisPhone.personId(store))
    }
}
