package io.github.wellnoted.batchwise.core.export

import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.units.UnitSystem
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.round

/** Which table of the export. */
enum class ExportSheet(val key: String, val title: String) {
    /** One row per meal and person: what was planned, the calories, whether it's cooked or eaten. */
    MEALS("meals", "Meals"),

    /** One row per meal, person and ingredient: what each person's portion needs. */
    INGREDIENTS("ingredients", "Ingredients"),

    /** One row per ingredient: the plan's total need, like a shopping list before anything at home is taken off. */
    TOTALS("totals", "Totals");

    companion object {
        fun parse(text: String?): ExportSheet? = entries.firstOrNull { it.key.equals(text?.trim(), ignoreCase = true) }
    }
}

/** The three CSV tables for a date range, each a complete file (UTF-8 BOM first so Excel reads accents), and the data they came from. */
class MealsExport(val from: IsoDate, val to: IsoDate, val scopeLabel: String, val meals: String, val ingredients: String, val totals: String, val data: MealsData) {
    fun sheet(s: ExportSheet): String = when (s) {
        ExportSheet.MEALS -> meals
        ExportSheet.INGREDIENTS -> ingredients
        ExportSheet.TOTALS -> totals
    }

    /** A file name for [s], e.g. "batchwise-meals-2026-11-09-to-2026-11-15.csv", with the trip's party in it for a trip. */
    fun fileName(s: ExportSheet): String = MealsCsv.fileName(s, from, to, scopeLabel)

    /** The workbook (xlsx) with every table formatted, exported at [exportedOn] (shown on its Info sheet). */
    fun workbook(exportedOn: String): ByteArray = MealsWorkbook.build(data, exportedOn).toBytes()

    /** "batchwise-meals-2026-11-09-to-2026-11-15.xlsx". */
    fun workbookName(): String = MealsWorkbook.fileName(from, to, scopeLabel)
}

/**
 * Meals and ingredients as flat CSV tables for a spreadsheet, with the numbers the Day and Week screens and the
 * shopping list show: portions come from [PlanCalculator], and the people and meals follow [PlanScope]
 * (the household without anyone who is away, or one trip's own party and meals). Pure text building, shared by
 * the phone, the browser and the server. The formatted workbook is [MealsWorkbook]; CSV is for people who want plain text.
 *
 * Amounts follow [UnitSystem]: ounces and fluid ounces for US, grams and millilitres for metric, with spoons, cups
 * and counts as written. Rows with an amount also have a `grams` column, always in grams, so a sheet can add
 * rows up whichever system is shown. Dates are ISO. Text a spreadsheet would read as a formula is defused.
 */
object MealsCsv {
    const val BOM = "﻿"

    private val MEALS_HEADER = listOf("date", "occasion", "meal", "recipe_id", "person", "kcal", "protein_g", "carbs_g", "fat_g", "servings", "cooked_on", "eaten", "note")
    private val INGREDIENTS_HEADER = listOf("date", "occasion", "meal", "recipe_id", "person", "ingredient", "prep", "amount", "unit", "grams")
    private val TOTALS_HEADER = listOf("ingredient", "amount", "unit", "grams", "meals", "note")

    /** The CSV export for [from]..[to] as [scope] sees it; see [MealsData.collect] for the inputs. */
    fun build(
        household: Household,
        plan: List<PlanEntry>,
        scope: PlanScope,
        from: IsoDate,
        to: IsoDate,
        calc: PlanCalculator,
        recipe: (String) -> Recipe?,
        system: UnitSystem = UnitSystem.US,
        eaten: Map<String, Set<String>> = emptyMap(),
        leftoverName: (String) -> String? = { null },
    ): MealsExport = fromData(MealsData.collect(household, plan, scope, from, to, calc, recipe, system, eaten, leftoverName))

    fun fromData(d: MealsData): MealsExport {
        val meals = StringBuilder(BOM).row(MEALS_HEADER)
        d.meals.forEach { m ->
            val n = m.nutrients
            meals.row(
                listOf(
                    text(m.date), text(m.occasionId), text(m.meal), text(m.recipeId), text(m.person),
                    n?.let { num(it.kcal, 0) }.orEmpty(), n?.let { num(it.proteinG, 1) }.orEmpty(),
                    n?.let { num(it.carbsTotalG, 1) }.orEmpty(), n?.let { num(it.fatG, 1) }.orEmpty(),
                    num(m.servings, 2), text(m.cookedOn.orEmpty()), if (m.eaten) "yes" else "no", text(m.note.orEmpty()),
                ),
            )
        }
        val ingredients = StringBuilder(BOM).row(INGREDIENTS_HEADER)
        d.lines.forEach { l ->
            val shown = l.quantity?.let { shown(it, d.system) }
            ingredients.row(
                listOf(
                    text(l.date), text(l.occasionId), text(l.meal), text(l.recipeId), text(l.person), text(l.ingredient), text(l.prep.orEmpty()),
                    shown?.let { num(it.first, 2) }.orEmpty(), shown?.second.orEmpty(), l.grams?.let { num(it, 1) }.orEmpty(),
                ),
            )
        }
        val totals = StringBuilder(BOM).row(TOTALS_HEADER)
        Amounts.totals(d.lines, d.system).forEach { t ->
            if (t.amounts.isEmpty()) totals.row(listOf(text(t.ingredient), "", "", "", t.meals.toString(), text(t.note)))
            else t.amounts.forEach { a ->
                totals.row(listOf(text(t.ingredient), num(a.amount, 2), a.unit, a.grams?.let { num(it, 1) }.orEmpty(), t.meals.toString(), text(t.note)))
            }
        }
        return MealsExport(d.from, d.to, d.scopeLabel, meals.toString(), ingredients.toString(), totals.toString(), d)
    }

    /** "batchwise-meals-2026-11-09-to-2026-11-15.csv", with the trip's party in it for a trip; one day is just that day. */
    fun fileName(sheet: ExportSheet, from: IsoDate, to: IsoDate, scopeLabel: String): String = baseName(sheet.key, from, to, scopeLabel) + ".csv"

    internal fun baseName(what: String, from: IsoDate, to: IsoDate, scopeLabel: String): String {
        val who = if (scopeLabel.isBlank()) "" else "-" + slug(scopeLabel)
        val days = if (from == to) from else "$from-to-$to"
        return "batchwise-$what$who-$days"
    }

    /** What the export is for: empty for the household, else the trip's party ("trip Ande and Bea with 1 guest"). */
    fun scopeLabel(household: Household, scope: PlanScope): String = when (scope) {
        PlanScope.Home -> ""
        is PlanScope.OnTrip -> Trips.trip(household, scope.tripId)?.let { "trip " + Trips.label(it) } ?: "trip ${scope.tripId}"
    }

    // ---- CSV text ----

    /** A text field: quoted when it holds a comma, quote or line break, with a leading apostrophe when a spreadsheet would read it as a formula. */
    fun text(value: String): String {
        val safe = if (value.isNotEmpty() && value[0] in FORMULA_STARTS) "'$value" else value
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    /** A number as plain decimals (no exponent, no thousands separator) with at most [decimals] places. */
    fun num(value: Double, decimals: Int): String {
        if (!value.isFinite()) return ""
        val k = 10.0.pow(decimals)
        val r = round(value * k) / k
        if (r == r.toLong().toDouble()) return r.toLong().toString()
        val a = abs(r)
        val whole = a.toLong()
        val frac = round((a - whole) * k).toLong().toString().padStart(decimals, '0').trimEnd('0')
        return (if (r < 0) "-" else "") + whole + (if (frac.isEmpty()) "" else ".$frac")
    }

    private val FORMULA_STARTS = charArrayOf('=', '+', '-', '@', '\t', '\r')

    private fun StringBuilder.row(fields: List<String>): StringBuilder = append(fields.joinToString(",")).append("\r\n")

    // ---- Amounts ----

    /** [q] as a spreadsheet shows it in [system]: US weights in oz and volumes in fl oz, metric in g and ml; the rest as written. */
    fun shown(q: Quantity, system: UnitSystem): Pair<Double, String> {
        val base = q.amount * q.unit.toBase
        return when {
            q.unit.dimension == Dimension.MASS -> if (system == UnitSystem.US) base / MeasureUnit.OZ.toBase to "oz" else base to "g"
            q.unit == MeasureUnit.ML || q.unit == MeasureUnit.L || q.unit == MeasureUnit.FL_OZ ->
                if (system == UnitSystem.US) base / MeasureUnit.FL_OZ.toBase to "fl oz" else base to "ml"
            else -> q.amount to q.unit.symbol
        }
    }

    private fun slug(text: String) = text.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
}
