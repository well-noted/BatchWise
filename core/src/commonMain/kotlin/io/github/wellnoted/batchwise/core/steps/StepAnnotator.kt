package io.github.wellnoted.batchwise.core.steps

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

@Serializable
enum class Equipment { OVEN, STOVETOP, MICROWAVE, BLENDER, AIR_FRYER, SLOW_COOKER, PRESSURE_COOKER, GRILL, TOASTER, FRIDGE, FREEZER }

@Serializable
enum class Phase {
    /** Chopping, mixing, measuring: groupable across recipes. */
    PREP,
    COOK,

    /** Portioning into containers and storing. */
    PACK,

    /** Done at eating time (reheat, garnish). Excluded from the cook session. */
    SERVE,
}

/**
 * Structure pulled out of free-text steps, used by batch cook mode for
 * scheduling. Parsed heuristically, and correctable by the user or an agent.
 */
@Serializable
data class StepAnnotation(
    val minMinutes: Int? = null,
    val maxMinutes: Int? = null,
    /** True when hands are free while it runs (oven, fridge, slow cooker). */
    val passive: Boolean = false,
    val equipment: Set<Equipment> = emptySet(),
    val tempF: Int? = null,
    val phase: Phase = Phase.COOK,
    /** An alternative method mentioned in the step, e.g. "Alternatively, bake…". */
    val alternative: String? = null,
)

object StepAnnotator {
    private val SENTENCE = Regex("""(?<=[.!?])\s+""")
    private const val UNIT = """(?:minutes?|mins?|hours?|hrs?|seconds?|secs?)\b"""
    private val DURATION = Regex(
        """(\d+(?:\.\d+)?)(?:\s*(?:-|–|to|or)\s*(\d+(?:\.\d+)?))?\s*(minutes?|mins?|hours?|hrs?|seconds?|secs?)\b""",
        RegexOption.IGNORE_CASE,
    )

    // Times written in words ("an hour", "two to three minutes", "half an hour") are rewritten as digits before DURATION runs.
    private val ONES = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val TENS = mapOf("twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "ninety" to 90)
    private val NUMBER_WORDS = ONES.mapIndexed { i, w -> w to i + 1 }.toMap() + TENS
    private val COMPOUND = Regex("""\b(${TENS.keys.joinToString("|")})[\s-]+(${ONES.take(9).joinToString("|")})\b""", RegexOption.IGNORE_CASE)
    private val NUMBER_WORD = Regex("""\b(${NUMBER_WORDS.keys.joinToString("|")})\b""", RegexOption.IGNORE_CASE)
    private val WORD_TIMES: List<Pair<Regex, String>> = listOf(
        """\b(?:half an? hour|a half[ -]hour|half[ -]hour)\b""" to "30 minutes",
        """\bhalf a minute\b""" to "30 seconds",
        """\b(?:a|an|one) (minute|hour) or two\b""" to "1 to 2 $1s",
        """\ba couple(?: of)?(?=\s+$UNIT)""" to "2",
        """\ba few(?=\s+$UNIT)""" to "3",
    ).map { (p, r) -> Regex(p, RegexOption.IGNORE_CASE) to r }
    // Not "a second": that's usually "a second time".
    private val A_UNIT = Regex("""\b(?:a|an)\s+(?=(?:minutes?|mins?|hours?|hrs?)\b)""", RegexOption.IGNORE_CASE)
    private val AND_A_HALF = Regex("""(\d+)\s+and a half\s+($UNIT)|(\d+)\s+($UNIT)\s+and a half\b""", RegexOption.IGNORE_CASE)


    private val TEMP_F = Regex("""(\d{3})\s*°?\s*F\b""")
    private val TEMP_C = Regex("""(\d{2,3})\s*°\s*C\b""")

    private val EQUIPMENT: List<Pair<Equipment, Regex>> = listOf(
        Equipment.AIR_FRYER to "air[ -]?fr(y|ier|yer)",
        Equipment.SLOW_COOKER to "slow cooker|crock[ -]?pot",
        Equipment.PRESSURE_COOKER to "pressure cooker|instant pot",
        // "microwave-safe bowl" names a dish, not the appliance being used.
        Equipment.MICROWAVE to "microwave(?!-safe)",
        Equipment.OVEN to "\\boven\\b|\\bbake\\b|\\bbaking\\b|\\broast|\\bbroil",
        Equipment.STOVETOP to "\\bpan\\b|skillet|saucepan|\\bpot\\b|wok|stovetop|\\bboil|simmer|saut[eé]|\\bfry\\b|\\bsear",
        Equipment.BLENDER to "blend|food processor",
        Equipment.GRILL to "\\bgrill",
        Equipment.TOASTER to "toast",
        Equipment.FRIDGE to "refrigerat|fridge|\\bchill",
        Equipment.FREEZER to "freezer|\\bfreeze",
    ).map { (e, p) -> e to Regex(p, RegexOption.IGNORE_CASE) }

    private val PASSIVE_EQUIPMENT = setOf(
        Equipment.OVEN, Equipment.SLOW_COOKER, Equipment.PRESSURE_COOKER,
        Equipment.MICROWAVE, Equipment.FRIDGE, Equipment.FREEZER, Equipment.AIR_FRYER,
    )
    private val PASSIVE_WORDS = Regex("""marinat|soak|overnight|\bset aside\b|\brest\b|\bcool\b|\bsimmer""", RegexOption.IGNORE_CASE)
    private val SERVE_WORDS = Regex("""time to (re)?heat|time to (eat|serve)|^to reheat|when (you're )?ready to (eat|serve)|\breheat""", RegexOption.IGNORE_CASE)
    private val PACK_WORDS = Regex("""containers?|portion (out|remaining|into)|divide .* between|\bstore\b""", RegexOption.IGNORE_CASE)
    private val PREP_WORDS = Regex("""\b(chop|dice|slice|mince|grate|wash|rinse|peel|measure|mix|combine|whisk|stir together|rub|season|toss|mash|drain|defrost|thaw)""", RegexOption.IGNORE_CASE)
    private val ALTERNATIVE = Regex("""^(alternatively|or,? |if you prefer)""", RegexOption.IGNORE_CASE)
    /** Equipment that heats: a step using any of it is cooking. */
    internal val HEAT = setOf(Equipment.OVEN, Equipment.STOVETOP, Equipment.MICROWAVE, Equipment.AIR_FRYER, Equipment.GRILL, Equipment.SLOW_COOKER, Equipment.PRESSURE_COOKER, Equipment.TOASTER)

    /** [text] with spelled-out times as digits: "an hour and a half" → "1.5 hour", "two to three minutes" → "2 to 3 minutes". */
    internal fun digitTimes(text: String): String {
        var t = WORD_TIMES.fold(text) { acc, (re, r) -> re.replace(acc, r) }
        t = COMPOUND.replace(t) { m -> (TENS.getValue(m.groupValues[1].lowercase()) + NUMBER_WORDS.getValue(m.groupValues[2].lowercase())).toString() }
        t = NUMBER_WORD.replace(t) { m -> NUMBER_WORDS.getValue(m.groupValues[1].lowercase()).toString() }
        t = A_UNIT.replace(t, "1 ")
        return AND_A_HALF.replace(t) { m ->
            if (m.groupValues[1].isNotEmpty()) "${m.groupValues[1]}.5 ${m.groupValues[2]}" else "${m.groupValues[3]}.5 ${m.groupValues[4]}"
        }
    }

    /**
     * [a] with the time a packet would give filled in when it states none: a stored annotation of
     * "cook the pasta according to package instructions" has no minutes, but the step still takes about ten.
     */
    fun withImplied(a: StepAnnotation, text: String): StepAnnotation {
        if (a.minMinutes != null) return a
        val m = io.github.wellnoted.batchwise.core.kitchen.Durations.impliedByPacket(text)?.let { it.seconds / 60 } ?: return a
        return a.copy(minMinutes = m, maxMinutes = m)
    }

    /**
     * The annotation to schedule a step by: the [stored] one (a person may have corrected it), repaired where it is known to be
     * wrong, or a fresh reading of [text] when there is none. Older readings filed "Preheat oven…" as a serve-time step, which
     * dropped it from the session, so a stored serve-time step that only preheats is read again.
     */
    fun effective(stored: StepAnnotation?, text: String): StepAnnotation {
        if (stored == null) return annotate(text)
        if (stored.phase == Phase.SERVE && PREHEAT.containsMatchIn(text) && annotate(text).phase != Phase.SERVE) {
            val fresh = annotate(text)
            return withImplied(fresh.copy(alternative = stored.alternative ?: fresh.alternative), text)
        }
        return withImplied(stored, text)
    }

    private val PREHEAT = Regex("""\bpre-?heat""", RegexOption.IGNORE_CASE)

    fun annotate(text: String): StepAnnotation {
        val sentences = text.trim().split(SENTENCE)
        val (alts, primary) = sentences.partition { ALTERNATIVE.containsMatchIn(it.trim()) }
        val body = primary.joinToString(" ")

        var min = 0.0
        var max = 0.0
        var any = false
        for (m in DURATION.findAll(digitTimes(body))) {
            val lo = m.groupValues[1].toDouble()
            val hi = m.groupValues[2].ifEmpty { null }?.toDouble() ?: lo
            val perMinute = when (m.groupValues[3].lowercase().first()) {
                'h' -> 60.0
                's' -> 1.0 / 60
                else -> 1.0
            }
            min += lo * perMinute
            max += hi * perMinute
            any = true
        }
        if (Regex("overnight", RegexOption.IGNORE_CASE).containsMatchIn(body)) {
            min += 480.0; max += 720.0; any = true
        }

        val equipment = EQUIPMENT.filter { (_, re) -> re.containsMatchIn(body) }.map { it.first }.toSet()
        val tempF = TEMP_F.find(body)?.groupValues?.get(1)?.toInt()
            ?: TEMP_C.find(body)?.groupValues?.get(1)?.toInt()?.let { (it * 9.0 / 5 + 32).roundToInt() }

        val phase = when {
            SERVE_WORDS.containsMatchIn(body) -> Phase.SERVE
            PACK_WORDS.containsMatchIn(body) -> Phase.PACK
            equipment.none { it in HEAT } && PREP_WORDS.containsMatchIn(body) -> Phase.PREP
            else -> Phase.COOK
        }
        val passive = equipment.any { it in PASSIVE_EQUIPMENT } && Equipment.STOVETOP !in equipment ||
            PASSIVE_WORDS.containsMatchIn(body) && Equipment.STOVETOP !in equipment

        return withImplied(StepAnnotation(
            minMinutes = if (any) min.roundToInt() else null,
            maxMinutes = if (any) max.roundToInt() else null,
            passive = passive,
            equipment = equipment,
            tempF = tempF,
            phase = phase,
            alternative = alts.joinToString(" ").trim().ifEmpty { null },
        ), body)
    }
}
