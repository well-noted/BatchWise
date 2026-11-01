package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * A calendar feed someone subscribed to: a secret link a calendar app polls. Only the
 * secret's hash is kept; the link is shown once, when the feed is made.
 */
@Serializable
data class CalendarFeed(
    val id: String,
    val name: String,
    val hash: String,
    /** Only this member's meals, with their portions. Null is the whole household. */
    val personId: String? = null,
    val createdAt: String,
    val createdBy: String,
)

/**
 * The meal plan as iCalendar (RFC 5545): one timed event per planned meal. Occasions
 * have no clock times in BatchWise, so each gets a usual one (breakfast 08:00, lunch
 * 12:30, dinner 18:30), and the others (snacks) a time between their neighbours in the
 * day template. Times are the household's local time, written in UTC.
 */
object PlanCalendar {
    private val anchors = mapOf(
        "breakfast" to LocalTime.of(8, 0), "brunch" to LocalTime.of(10, 30), "lunch" to LocalTime.of(12, 30),
        "dinner" to LocalTime.of(18, 30), "supper" to LocalTime.of(18, 30),
    )
    private val durations = mapOf("breakfast" to 30L, "lunch" to 45L, "dinner" to 60L, "supper" to 60L, "brunch" to 45L)
    private val utc = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    /** When each occasion happens, in [order]: known ones at their usual time, the rest spaced between them. */
    fun times(order: List<OccasionView>): Map<String, LocalTime> {
        val known = order.map { o -> anchors[o.id] ?: anchors.entries.firstOrNull { o.label.contains(it.key, ignoreCase = true) }?.value }
        return order.indices.associate { i ->
            val t = known[i] ?: run {
                // Between the nearest known times before and after (07:00 and 21:30 at the ends of the day).
                val before = (i - 1 downTo 0).firstOrNull { known[it] != null }
                val after = (i + 1 until order.size).firstOrNull { known[it] != null }
                val from = before?.let { known[it]!!.plusMinutes(durations[order[it].id] ?: 30) } ?: LocalTime.of(7, 0)
                val to = after?.let { known[it] } ?: LocalTime.of(21, 30)
                val slots = (after ?: order.size) - (before ?: -1)
                val step = java.time.Duration.between(from, to).toMinutes().coerceAtLeast(0) / slots
                from.plusMinutes(step * (i - (before ?: -1)))
            }
            order[i].id to t
        }
    }

    fun build(days: List<PlanDayView>, names: Map<String, String>, zone: ZoneId, calendarName: String, personId: String? = null, now: Instant = Instant.now()): String {
        val out = StringBuilder()
        fun line(s: String) = out.append(fold(s)).append("\r\n")
        line("BEGIN:VCALENDAR")
        line("VERSION:2.0")
        line("PRODID:-//BatchWise//Meal plan//EN")
        line("CALSCALE:GREGORIAN")
        line("METHOD:PUBLISH")
        line("X-WR-CALNAME:" + text(calendarName))
        line("X-PUBLISHED-TTL:PT1H")
        line("REFRESH-INTERVAL;VALUE=DURATION:PT1H")
        for (day in days) {
            val order = LinkedHashMap<String, OccasionView>()
            day.people.forEach { p -> p.occasions.forEach { order.getOrPut(it.id) { it } } }
            day.meals.forEach { m -> order.getOrPut(m.occasionId) { OccasionView(m.occasionId, m.occasionId.replaceFirstChar { it.uppercase() }) } }
            val times = times(order.values.toList())
            for (m in day.meals) {
                if (m.kind == "skip") continue
                if (personId != null && personId !in m.people) continue
                val label = order[m.occasionId]?.label ?: m.occasionId
                val start = LocalDate.parse(day.date).atTime(times[m.occasionId] ?: LocalTime.NOON).atZone(zone).toInstant()
                val end = start.plusSeconds(60 * (durations[m.occasionId] ?: 20L))
                line("BEGIN:VEVENT")
                // Stable per meal and feed, so a calendar updates the event rather than adding another.
                line("UID:" + m.entryId.replace(Regex("[^A-Za-z0-9.:+~-]"), "_") + (personId?.let { "-$it" } ?: "") + "@batchwise")
                line("DTSTAMP:" + utc.format(now))
                line("DTSTART:" + utc.format(start))
                line("DTEND:" + utc.format(end))
                line("SUMMARY:" + text("$label: ${m.title}"))
                line("DESCRIPTION:" + text(describe(m, names, personId)))
                line("CATEGORIES:" + text(label))
                line("TRANSP:TRANSPARENT")
                line("END:VEVENT")
            }
        }
        line("END:VCALENDAR")
        return out.toString()
    }

    private fun describe(m: MealView, names: Map<String, String>, personId: String?): String {
        val parts = mutableListOf<String>()
        val people = if (personId != null) listOf(personId) else m.people
        for (id in people) {
            val name = names[id] ?: id
            val p = m.portions.firstOrNull { it.personId == id }
            val kcal = (p?.kcal ?: m.kcal)?.roundToInt()
            parts += name + (kcal?.let { " · $it kcal" } ?: "") + if (id in m.eatenBy) " · eaten" else ""
            if (personId != null && p != null) parts += p.lines.map { "  " + it.text }
        }
        m.cookedOn?.let { parts += "Cooked $it" }
        m.note?.let { parts += it }
        return parts.joinToString("\n")
    }

    /** RFC 5545 TEXT escaping. */
    fun text(s: String): String = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r\n", "\n").replace("\n", "\\n")

    /** Folds a content line at 75 octets, never inside a UTF-8 character. */
    fun fold(line: String): String {
        val bytes = line.toByteArray(Charsets.UTF_8)
        if (bytes.size <= 75) return line
        val out = StringBuilder()
        var used = 0
        var limit = 75
        // By code point, so an emoji (two UTF-16 chars) is never split across lines.
        for (cp in line.codePoints().toArray()) {
            val ch = String(Character.toChars(cp))
            val n = ch.toByteArray(Charsets.UTF_8).size
            if (used + n > limit) {
                out.append("\r\n ")
                used = 0
                limit = 74 // the leading space counts
            }
            out.append(ch)
            used += n
        }
        return out.toString()
    }
}

/** The plan for [from]..[to] as iCalendar text, for everyone or for [personId]. */
fun BatchWiseService.planCalendar(from: IsoDate, to: IsoDate, personId: String?, name: String): String {
    personId?.let { snapshot.data.household.person(it) ?: throw NotFoundException("household member $it") }
    // planDays takes at most a month at a time.
    val days = mutableListOf<PlanDayView>()
    var start = from
    while (start <= to) {
        val end = minOf(IsoDates.plusDays(start, 30), to)
        days += planDays(start, end).days
        start = IsoDates.plusDays(end, 1)
    }
    val names = snapshot.data.household.people.associate { it.id to it.name }
    return PlanCalendar.build(days, names, zone(), name, personId)
}
