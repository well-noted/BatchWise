package io.github.wellnoted.batchwise.core.inventory

import io.github.wellnoted.batchwise.core.household.InventoryItem
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.StorageLocation
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.units.Quantity
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

/**
 * One stage of something being made, e.g. kombucha's first ferment. Days
 * count from the day the stage began.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ProcessStage(
    val name: String,
    /** The shortest it usually takes. */
    val minDays: Int = 0,
    /** The longest it should go. Null for a stage that carries on until it's moved on, like a starter kept going. */
    val maxDays: Int? = null,
    /** Where it sits for this stage; null leaves it where it is. OTHER is the counter. */
    val location: StorageLocation? = null,
    /** Check or taste it every this many days, starting on [checkFromDay]. */
    val checkEveryDays: Int? = null,
    /** The day of the stage checks start; default [minDays]. */
    val checkFromDay: Int? = null,
    /** What a check is: "Taste it", "Press it under the brine". */
    val check: String? = null,
    /** Feed it every this many days (a starter). */
    val feedEveryDays: Int? = null,
    /** What moving on from this stage means: "Bottle it", "Move the jar to the fridge". */
    val action: String? = null,
    val instructions: String? = null,
    /**
     * How long the stage takes in hours, for stages measured in hours rather than days (a soak, a pressure
     * cook). It counts toward [ProcessSpec] lead time; the day range still decides when the stage is due.
     * Left out of the JSON when null, so existing stages look the same to older apps.
     */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val hours: Double? = null,
    /** The stage can be skipped (a soak). Left out of the JSON when false. */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val optional: Boolean = false,
) {
    init {
        require(name.isNotBlank()) { "a stage needs a name" }
        require(minDays >= 0) { "minDays must not be negative" }
        require(maxDays == null || maxDays >= minDays) { "maxDays must not be below minDays" }
        require(checkEveryDays == null || checkEveryDays > 0) { "checkEveryDays must be positive" }
        require(feedEveryDays == null || feedEveryDays > 0) { "feedEveryDays must be positive" }
    }
}

@Serializable
enum class ProcessLogKind {
    /** Looked at, tasted or measured it. */
    CHECK,

    /** Fed it (a starter, a kombucha mother topped up). */
    FEED,

    /** Moved on to another stage, or finished. Written by the stage changes. */
    STAGE,

    /** Anything else worth remembering. */
    NOTE,
}

/** A line in a batch's log. */
@Serializable
data class ProcessLog(
    val on: IsoDate,
    val kind: ProcessLogKind,
    /** The stage it was in. */
    val stage: Int = 0,
    val notes: String? = null,
    val ph: Double? = null,
    /** How it tasted, in the household's words: "still sweet", "nicely sour". */
    val taste: String? = null,
)

@Serializable
enum class ProcessStep { CHECK, FEED, ADVANCE, FINISH }

/** What to do next to a batch, and when. */
@Serializable
data class ProcessNext(val step: ProcessStep, val action: String, val on: IsoDate)

/**
 * Something the household is making that takes days to weeks and changes as
 * it goes: a ferment, a cure, sprouts, a sourdough starter. It lives on its
 * [InventoryItem] ([InventoryItem.process]), so the batch is in the
 * inventory from the start and, once [finished], is ordinary stock with a
 * use-by. [next] is worked out by the process changes from the stage's
 * cadence (or set by a check: "taste it again in two days").
 */
@Serializable
data class Process(
    /** What's being made: "kombucha", "sauerkraut", "sourdough starter", or anything, like "hot sauce". */
    val kind: String,
    val started: IsoDate,
    val stages: List<ProcessStage>,
    /** Index of the current stage in [stages]. */
    val stage: Int = 0,
    /** When the current stage began. */
    val stageStarted: IsoDate = started,
    val next: ProcessNext? = null,
    val log: List<ProcessLog> = emptyList(),
    /** What it's in: "2 L jar", "6 swing-top bottles". */
    val vessel: String? = null,
    val notes: String? = null,
    /** The built-in template it came from ([ProcessTemplates]). */
    val templateId: String? = null,
    /** The recipe it was started from. */
    val recipeId: String? = null,
    /** Days the finished batch keeps, for its use-by when it's finished. */
    val keepDays: Int? = null,
    /** Where the finished batch goes, unless told otherwise. */
    val finishLocation: StorageLocation? = null,
    /** When it was finished; it's ordinary stock from then on. */
    val finished: IsoDate? = null,
) {
    init {
        requireIsoDate(started)
        requireIsoDate(stageStarted)
        finished?.let(::requireIsoDate)
        require(kind.isNotBlank()) { "a process needs a kind" }
        require(stages.isNotEmpty()) { "a process needs at least one stage" }
        require(stage in stages.indices) { "stage $stage isn't one of the ${stages.size} stages" }
    }

    val current: ProcessStage get() = stages[stage]

    /** Still being made (or kept going). */
    val active: Boolean get() = finished == null

    /** In a stage with no end, like a starter that's fed and used as it goes: usable now. */
    val ongoing: Boolean get() = active && current.maxDays == null

    /** Days into the current stage on [today]: 0 on the day it began. */
    fun dayOfStage(today: IsoDate): Int = IsoDates.daysBetween(stageStarted, today)
}

/**
 * How a recipe makes a process, or a template: the stages and what the
 * finished batch is like. Light on purpose: give [template] alone to use a
 * built-in one, or [kind] and [stages] for anything else.
 */
@Serializable
data class ProcessSpec(
    val kind: String? = null,
    val stages: List<ProcessStage> = emptyList(),
    /** A built-in template id ([ProcessTemplates]); its stages are used when [stages] is empty. */
    val template: String? = null,
    val keepDays: Int? = null,
    val finishLocation: StorageLocation? = null,
    /** One line for people choosing a template. */
    val description: String? = null,
) {
    /** Hours from starting to done, the stages in [skip] left out: what a "needed by" time counts back from. */
    fun leadHours(skip: Set<String> = emptySet()): Double =
        stages.filter { it.name !in skip }.sumOf { it.hours ?: (it.minDays * 24.0) }
}

/** A few built-in processes. Anything else is a [ProcessSpec] with its own stages. */
object ProcessTemplates {
    private val counter = StorageLocation.OTHER

    val KOMBUCHA = ProcessSpec(
        kind = "kombucha", template = "kombucha", keepDays = 30, finishLocation = StorageLocation.FRIDGE,
        description = "Sweet tea fermented with a SCOBY (7–14 days), then bottled for fizz (2–4 days).",
        stages = listOf(
            ProcessStage(
                "First ferment", minDays = 7, maxDays = 14, location = counter, checkEveryDays = 2,
                check = "Taste it with a straw: bottle it when it's tart but still a little sweet",
                action = "Bottle it (keep a cup or two with the SCOBY for the next batch), with fruit or juice if you like",
                instructions = "Covered with a cloth, out of direct sun, at room temperature.",
            ),
            ProcessStage(
                "Second ferment", minDays = 2, maxDays = 4, location = counter, checkEveryDays = 1, checkFromDay = 1,
                check = "Open one bottle to let the pressure out and check the fizz",
                action = "Move the bottles to the fridge",
                instructions = "Sealed bottles at room temperature. Pressure builds fast when it's warm.",
            ),
        ),
    )

    val SAUERKRAUT = ProcessSpec(
        kind = "sauerkraut", template = "sauerkraut", keepDays = 120, finishLocation = StorageLocation.FRIDGE,
        description = "Salted cabbage fermented under its own brine (2–4 weeks).",
        stages = listOf(
            ProcessStage(
                "Ferment", minDays = 14, maxDays = 28, location = counter, checkEveryDays = 3, checkFromDay = 2,
                check = "Press it under the brine and skim anything on top; taste it from two weeks",
                action = "Move the jar to the fridge when it's as sour as you like",
                instructions = "Keep the cabbage under the brine, somewhere cool (18–22 °C).",
            ),
        ),
    )

    val SOURDOUGH_STARTER = ProcessSpec(
        kind = "sourdough starter", template = "sourdough-starter",
        description = "Flour and water fed daily until it doubles reliably, then kept going on the counter or in the fridge.",
        stages = listOf(
            ProcessStage(
                "Establishing", minDays = 7, maxDays = 14, location = counter, feedEveryDays = 1,
                action = "Start using it once it doubles within 4–8 hours of a feed",
                instructions = "Discard all but a little, then feed equal weights of flour and water.",
            ),
            ProcessStage("On the counter", location = counter, feedEveryDays = 1, instructions = "Feed it daily; use it at its peak."),
            ProcessStage("Resting in the fridge", location = StorageLocation.FRIDGE, feedEveryDays = 7, instructions = "Feed it weekly. Feed it on the counter a day before baking."),
        ),
    )

    /** Dried beans cooked in the Instant Pot. [BeanPrep.spec] fills in times for a bean type. */
    val COOK_BEANS = BeanPrep.spec(BeanTypes.GENERIC, soak = true)

    val ALL = listOf(KOMBUCHA, SAUERKRAUT, SOURDOUGH_STARTER, COOK_BEANS)

    fun byId(id: String): ProcessSpec? = ALL.firstOrNull { it.template == id || it.kind.equals(id, ignoreCase = true) }

    /**
     * [spec] with its template filled in: the template's stages when it gives
     * none, and its kind, keeping days and finish place unless given.
     */
    fun resolve(spec: ProcessSpec): ProcessSpec {
        val base = (spec.template ?: spec.kind.takeIf { spec.stages.isEmpty() })?.let(::byId)
        require(spec.template == null || base != null) { "no process template '${spec.template}'; process_templates lists them" }
        val resolved = spec.copy(
            kind = spec.kind ?: base?.kind,
            stages = spec.stages.ifEmpty { base?.stages.orEmpty() },
            template = base?.template,
            keepDays = spec.keepDays ?: base?.keepDays,
            finishLocation = spec.finishLocation ?: base?.finishLocation,
            description = spec.description ?: base?.description,
        )
        require(!resolved.kind.isNullOrBlank()) { "a process needs a kind" }
        require(resolved.stages.isNotEmpty()) { "a process needs stages, or a template" }
        return resolved
    }
}

/** Where a batch is, for a list or for "what needs attention". */
@Serializable
data class ProcessStatus(
    val itemId: String,
    val name: String,
    val kind: String,
    val stage: String,
    val stageIndex: Int,
    val stages: Int,
    /** Days into the current stage. */
    val day: Int,
    val minDays: Int,
    val maxDays: Int? = null,
    val location: StorageLocation,
    val next: ProcessNext? = null,
    /** Days [next] is overdue: 0 when it's due today, negative while it's still ahead. */
    val overdueDays: Int? = null,
    /** It's had its shortest time in this stage, so it may be ready to move on. */
    val readyToMoveOn: Boolean = false,
    /** Past its longest time in this stage: move it on now. */
    val pastLongest: Boolean = false,
    /** The stage after this one, if any. */
    val nextStage: String? = null,
    val lastLog: ProcessLog? = null,
    val vessel: String? = null,
    val ongoing: Boolean = false,
    val finished: IsoDate? = null,
)

/** The rules for processes: what's next, and what needs attention. */
object Processes {
    /**
     * What to do next to [p], from its current stage: feed it on the stage's
     * cadence; check it from its check day and then every so many days; and
     * move it on (or finish it) at its shortest time, or at its longest when
     * checks decide when it's ready. The earliest wins. Null when finished.
     */
    fun nextFor(p: Process): ProcessNext? {
        if (!p.active) return null
        val st = p.current
        val since = p.stageStarted
        val inStage = p.log.filter { it.stage == p.stage && it.on >= since }
        val feed = st.feedEveryDays?.let { every ->
            val last = inStage.lastOrNull { it.kind == ProcessLogKind.FEED }?.on ?: since
            ProcessNext(ProcessStep.FEED, "Feed it", IsoDates.plusDays(last, every))
        }
        val check = st.checkEveryDays?.let { every ->
            val from = IsoDates.plusDays(since, st.checkFromDay ?: st.minDays)
            val last = inStage.lastOrNull { it.kind == ProcessLogKind.CHECK }?.on
            ProcessNext(ProcessStep.CHECK, st.check ?: "Check it", if (last == null || last < from) from else IsoDates.plusDays(last, every))
        }
        val move = st.maxDays?.let { max ->
            val last = p.stage == p.stages.lastIndex
            ProcessNext(
                if (last) ProcessStep.FINISH else ProcessStep.ADVANCE,
                st.action ?: if (last) "Finish it" else "Move it on to ${p.stages[p.stage + 1].name.lowercase()}",
                IsoDates.plusDays(since, if (check != null) max else st.minDays),
            )
        }
        val order = listOf(ProcessStep.FEED, ProcessStep.ADVANCE, ProcessStep.FINISH, ProcessStep.CHECK)
        return listOfNotNull(feed, move, check).minWithOrNull(compareBy<ProcessNext> { it.on }.thenBy { order.indexOf(it.step) })
    }

    /** [p] with [Process.next] worked out again. */
    fun withNext(p: Process): Process = p.copy(next = nextFor(p))

    /**
     * A new batch of [spec] (resolved through its template) as an inventory
     * item: started [on], in its first stage's place (the counter unless the
     * stage says), dated [on].
     */
    fun start(
        spec: ProcessSpec,
        id: String,
        name: String,
        on: IsoDate,
        quantity: Quantity? = null,
        vessel: String? = null,
        notes: String? = null,
        recipeId: String? = null,
        location: StorageLocation? = null,
    ): InventoryItem {
        requireIsoDate(on)
        val r = ProcessTemplates.resolve(spec)
        val process = Process(
            kind = r.kind!!, started = on, stages = r.stages, vessel = vessel?.trim()?.ifEmpty { null }, notes = notes?.trim()?.ifEmpty { null },
            templateId = r.template, recipeId = recipeId, keepDays = r.keepDays, finishLocation = r.finishLocation,
        )
        return InventoryItem(
            id = id, name = name.trim().ifEmpty { process.kind.replaceFirstChar { it.uppercase() } }, quantity = quantity,
            location = location ?: r.stages.first().location ?: StorageLocation.OTHER, added = on, process = withNext(process),
        )
    }

    /** Where [item]'s process is on [today]. Null for an item that isn't being made. */
    fun status(item: InventoryItem, today: IsoDate): ProcessStatus? {
        val p = item.process ?: return null
        val st = p.current
        val day = p.dayOfStage(today)
        val next = if (p.active) p.next ?: nextFor(p) else null
        return ProcessStatus(
            item.id, item.name, p.kind, st.name, p.stage, p.stages.size, day, st.minDays, st.maxDays, item.location,
            next, next?.let { IsoDates.daysBetween(it.on, today) },
            readyToMoveOn = p.active && st.maxDays != null && day >= st.minDays,
            pastLongest = p.active && st.maxDays != null && day > st.maxDays,
            nextStage = p.stages.getOrNull(p.stage + 1)?.name,
            lastLog = p.log.lastOrNull(), vessel = p.vessel, ongoing = p.ongoing, finished = p.finished,
        )
    }

    /** Batches being made, those needing something soonest first. With [includeFinished], finished ones still in the inventory too. */
    fun list(items: List<InventoryItem>, today: IsoDate, includeFinished: Boolean = false): List<ProcessStatus> =
        items.filter { it.process != null && (includeFinished || it.processActive) }.mapNotNull { status(it, today) }
            .sortedWith(compareBy<ProcessStatus, String?>(nullsLast()) { it.next?.on }.thenBy { it.name.lowercase() })

    /**
     * What needs doing today (or within [withinDays]): a ferment due to be
     * tasted, a starter to feed, a batch ready to bottle or past its longest
     * time. Most overdue first.
     */
    fun attention(items: List<InventoryItem>, today: IsoDate, withinDays: Int = 0): List<ProcessStatus> {
        val until = IsoDates.plusDays(today, withinDays.coerceAtLeast(0))
        return list(items, today).filter { st -> st.next?.on?.let { it <= until } == true || st.pastLongest }
    }
}
