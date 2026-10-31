package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.IsoDate
import java.time.Clock
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** The household's calendar day and wall-clock time. The one place the server turns an instant into a local date. */
object HouseholdTime {
    fun valid(id: String): Boolean = try { ZoneId.of(id); true } catch (_: DateTimeException) { false }

    /** The household's zone [id] if it names a real one, else [fallback] (the server's), else UTC. */
    fun zone(id: String?, fallback: ZoneId? = null): ZoneId =
        id?.takeIf { it.isNotBlank() }?.let { try { ZoneId.of(it.trim()) } catch (_: DateTimeException) { null } } ?: fallback ?: ZoneOffset.UTC

    fun today(clock: Clock, zone: ZoneId): IsoDate = LocalDate.now(clock.withZone(zone)).toString()

    /** Local time to the minute, `2026-10-26T20:00`. */
    fun nowMinute(clock: Clock, zone: ZoneId): String =
        LocalDateTime.now(clock.withZone(zone)).truncatedTo(ChronoUnit.MINUTES).toString().take(16)
}
