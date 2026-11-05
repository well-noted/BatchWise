package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.inventory.IsoDateTime
import io.github.wellnoted.batchwise.core.inventory.ThawStep
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

/**
 * The notifications panel: what the kitchen wants from you, worked out fresh
 * from the household's data each time.
 *
 * - **Addressed is household-wide.** A notice exists only while there's
 *   something to do, so once anyone does it (moves the container to the
 *   fridge, tastes the kimchi, answers the check, names the item) the change
 *   syncs and the notice is gone from every phone.
 * - **Read is per person.** Each phone keeps its own read marks, so a notice
 *   stays unread for anyone who hasn't seen it yet.
 * - **Some notices are personal.** A thaw for someone's own container is
 *   theirs ([Notice.personId]); it shows on their phone, and on the main
 *   cook's with "Show everyone's leftovers" on ([Kitchen.visible]). Batches,
 *   checks, things to name and frozen ingredients are the household's.
 *
 * Each notice's id changes when the situation does, so a new thaw or a new
 * check comes back unread.
 */
object Inbox {
    private const val META_READ = "inbox_read"
    private const val META_DISMISSED = "inbox_dismissed"

    enum class Kind { THAW, BATCH, PREP, CHECK, NAME, PROPOSAL, CALORIES }

    /** Where tapping a notice goes, and what to highlight there. */
    sealed interface Target {
        /** A row in the Kitchen; with [check], its sheet opens on the check question. */
        data class KitchenItem(val itemId: String, val check: Boolean = false) : Target
        data class Prepped(val itemId: String) : Target
        data class Batch(val itemId: String) : Target
        data class NameThis(val name: String) : Target
        /** The Proposals screen, with [id]'s card. */
        data class Proposal(val id: String) : Target
        /** A person's profile, with "Work out my calories" open. */
        data class Calories(val personId: String) : Target

        /** The sheet for starting prep ahead of a meal (cooking beans). */
        data class Prep(val item: io.github.wellnoted.batchwise.core.inventory.UpcomingPrepItem) : Target
    }

    /**
     * [personId] is whose it is, for a personal notice; null for the household's.
     * A [dismissable] notice can be put away on this phone without doing it.
     */
    data class Notice(
        val id: String, val kind: Kind, val title: String, val body: String, val target: Target,
        val personId: String? = null, val personName: String? = null, val dismissable: Boolean = false,
    )

    /** One line of the panel: a notice on its own, or several of a kind gathered under one parent. */
    sealed interface Entry {
        data class Single(val notice: Notice) : Entry
        /** [children] sit beneath [title]; each child's title is just the item, without the parent's prefix. */
        data class Group(val id: String, val kind: Kind, val title: String, val children: List<Notice>) : Entry
    }

    /** Prefix [Kind.CHECK] titles carry, which the parent group supplies instead. */
    const val CHECK_PREFIX = "Quick check: "

    /**
     * Gathers the quick checks under one "Quick check" parent, placed where the first of them was, so the
     * panel shows the question once and the items beneath it. Everything else stays as it was.
     */
    fun grouped(notices: List<Notice>): List<Entry> {
        val checks = notices.filter { it.kind == Kind.CHECK }
        if (checks.isEmpty()) return notices.map { Entry.Single(it) }
        val out = mutableListOf<Entry>()
        var placed = false
        for (n in notices) {
            if (n.kind != Kind.CHECK) out += Entry.Single(n)
            else if (!placed) {
                placed = true
                out += Entry.Group("check-group", Kind.CHECK, "Quick check", checks.map { it.copy(title = it.title.removePrefix(CHECK_PREFIX)) })
            }
        }
        return out
    }

    fun notices(store: Store, catalog: FoodCatalog, today: IsoDate, now: IsoDateTime = Thaw.now()): List<Notice> {
        val out = mutableListOf<Notice>()
        val items = store.inventory().associateBy { it.id }
        val household = store.household()

        // Take out tonight.
        runCatching { Thaw.tonight(Thaw.load(store, catalog, today, io.github.wellnoted.batchwise.core.household.IsoDates.plusDays(today, 7), now), today) }
            .getOrDefault(emptyList()).forEach { s ->
                val item = items[s.itemId]
                val leftover = item?.isLeftover == true
                val owner = item?.personId?.takeIf { leftover }
                out += Notice(
                    "thaw:${s.itemId}:${s.moveBy.take(10)}", Kind.THAW,
                    "Take out tonight: ${item?.recipeId?.let(store::recipe)?.title ?: s.name}", thawBody(s, today),
                    if (leftover) Target.Prepped(s.itemId) else Target.KitchenItem(s.itemId),
                    owner, owner?.let { household?.person(it)?.name ?: it },
                )
            }

        // Ferments and starters with something due.
        Batches.attention(store, today).forEach { s ->
            val what = if (s.pastLongest) "past" else "${s.next?.step}:${s.next?.on}"
            out += Notice(
                "batch:${s.itemId}:$what", Kind.BATCH, "${s.name} needs attention",
                (if (s.pastLongest) "Past its longest time in ${s.stage.lowercase()}" else s.next?.action ?: "Check it") + " · ${s.stage}, day ${s.day}",
                Target.Batch(s.itemId),
            )
        }

        // Prep to start ahead of a planned meal (soaking beans), when the household cooks its own.
        runCatching { PrepWarnings.items(store, catalog, now) }.getOrDefault(emptyList()).forEach { p ->
            val system = io.github.wellnoted.batchwise.ui.WeightUnits.of(store).let { if (it == io.github.wellnoted.batchwise.ui.WeightUnits.GRAMS) io.github.wellnoted.batchwise.core.units.UnitSystem.METRIC else io.github.wellnoted.batchwise.core.units.UnitSystem.US }
            out += Notice(
                "prep:${p.beanType}:${p.mealDate}:${p.occasionId}", Kind.PREP,
                (if (p.soak) "Soak ${p.beanLabel}" else "Cook ${p.beanLabel}") + " before ${p.forRecipeTitle}",
                prepBody(p, today, system), Target.Prep(p),
            )
        }

        // The inventory check's questions.
        KitchenCheck.questions(store, catalog, today).forEach { q ->
            out += Notice("check:${q.itemId}:${q.reason}", Kind.CHECK, "Quick check: ${q.name}", q.question, Target.KitchenItem(q.itemId, check = true))
        }

        // Changes an agent proposed through the server, waiting for a person (as of the last sync).
        SyncClient.pending(store).forEach { p ->
            out += Notice("proposal:${p.id}", Kind.PROPOSAL, "Waiting for your approval", "${p.summary} · from ${p.actorName}", Target.Proposal(p.id))
        }

        // Eating well over target for most of two weeks: the target may be too low (this phone's person only, once a month at most).
        household?.let { h -> ThisPhone.personId(store, h)?.let(h::person) }?.let { p ->
            val r = runCatching { Balance.forPerson(store, catalog, p.id, today, household = household) }.getOrNull()
            val over = r?.takeIf { it.runningOver }?.recentAverageOver
            if (over != null) out += Notice(
                "calories:${p.id}:${today.take(7)}", Kind.CALORIES, "Your calories may be set too low",
                "You've had about ${kotlin.math.round(over).toInt()} kcal a day more than your target on most days for two weeks. Working it out again from your height, weight and activity can help.",
                Target.Calories(p.id), p.id, p.name, dismissable = true,
            )
        }

        // Things with no food yet, one notice per name.
        store.inventory().filter { it.foodId == null && !it.isLeftover && !it.processActive }
            .groupBy { IngredientMatcher.normalizeName(it.name) }.values.forEach { same ->
                val name = same.first().name
                out += Notice("name:${IngredientMatcher.normalizeName(name)}", Kind.NAME, "Name this: $name", "Say what it is, so shopping lists and recipes count it.", Target.NameThis(name))
            }
        val dismissed = dismissed(store)
        return out.filter { it.id !in dismissed }
    }

    private fun dismissed(store: Store): Set<String> =
        store.meta(META_DISMISSED)?.let { runCatching { AppJson.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull() }.orEmpty().toSet()

    /** Puts a [Notice.dismissable] notice away on this phone. A new one (another month, say) has a new id and shows again. */
    fun dismiss(store: Store, id: String) {
        store.setMeta(META_DISMISSED, AppJson.encodeToString(ListSerializer(String.serializer()), (dismissed(store) + id).sorted().takeLast(50)))
    }

    /** "Start by tonight 9 pm · 1 lb dry, about 2.3 lb cooked · for Thursday's dinner". */
    fun prepBody(p: io.github.wellnoted.batchwise.core.inventory.UpcomingPrepItem, today: IsoDate, system: io.github.wellnoted.batchwise.core.units.UnitSystem): String {
        val w = io.github.wellnoted.batchwise.core.inventory.Beans::weightText
        val start = if (p.status == io.github.wellnoted.batchwise.core.inventory.PrepStatus.OVERDUE) "Start now: it was due ${dayWord(p.startBy.take(10), today).removeSuffix("'s")} ${clock(p.startBy)}"
        else "Start by ${dayWord(p.startBy.take(10), today).removeSuffix("'s")} ${clock(p.startBy)}"
        return "$start · ${w(p.dryGrams, system)} dry makes about ${w(p.neededCookedGrams, system)} · for ${dayWord(p.mealDate, today)} ${p.occasionId}" +
            (if (p.alsoFor.isNotEmpty()) " and ${p.alsoFor.size} more" else "")
    }

    /** "2 of 7 containers into the fridge by 8 pm, for tomorrow's dinner". */
    private fun thawBody(s: ThawStep, today: IsoDate): String {
        val first = s.meals.firstOrNull()
        val amount = if (s.amount == "all of it") "" else "${s.amount} "
        return when (s.status) {
            "too_late" -> s.quickThaw ?: "Too late to thaw in the fridge"
            else -> amount.replaceFirstChar { it.uppercase() } + (if (amount.isEmpty()) "Into" else "into") + " the ${s.to.name.lowercase()} by ${clock(s.moveBy)}" +
                (first?.let { ", for ${dayWord(it.date, today)} ${it.occasionId}" } ?: "")
        }
    }

    private fun clock(t: IsoDateTime): String {
        val h = t.substring(11, 13).toInt()
        val m = t.substring(14, 16)
        return "${if (h % 12 == 0) 12 else h % 12}${if (m != "00") ":$m" else ""} ${if (h < 12) "am" else "pm"}"
    }

    private fun dayWord(date: IsoDate, today: IsoDate): String {
        val d = java.time.LocalDate.parse(date)
        val t = java.time.LocalDate.parse(today)
        return when (d) {
            t -> "today's"
            t.plusDays(1) -> "tomorrow's"
            else -> d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()) + "'s"
        }
    }

    fun read(store: Store): Set<String> =
        store.meta(META_READ)?.let { runCatching { AppJson.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull() }.orEmpty().toSet()

    /** Marks [ids] read. Ids of notices that no longer exist are dropped, so the list stays small. */
    fun markRead(store: Store, ids: Collection<String>, current: Collection<String>) {
        val keep = (read(store) + ids).filter { it in current }
        store.setMeta(META_READ, AppJson.encodeToString(ListSerializer(String.serializer()), keep.sorted()))
    }

    fun unreadCount(store: Store, catalog: FoodCatalog, today: IsoDate): Int {
        val r = read(store)
        return notices(store, catalog, today).count { it.id !in r }
    }
}
