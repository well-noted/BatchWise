package io.github.wellnoted.batchwise.server

import io.github.wellnoted.batchwise.core.export.MealsCsv
import io.github.wellnoted.batchwise.core.export.MealsExport
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.requireIsoDate
import io.github.wellnoted.batchwise.core.state.inScope
import io.github.wellnoted.batchwise.core.units.UnitSystem

/** The longest range one export covers, so a request can't ask for years of meals at once. */
private const val MAX_EXPORT_DAYS = 366

/**
 * The meals and ingredients for [from]..[to] as flat CSV tables (core [MealsCsv]), for the household at home or
 * one trip's party ([scope], as for [plan] and [shoppingList]). Portions are the ones the Day and Week screens show,
 * calorie balancing included. Read-only.
 */
fun BatchWiseService.exportMeals(from: IsoDate, to: IsoDate, scope: PlanScope = PlanScope.Home, system: UnitSystem = UnitSystem.US): MealsExport {
    requireIsoDate(from); requireIsoDate(to)
    require(from <= to) { "from is after to" }
    require(IsoDates.daysBetween(from, to) < MAX_EXPORT_DAYS) { "at most $MAX_EXPORT_DAYS days at a time" }
    val s = snapshot
    val recipes = s.library.recipes.associateBy { it.id }
    val inventory = s.data.inventory.associateBy { it.id }
    return MealsCsv.build(
        s.data.household, s.data.plan, scope, from, to,
        // Portions are worked out against the meals this scope sees, so the household's meals never share a plate with a trip's.
        plateCalculator(s.inScope(scope)), recipes::get, system,
        eaten = s.data.eaten.groupBy({ it.entryId }, { it.personId }).mapValues { it.value.toSet() },
        leftoverName = { id -> inventory[id]?.name },
    )
}

/** When the export was made, in the household's own time, for the workbook's Info sheet ("2026-11-08 10:30"). */
fun BatchWiseService.exportedOn(): String = nowMinute().replace('T', ' ')

/** The formatted workbook (xlsx) for the same export: its bytes and the name to save it under. */
fun BatchWiseService.exportWorkbook(from: IsoDate, to: IsoDate, scope: PlanScope = PlanScope.Home, system: UnitSystem = UnitSystem.US): Pair<String, ByteArray> {
    val export = exportMeals(from, to, scope, system)
    return export.workbookName() to export.workbook(exportedOn())
}

/** "us" (the default, ounces and fluid ounces) or "metric" (grams and millilitres). */
fun parseUnitSystem(text: String?): UnitSystem = when (text?.trim()?.lowercase()) {
    null, "", "us", "imperial" -> UnitSystem.US
    "metric" -> UnitSystem.METRIC
    else -> throw IllegalArgumentException("units is us or metric")
}
