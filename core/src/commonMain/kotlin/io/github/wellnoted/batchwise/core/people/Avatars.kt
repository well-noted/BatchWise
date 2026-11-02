package io.github.wellnoted.batchwise.core.people

import io.github.wellnoted.batchwise.core.household.Household

/**
 * The emoji people are shown as. The one someone picked is kept on the
 * household ([Person.avatar]) so every device shows it; until they pick,
 * everyone gets a default from their place in the household, the same on
 * every device.
 */
object Avatars {
    private val DEFAULTS = listOf("🐵", "🐻‍❄️", "🐙", "🦊", "🐼", "🐸", "🦉", "🐯")

    /** What can be picked: the defaults first. */
    val CHOICES = DEFAULTS + listOf("🐶", "🐱", "🐰", "🐨", "🦁", "🐮", "🐷", "🐧", "🐢", "🦄", "🐝", "🦖")

    /** [personId]'s avatar: the one they picked, or their [default]. */
    fun of(h: Household, personId: String): String = h.person(personId)?.avatar ?: default(h, personId)

    /** [personId]'s default: by their place among the members, or among everyone for a friend or guest. */
    fun default(h: Household, personId: String): String {
        val i = h.people.filter { it.kind == PersonKind.MEMBER }.indexOfFirst { it.id == personId }.takeIf { it >= 0 }
            ?: h.people.indexOfFirst { it.id == personId }.coerceAtLeast(0)
        return DEFAULTS[i % DEFAULTS.size]
    }
}
