package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import kotlinx.serialization.Serializable

/** An occasion as a day shows it: its id and name, in the day template's order. */
@Serializable
data class OccasionView(val id: String, val label: String)

/** One planned meal, with each person's portion worked out as the phone's Day screen shows it. */
@Serializable
data class MealView(
    val entryId: String,
    val occasionId: String,
    /** recipe, leftover, external or skip. */
    val kind: String,
    val title: String,
    val recipeId: String? = null,
    /** SHA-256 of the recipe's photo, for `/api/images/{sha256}`. */
    val image: String? = null,
    val people: List<String>,
    val eatenBy: List<String> = emptyList(),
    val cookedOn: String? = null,
    val note: String? = null,
    /** Each person's portion (recipe meals). */
    val portions: List<PortionView> = emptyList(),
    /** An outside meal's estimate, for everyone at it. */
    val kcal: Double? = null,
    val weight: Double = 1.0,
)

/** One person's day: what's planned against their target. */
@Serializable
data class PersonDayView(
    val personId: String,
    val name: String,
    val targetKcal: Double?,
    val plannedKcal: Double,
    val eatenKcal: Double,
    val proteinG: Double,
    val carbsG: Double,
    val fatG: Double,
    /** Their day template's occasions, so empty slots can be shown. */
    val occasions: List<OccasionView>,
)

@Serializable
data class PlanDayView(val date: String, val meals: List<MealView>, val people: List<PersonDayView>)

@Serializable
data class PlanDaysView(val from: String, val to: String, val today: String, val days: List<PlanDayView>)

private const val MAX_DAYS = 31

/**
 * The plan for [from]..[to] as the browser's Week and Day screens need it: every meal
 * with each person's portion (as `get_recipe` with people works it out, calorie
 * balancing and recorded amounts included), and each member's totals against
 * their target. [scope] picks whose plan: the household's, or one trip's. Read-only.
 */
fun BatchWiseService.planDays(from: IsoDate, to: IsoDate, scope: PlanScope = PlanScope.Home): PlanDaysView {
    requireIsoDate(from); requireIsoDate(to)
    require(from <= to) { "from is after to" }
    val dates = generateSequence(from) { IsoDates.plusDays(it, 1) }.takeWhile { it <= to }.take(MAX_DAYS + 1).toList()
    require(dates.size <= MAX_DAYS) { "at most $MAX_DAYS days at a time" }
    val s = snapshot
    val household = s.data.household
    val calc = plateCalculator(s)
    val eaten = s.data.eaten.groupBy { it.entryId }
    // The household at home (its members who aren't away), or a trip's whole party, guests included.
    val members = Trips.people(household, scope)
    val inScope = Trips.inScope(household, s.data.plan.filter { it.date in dates.first()..dates.last() }, scope).groupBy { it.date }
    val days = dates.map { date ->
        val entries = inScope[date].orEmpty()
        val meals = entries.map { e -> mealView(e, calc, eaten[e.id].orEmpty().map { it.personId }) }
        val people = members.map { person ->
            val template = household.templateFor(person.id, date)
            val target = runCatching { template.occasions.sumOf { o -> calc.targetFor(person.id, date, o.id)?.kcal ?: 0.0 } }.getOrNull()
            var planned = 0.0; var had = 0.0; var protein = 0.0; var carbs = 0.0; var fat = 0.0
            for (m in meals) {
                if (person.id !in m.people) continue
                val p = m.portions.firstOrNull { it.personId == person.id }
                val kcal = p?.kcal ?: m.kcal ?: 0.0
                planned += kcal
                if (person.id in m.eatenBy) had += kcal
                protein += p?.proteinG ?: 0.0; carbs += p?.carbsG ?: 0.0; fat += p?.fatG ?: 0.0
            }
            PersonDayView(
                person.id, person.name, target?.takeIf { it > 0 }, planned, had, protein, carbs, fat,
                template.occasions.map { OccasionView(it.id, it.label) },
            )
        }
        val order = household.dayTemplates.flatMap { it.occasions }.map { it.id }.distinct()
        PlanDayView(date, meals.sortedBy { m -> order.indexOf(m.occasionId).let { if (it < 0) Int.MAX_VALUE else it } }, people)
    }
    return PlanDaysView(from, to, today(), days)
}

private fun BatchWiseService.mealView(e: PlanEntry, calc: io.github.wellnoted.batchwise.core.household.PlanCalculator, eatenBy: List<String>): MealView {
    val people = e.attendees.map { it.personId }
    return when (val src = e.source) {
        is MealSource.FromRecipe -> {
            val recipe = snapshot.library.recipes.firstOrNull { it.id == src.recipeId }
            val portions = runCatching { calc.portions(e)?.let(::portionViews) }.getOrNull().orEmpty()
            MealView(
                e.id, e.occasionId, "recipe", recipe?.title ?: "Missing recipe", src.recipeId, snapshot.data.recipeImages[src.recipeId],
                people, eatenBy, e.cookedOn, e.note, portions, weight = e.weight,
            )
        }
        is MealSource.Leftover -> {
            val item = snapshot.data.inventory.firstOrNull { it.id == src.inventoryItemId }
            MealView(e.id, e.occasionId, "leftover", item?.name ?: "Leftovers", people = people, eatenBy = eatenBy, cookedOn = e.cookedOn, note = e.note, weight = e.weight)
        }
        is MealSource.External -> MealView(e.id, e.occasionId, "external", src.name, people = people, eatenBy = eatenBy, note = e.note, kcal = src.nutrients?.kcal, weight = e.weight)
        else -> MealView(e.id, e.occasionId, "skip", "Skipped", people = people, eatenBy = eatenBy, note = e.note)
    }
}
