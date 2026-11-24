package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanProblem
import io.github.wellnoted.batchwise.core.inventory.BatchShare
import io.github.wellnoted.batchwise.core.macros.MacroTarget
import io.github.wellnoted.batchwise.core.nutrition.Nutrients
import io.github.wellnoted.batchwise.core.people.PersonKind
import io.github.wellnoted.batchwise.core.planning.BalanceResult
import io.github.wellnoted.batchwise.core.scaling.rounded

/** One planned meal as the Day and Week screens show it. */
class EntryView(
    val entry: PlanEntry,
    val recipeId: String?,
    val title: String,
    val imagePath: String?,
    val prepMinutes: Int?,
    /** Each attendee's rounded portion, or null when the recipe can't be portioned yet. */
    val portions: Map<String, Nutrients?>,
    /**
     * True on the first day a recipe appears in the range: that's when it's
     * cooked ("Prep & Eat"). Later days eat the leftovers ("Eat").
     */
    val cookDay: Boolean,
    /**
     * An outside meal logged with its nutrition (MealSource.External), e.g. by
     * an agent from a photo. Logged meals on or before today count as eaten.
     */
    val logged: Boolean = false,
    /** A recipe that's ready to eat (kimchi from the jar): nothing to cook, so it's never on the cooking grid. */
    val readyToEat: Boolean = false,
    /** For an uneaten meal cooked into a leftover batch: each attendee's portion as a share of it (and grams once weighed). */
    val batchShares: Map<String, BatchShare> = emptyMap(),
) {
    fun kcalFor(personId: String): Int? = portions[personId]?.kcal?.let { Math.round(it).toInt() }
}

class PlanView(
    val household: Household,
    val from: IsoDate,
    val to: IsoDate,
    val entries: List<EntryView>,
    val avatars: Map<String, String>,
    val eaten: Set<Pair<String, String>>,
    val favorites: Set<String>,
    /** The member this phone belongs to ([ThisPhone]), whose day and portions come first. */
    val me: String? = null,
    /** Calorie balancing for the members who have it on: their targets and portions follow it. */
    val balances: Map<String, BalanceResult> = emptyMap(),
) {
    fun on(date: IsoDate) = entries.filter { it.entry.date == date }

    /**
     * [date]'s meals that [personId] is part of, for the Day screen's person chips. Meals shared with others stay
     * (the card shows who else is tagged); meals only others eat don't. Null shows everything.
     */
    fun onFor(date: IsoDate, personId: String?) =
        on(date).filter { personId == null || it.entry.attendees.any { a -> a.personId == personId } }

    fun avatar(personId: String): String = avatars[personId] ?: defaultAvatar(household, personId)

    /** A person's target for the whole day, from their day template and calorie balancing. */
    fun dayTarget(personId: String, date: IsoDate): MacroTarget? {
        val p = household.person(personId) ?: return null
        val t = household.templateFor(personId, date)
        val f = balances[personId]?.factor(date) ?: 1.0
        val daily = if (f == 1.0) p.dailyTarget() else p.macroProfile.target(p.dailyKcal() * f, p.body?.weightKg)
        return daily * t.kcalMultiplier
    }

    /** What a person has marked eaten on a date, summed. */
    fun eatenOn(personId: String, date: IsoDate): Nutrients = Nutrients.sum(
        on(date).filter { isEaten(it, personId) }.mapNotNull { it.portions[personId] },
    )

    /** Marked eaten on this phone, or a logged outside meal for a day that has come. */
    fun isEaten(e: EntryView, personId: String): Boolean =
        (e.entry.id to personId) in eaten || (e.logged && e.entry.date <= java.time.LocalDate.now().toString() && e.entry.attendees.any { it.personId == personId })

    /** What's planned for a person on a date, summed. */
    fun plannedOn(personId: String, date: IsoDate): Nutrients = Nutrients.sum(on(date).mapNotNull { it.portions[personId] })

    companion object {
        val AVATAR_CHOICES = io.github.wellnoted.batchwise.core.people.Avatars.CHOICES

        fun defaultAvatar(h: Household, personId: String): String = io.github.wellnoted.batchwise.core.people.Avatars.default(h, personId)

        fun build(store: Store, catalog: AppCatalog, from: IsoDate, to: IsoDate): PlanView {
            val household = store.household() ?: Household()
            // Portions on the plate follow calorie balancing for those who have it on.
            val balances = Balance.forHousehold(store, catalog, household)
            val raw = store.scopedPlanEntries(from, to)
            val inventory = store.inventory().filter { it.batch != null }
            val eatenNow = store.eaten(from, to)
            val calc = if (balances.isEmpty()) PlanCalculator(household, store::recipe, catalog, plan = raw)
            else io.github.wellnoted.batchwise.core.planning.Balancing.calculator(household, store::recipe, catalog, balances, raw)
            val firstDay = raw.groupBy { (it.source as? MealSource.FromRecipe)?.recipeId }.mapValues { (_, es) -> es.minOf { it.date } }
            val views = raw.map { e ->
                val recipeId = (e.source as? MealSource.FromRecipe)?.recipeId
                val recipe = recipeId?.let(store::recipe)
                val ep = runCatching { calc.portions(e, mutableListOf<PlanProblem>()) }.getOrNull()
                val external = (e.source as? MealSource.External)?.nutrients
                val portions = e.attendees.associate { a ->
                    a.personId to (
                        // An outside meal's nutrition is per person per serving.
                        external?.let { it * a.servings }
                            ?: ep?.portions?.firstOrNull { it.attendee.personId == a.personId }?.let { p -> p.solution.rounded(servings = p.attendee.servings, amounts = p.attendee.amounts).nutrients }
                        )
                }
                EntryView(
                    e, recipeId,
                    recipe?.title ?: (e.source as? MealSource.External)?.name ?: "Missing recipe",
                    recipeId?.let(store::imagePath), recipe?.prepMinutes, portions,
                    // Once cooked, the day it was cooked; until then, the first day it's planned in view.
                    // Made fresh: cooked on every day it's eaten. Otherwise, once cooked, the day it was cooked; until then the first day in view.
                    // Ready to eat counts as its own day too, so it never shows as a leftover.
                    cookDay = recipeId != null && (recipe?.prep?.onTheDay == true ||
                        (e.cookedOn?.let { it == e.date } ?: (firstDay[recipeId] == e.date))),
                    logged = external != null,
                    readyToEat = recipe?.prep == io.github.wellnoted.batchwise.core.recipe.PrepStyle.READY_TO_EAT,
                    batchShares = if (ep == null || inventory.isEmpty()) emptyMap() else e.attendees.mapNotNull { a ->
                        if ((e.id to a.personId) in eatenNow) return@mapNotNull null
                        val item = BatchShare.itemFor(e, a.personId, inventory) ?: return@mapNotNull null
                        BatchShare.of(ep, a.personId, item, catalog)?.let { a.personId to it }
                    }.toMap(),
                )
            }
            return PlanView(household, from, to, views, store.avatars(), store.eaten(from, to), store.favorites(), ThisPhone.personId(store, household), balances)
        }
    }
}
