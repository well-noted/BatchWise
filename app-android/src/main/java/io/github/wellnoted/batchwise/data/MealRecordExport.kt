package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.food.FoodCatalog
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.record.MealRecord
import io.github.wellnoted.batchwise.core.record.MealRecords
import io.github.wellnoted.batchwise.core.state.EatenMark
import java.io.File
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

/**
 * "Export my meals": what one person had over a range, in the meal record
 * format (docs/meal-record-format.md), written to a file to share.
 *
 * Drinks on the plan aren't kept on the phone yet, so a phone's record has
 * meals only; the server's export_meal_record has drinks too.
 */
object MealRecordExport {
    /** The person a record is for by default: this phone's, else the first member. */
    fun defaultPerson(store: Store, household: Household? = store.household()): String? =
        ThisPhone.personId(store, household) ?: household?.people?.firstOrNull { it.kind == io.github.wellnoted.batchwise.core.people.PersonKind.MEMBER }?.id

    fun build(
        store: Store,
        catalog: FoodCatalog,
        personId: String,
        from: IsoDate,
        to: IsoDate,
        today: IsoDate = LocalDate.now().toString(),
        generatedAt: String = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString(),
    ): MealRecord {
        val household = store.household() ?: Household()
        val plan = store.planEntries(from, to)
        val dates = plan.associate { it.id to it.date }
        val eaten = store.eaten(from, to).mapNotNull { (entryId, pid) -> dates[entryId]?.let { EatenMark(entryId, pid, it) } }
        return MealRecords.build(
            personId, from, to, today, household, plan, eaten,
            drinks = emptyList(), drinkCounts = emptyList(), inventory = store.inventory(),
            recipes = store::recipe, catalog = catalog, generatedAt = generatedAt, water = store.water(from, to),
        )
    }

    /** "meals-sam-2026-09-27-to-2026-10-26.json", safe as a file name. */
    fun fileName(record: MealRecord): String {
        val who = record.person.name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { record.person.id.replace(Regex("[^A-Za-z0-9]+"), "-") }
        return "meals-$who-${record.from}-to-${record.to}.json"
    }

    /** Writes [record] into [dir] (made if needed), replacing an earlier export of the same range. */
    fun write(dir: File, record: MealRecord): File {
        dir.mkdirs()
        return File(dir, fileName(record)).apply { writeText(MealRecords.toJson(record)) }
    }
}
