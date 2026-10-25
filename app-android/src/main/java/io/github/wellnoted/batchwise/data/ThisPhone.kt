package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.people.Person

/**
 * Which household member this phone belongs to, if any. Their day opens
 * first, Eaten marks default to them, and their portion leads a recipe's
 * nutrients. Device-local: each phone says who it is, and a shared kitchen
 * tablet can be no one. A pairing QR made for a person sets it.
 */
object ThisPhone {
    const val META = "phone_person"

    /** The member's id, or null when unset or that person was removed. */
    fun personId(store: Store, household: Household? = store.household()): String? =
        store.meta(META)?.takeIf { it.isNotBlank() }?.takeIf { id -> household?.person(id) != null }

    fun set(store: Store, personId: String?) = store.setMeta(META, personId.orEmpty())

    /** [people] with this phone's person first, the rest in their usual order. */
    fun <T> first(people: List<T>, me: String?, id: (T) -> String): List<T> =
        if (me == null) people else people.sortedBy { if (id(it) == me) 0 else 1 }

    fun firstPeople(people: List<Person>, me: String?) = first(people, me) { it.id }
}
