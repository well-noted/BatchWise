package io.github.wellnoted.batchwise.core.kitchen

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * One running kitchen timer, wherever it was started (recipe screen, prep
 * session, Cooking Mode). Times are epoch milliseconds so a timer keeps its
 * place across the app being killed or the phone rebooting.
 */
@Serializable
data class KitchenTimer(
    val id: String,
    /** What it is for: the recipe's title. */
    val label: String,
    /** Which step: the step's text, or a short name for it. */
    val detail: String,
    val startedAtMs: Long,
    val endsAtMs: Long,
    /** True once the alarm has gone off, so it isn't announced twice. The timer stays listed until it's stopped. */
    val notified: Boolean = false,
    /** The [CookingSession] it was started in, if any. Timers saved without it (older ones) are plain kitchen timers. */
    val session: String? = null,
) {
    fun remainingMs(now: Long): Long = (endsAtMs - now).coerceAtLeast(0)
    fun isRinging(now: Long): Boolean = now >= endsAtMs
}

/**
 * The set of timers, as a pure value: the phone keeps one of these, saves it
 * as JSON, and schedules a single alarm for [nextAlarmAtMs]. Several timers
 * run at once, each with its own label, and the same step can have more than
 * one.
 */
@Serializable
data class TimerBoard(val timers: List<KitchenTimer> = emptyList()) {

    fun start(id: String, label: String, detail: String, durationMs: Long, now: Long, session: String? = null): TimerBoard {
        require(durationMs > 0) { "a timer needs a positive duration" }
        return copy(timers = timers + KitchenTimer(id, label, detail, now, now + durationMs, session = session))
    }

    /** Adds time to a running timer, or restarts a ringing one for that long from [now]. */
    fun addTime(id: String, ms: Long, now: Long): TimerBoard = update(id) {
        val base = if (it.isRinging(now)) now else it.endsAtMs
        it.copy(endsAtMs = base + ms, notified = false)
    }

    fun stop(id: String): TimerBoard = copy(timers = timers.filterNot { it.id == id })

    fun markNotified(id: String): TimerBoard = update(id) { it.copy(notified = true) }

    /** Timers whose time is up and that haven't been announced yet. */
    fun due(now: Long): List<KitchenTimer> = timers.filter { !it.notified && it.isRinging(now) }

    /** When the phone's alarm should next wake the app: the soonest timer not yet announced. */
    val nextAlarmAtMs: Long? get() = timers.filter { !it.notified }.minOfOrNull { it.endsAtMs }

    /** Running timers soonest first, then the ringing ones. */
    fun ordered(now: Long): List<KitchenTimer> = timers.sortedWith(compareBy({ it.isRinging(now) }, { it.endsAtMs }))

    fun get(id: String): KitchenTimer? = timers.firstOrNull { it.id == id }

    fun toJson(): String = JSON.encodeToString(this)

    private fun update(id: String, f: (KitchenTimer) -> KitchenTimer) = copy(timers = timers.map { if (it.id == id) f(it) else it })

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }

        /** A saved board, or an empty one when [json] is missing or unreadable. */
        fun fromJson(json: String?): TimerBoard = json?.let { runCatching { JSON.decodeFromString<TimerBoard>(it) }.getOrNull() } ?: TimerBoard()

        /** "12:05" or "1:02:03", for a countdown. */
        fun clock(ms: Long): String {
            val s = (ms + 999) / 1000
            val h = s / 3600
            val m = s % 3600 / 60
            val sec = s % 60
            return if (h > 0) "$h:${m.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}" else "$m:${sec.toString().padStart(2, '0')}"
        }
    }
}

/** A time written in a step's text, such as "35 minutes" or "10 to 12 minutes", with where it sits in the text. */
data class DurationSpan(val start: Int, val end: Int, val shortSeconds: Int, val longSeconds: Int, val implied: Boolean = false) {
    /** A range offers its shorter time; the person adjusts from there. */
    val seconds: Int get() = shortSeconds
    val isRange: Boolean get() = longSeconds != shortSeconds
}

object Durations {
    private val WORDS = mapOf(
        "a" to 1.0, "an" to 1.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0, "five" to 5.0, "six" to 6.0, "seven" to 7.0,
        "eight" to 8.0, "nine" to 9.0, "ten" to 10.0, "eleven" to 11.0, "twelve" to 12.0, "fifteen" to 15.0, "twenty" to 20.0,
        "thirty" to 30.0, "forty-five" to 45.0, "forty" to 40.0, "sixty" to 60.0,
    )
    private val NUMBER = """\d+(?:\.\d+)?|""" + WORDS.keys.joinToString("|")
    private val HALF_HOUR = Regex("""\bhalf an? hour\b""", RegexOption.IGNORE_CASE)
    private val DURATION = Regex(
        """(?<![\w.])($NUMBER)(?:\s*(?:-|–|to|or)\s*($NUMBER))?\s*(minutes?|mins?|hours?|hrs?|seconds?|secs?)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** "cook the pasta … according to the package instructions": the step names no time, the packet does. */
    private val BY_PACKET = Regex("""\b(?:according to|as (?:directed|per|instructed)(?: (?:on|by))?|following|per)\s+(?:the\s+)?(?:package|packet|box|pack|label)(?:\s+(?:directions|instructions|instruction|directions))?""", RegexOption.IGNORE_CASE)

    /** Typical cooking times for foods a step cooks "by the packet", in minutes. The first matching word wins, so list specific ones first. */
    private val USUAL_MINUTES: List<Pair<Regex, Int>> = listOf(
        "brown rice" to 40, "wild rice" to 45, "rice" to 15, "quinoa" to 15, "couscous" to 5, "lentil" to 20, "barley" to 30, "farro" to 30,
        "oats|oatmeal|porridge" to 10,
        "pasta|spaghetti|linguine|penne|fusilli|macaroni|rigatoni|fettuccine|noodle|orzo|ramen|gnocchi|tortellini|ravioli" to 10,
    ).map { (w, m) -> Regex("""\b(?:$w)""", RegexOption.IGNORE_CASE) to m }

    /**
     * The time implied by a step that cooks something "according to package instructions", as a span at the end of
     * that phrase, or null when the step names no such food or already states a time. Pasta is 10 minutes, white
     * rice 15: the person adjusts from there, since the packet knows best.
     */
    fun impliedByPacket(text: String): DurationSpan? {
        val by = BY_PACKET.find(text) ?: return null
        val food = USUAL_MINUTES.firstOrNull { (re, _) -> re.containsMatchIn(text) } ?: return null
        return DurationSpan(by.range.first, by.range.last + 1, food.second * 60, food.second * 60, implied = true)
    }

    private fun number(s: String): Double = s.toDoubleOrNull() ?: WORDS.getValue(s.lowercase())

    /** Every time written in [text], in order. "a second" (as in "a second time") isn't a duration. */
    fun find(text: String): List<DurationSpan> {
        val found = mutableListOf<DurationSpan>()
        for (m in HALF_HOUR.findAll(text)) found += DurationSpan(m.range.first, m.range.last + 1, 1800, 1800)
        for (m in DURATION.findAll(text)) {
            val unit = m.groupValues[3].lowercase()
            val first = m.groupValues[1].lowercase()
            if (unit.startsWith("second") && first in setOf("a", "an")) continue
            val perSecond = when (unit.first()) { 'h' -> 3600.0; 'm' -> 60.0; else -> 1.0 }
            val a = number(first)
            val b = m.groupValues[2].ifEmpty { null }?.let(::number) ?: a
            if (b < a) continue
            val end = m.range.last + 1
            if (found.any { it.start < end && m.range.first < it.end }) continue
            found += DurationSpan(m.range.first, end, (a * perSecond).toInt(), (b * perSecond).toInt())
        }
        if (found.isEmpty()) impliedByPacket(text)?.let { found += it }
        return found.sortedBy { it.start }
    }

    /** "35 min", "1 h 30 min", "45 s": the length of a timer, for labels. */
    fun label(seconds: Int): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return when {
            h > 0 && m > 0 -> "$h h $m min"
            h > 0 -> "$h h"
            m > 0 && s > 0 -> "$m min $s s"
            m > 0 -> "$m min"
            else -> "$s s"
        }
    }
}
