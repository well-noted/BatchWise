package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.inventory.BeanPrep
import io.github.wellnoted.batchwise.core.inventory.Beans
import io.github.wellnoted.batchwise.core.inventory.PrepStatus
import io.github.wellnoted.batchwise.core.inventory.ThawStep
import io.github.wellnoted.batchwise.core.inventory.UpcomingPrep
import io.github.wellnoted.batchwise.core.inventory.UpcomingPrepItem
import io.github.wellnoted.batchwise.core.matching.IngredientMatcher
import io.github.wellnoted.batchwise.core.units.UnitSystem
import io.github.wellnoted.batchwise.server.auth.Principal
import io.github.wellnoted.batchwise.server.store.ProposalStatus
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

// The browser's Inbox: what the kitchen wants from someone, worked out fresh each time, in the phone's order
// (app-android data/Inbox.kt builds the same list on the phone). A notice exists only while there's something
// to do, so once anyone does it the notice is gone everywhere. Read marks belong to each browser.

/**
 * One notice. [id] changes when the situation does (a new thaw time, a new check), so it comes back unread.
 * [itemId] is the inventory item it's about, [proposalId] the proposal; [personId] is set for a personal one
 * (someone's own leftover). [count] and [to] are what a thaw moves.
 */
@Serializable
data class InboxNotice(
    val id: String,
    /** thaw, batch, prep, check, proposal or name. */
    val kind: String,
    val title: String,
    val body: String,
    val itemId: String? = null,
    val proposalId: String? = null,
    val personId: String? = null,
    val personName: String? = null,
    /** For a thaw: where it goes and how many (null: all of it). */
    val to: String? = null,
    val count: Double? = null,
    /** For a thaw: past the point it can thaw in the fridge in time. */
    val urgent: Boolean = false,
)

fun BatchWiseService.inbox(p: Principal): List<InboxNotice> {
    val out = mutableListOf<InboxNotice>()
    val s = snapshot
    val today = today()
    val now = nowMinute()
    val items = s.data.inventory.associateBy { it.id }
    val household = s.data.household

    // Take out tonight.
    runCatching { thawPlan(p, today, IsoDates.plusDays(today, 7), now) }.getOrNull()?.steps
        ?.filter { it.status != "planned" || it.moveBy.take(10) <= today }
        ?.forEach { step ->
            val item = items[step.itemId]
            val owner = item?.personId?.takeIf { item.isLeftover }
            out += InboxNotice(
                "thaw:${step.itemId}:${step.moveBy.take(10)}", "thaw",
                "Take out tonight: ${item?.recipeId?.let { id -> s.library.recipes.firstOrNull { it.id == id }?.title } ?: step.name}",
                thawBody(step, today), itemId = step.itemId,
                personId = owner, personName = owner?.let { household.person(it)?.name ?: it },
                to = step.to.name.lowercase(), count = step.count, urgent = step.status == "too_late",
            )
        }

    // Ferments and starters with something due.
    runCatching { processAttention(p) }.getOrDefault(emptyList()).forEach { b ->
        val what = if (b.pastLongest) "past" else "${b.next?.step}:${b.next?.on}"
        out += InboxNotice(
            "batch:${b.itemId}:$what", "batch", "${b.name} needs attention",
            (if (b.pastLongest) "Past its longest time in ${b.stage.lowercase()}" else b.next?.action ?: "Check it") + " · ${b.stage}, day ${b.day}",
            itemId = b.itemId,
        )
    }

    // Prep to start ahead of a planned meal (soaking beans), when the household cooks its own.
    runCatching { prepItems(now) }.getOrDefault(emptyList()).forEach { item ->
        out += InboxNotice(
            "prep:${item.beanType}:${item.mealDate}:${item.occasionId}", "prep",
            (if (item.soak) "Soak ${item.beanLabel}" else "Cook ${item.beanLabel}") + " before ${item.forRecipeTitle}",
            // Weight units are a phone setting; the server writes US units, as upcoming_prep does by default.
            prepBody(item, today, UnitSystem.US),
            urgent = item.status == PrepStatus.OVERDUE,
        )
    }

    // The inventory check's questions.
    inventoryCheck().forEach { q ->
        out += InboxNotice("check:${q.itemId}:${q.reason}", "check", "Quick check: ${q.name}", q.question, itemId = q.itemId)
    }

    // Changes an assistant proposed, waiting for a person.
    if (p.admin) store.proposals.filter { it.status == ProposalStatus.PENDING }.forEach { pr ->
        out += InboxNotice("proposal:${pr.id}", "proposal", "Waiting for your approval", "${pr.summary} · from ${pr.actorName}", proposalId = pr.id)
    }

    // Things with no food yet, one notice per name.
    s.data.inventory.filter { it.foodId == null && !it.isLeftover && !it.processActive }
        .groupBy { IngredientMatcher.normalizeName(it.name) }.forEach { (key, same) ->
            val name = same.first().name
            out += InboxNotice("name:$key", "name", "Name this: $name", "Say what it is, so shopping lists and recipes count it.", itemId = same.first().id)
        }
    return out
}

/** The same prep the `upcoming_prep` tool lists, for the next week, as of [now]. */
private fun BatchWiseService.prepItems(now: String): List<UpcomingPrepItem> {
    val s = snapshot
    if (!s.data.household.homemadeBeans) return emptyList()
    val from = now.take(10)
    val entries = plan(from, IsoDates.plusDays(from, 7)).filter { it.source is MealSource.FromRecipe && it.cookedOn == null }
    val catalog = catalog(s)
    val needs = UpcomingPrep.needs(
        entries, calculator(s).demands(entries),
        recipeIdOf = { (it.source as MealSource.FromRecipe).recipeId },
        recipeTitle = { id -> s.library.recipes.firstOrNull { it.id == id }?.title },
        catalog = catalog,
        recipeMinutes = { id -> s.library.recipes.firstOrNull { it.id == id }?.prepMinutes },
    )
    return UpcomingPrep.compute(needs, UpcomingPrep.stock(s.data.inventory, s.data.ingredientMatches, catalog), now, homemade = true, daysAhead = 7, releaseMinutes = BeanPrep.DEFAULT_RELEASE_MINUTES)
}

/** "Start by tonight 9 pm · 1 lb dry makes about 2.3 lb · for Thursday's dinner". */
internal fun prepBody(p: UpcomingPrepItem, today: IsoDate, system: UnitSystem): String {
    val start = if (p.status == PrepStatus.OVERDUE) "Start now: it was due ${dayWord(p.startBy.take(10), today).removeSuffix("'s")} ${clock(p.startBy)}"
    else "Start by ${dayWord(p.startBy.take(10), today).removeSuffix("'s")} ${clock(p.startBy)}"
    return "$start · ${Beans.weightText(p.dryGrams, system)} dry makes about ${Beans.weightText(p.neededCookedGrams, system)} · for ${dayWord(p.mealDate, today)} ${p.occasionId}" +
        (if (p.alsoFor.isNotEmpty()) " and ${p.alsoFor.size} more" else "")
}

/** "2 of 7 containers into the fridge by 8 pm, for tomorrow's dinner". */
internal fun thawBody(s: ThawStep, today: IsoDate): String {
    val first = s.meals.firstOrNull()
    val amount = if (s.amount == "all of it") "" else "${s.amount} "
    return when (s.status) {
        "too_late" -> s.quickThaw ?: "Too late to thaw in the fridge"
        else -> amount.replaceFirstChar { it.uppercase() } + (if (amount.isEmpty()) "Into" else "into") + " the ${s.to.name.lowercase()} by ${clock(s.moveBy)}" +
            (first?.let { ", for ${dayWord(it.date, today)} ${it.occasionId}" } ?: "")
    }
}

private fun clock(t: String): String {
    val h = t.substring(11, 13).toInt()
    val m = t.substring(14, 16)
    return "${if (h % 12 == 0) 12 else h % 12}${if (m != "00") ":$m" else ""} ${if (h < 12) "am" else "pm"}"
}

private fun dayWord(date: IsoDate, today: IsoDate): String {
    val d = LocalDate.parse(date)
    val t = LocalDate.parse(today)
    return when (d) {
        t -> "today's"
        t.plusDays(1) -> "tomorrow's"
        else -> d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH) + "'s"
    }
}
