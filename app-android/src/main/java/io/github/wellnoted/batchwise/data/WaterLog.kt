package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.Water
import io.github.wellnoted.batchwise.core.household.WaterSettings
import io.github.wellnoted.batchwise.core.state.Change

/**
 * Water on the phone: each person's own, logged a container at a time on the
 * Day screen's water card. Every add, take-off and clear is one undoable
 * change that syncs. Water has no calories, so nothing here touches nutrition.
 */
object WaterLog {
    /** [personId]'s water on a day, with their settings worked out. */
    data class Day(val personId: String, val date: IsoDate, val addsMl: List<Double>, val settings: WaterSettings, val goalMl: Double) {
        val totalMl: Double get() = addsMl.sum()

        /** How far toward the goal, 0 to 1. */
        val progress: Float get() = if (goalMl <= 0) 0f else (totalMl / goalMl).coerceIn(0.0, 1.0).toFloat()
    }

    /** [personId]'s water on [date], or null when they're not in the household. */
    fun day(store: Store, personId: String, date: IsoDate): Day? {
        val person = store.household()?.person(personId) ?: return null
        val settings = person.water.normalized()
        val adds = store.water(date, date).firstOrNull { it.personId == personId }?.addsMl.orEmpty()
        return Day(personId, date, adds, settings, settings.goalFor(person))
    }

    /** [personId] drank [ml] on [date]: one tap on a container. Returns the undo id. */
    fun add(store: Store, personId: String, date: IsoDate, ml: Double, imperial: Boolean = false): Long? {
        val name = store.household()?.person(personId)?.name ?: personId
        return store.commit("$name drank ${Water.format(ml, imperial)} of water", listOf(Change.AddWater(personId, date, ml)))
    }

    /** Takes [personId]'s last add on [date] off. Null when there's none. */
    fun removeLast(store: Store, personId: String, date: IsoDate, imperial: Boolean = false): Long? {
        val last = store.water(date, date).firstOrNull { it.personId == personId }?.addsMl?.lastOrNull() ?: return null
        val name = store.household()?.person(personId)?.name ?: personId
        return store.commit("Take ${Water.format(last, imperial)} of water off $name's day", listOf(Change.RemoveWater(personId, date, last)))
    }

    /** Clears [personId]'s water on [date]. Null when there's none. */
    fun clear(store: Store, personId: String, date: IsoDate): Long? {
        if (store.water(date, date).none { it.personId == personId }) return null
        val name = store.household()?.person(personId)?.name ?: personId
        return store.commit("Clear $name's water for the day", listOf(Change.SetWater(personId, date, emptyList())))
    }

    /** Changes [personId]'s water settings, as one undoable change. Null when nothing changed. */
    fun setSettings(store: Store, personId: String, settings: WaterSettings): Long? {
        val person = store.household()?.person(personId) ?: return null
        val next = settings.normalized()
        if (next == person.water) return null
        val summary = when {
            next.enabled && !person.water.enabled -> "Turn on water tracking for ${person.name}"
            !next.enabled && person.water.enabled -> "Turn off water tracking for ${person.name}"
            else -> "Change water settings for ${person.name}"
        }
        return store.commit(summary, listOf(Change.UpsertPerson(person.copy(water = next))))
    }
}
