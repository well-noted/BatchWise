package io.github.wellnoted.batchwise.core.export

import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.units.UnitSystem
import kotlin.math.round

/**
 * The export as a formatted workbook (xlsx) that opens clean in Excel, Google Sheets and Numbers with nothing to resize
 * or colour: a plain, tasteful style with a coloured frozen header row, filters, widths sized to the content, wrapped notes,
 * real dates ("Mon 2 Nov") and real numbers, each day's rows shaded so days are easy to scan, and landscape printing that
 * fits one page wide with the header repeated. Sheets:
 *
 * - **Meals**: one row per meal and person, with calories and macros, cooked and eaten.
 * - **Ingredients**: each meal's ingredients added up over everyone eating it, with who that is.
 * - **Per person**: the same ingredients, a row for each person's portion.
 * - **Totals**: each ingredient over the whole range in one amount (teaspoons, tablespoons and cups are added into one
 *   unit), like a shopping list before anything at home is taken off.
 * - **Info**: whose meals, which days, who, which units, when it was made.
 *
 * Amounts follow the [UnitSystem]; every grams column is always grams, so rows can be added up either way.
 */
object MealsWorkbook {
    private const val HEADER_FILL = "2F6F5E"
    private const val BAND_FILL = "EAF2EE"
    private const val TOTAL_FILL = "D5E5DD"
    private const val INK = "1F2933"
    private const val QUIET = "5B6B66"

    fun fileName(from: IsoDate, to: IsoDate, scopeLabel: String): String = MealsCsv.baseName("meals", from, to, scopeLabel) + ".xlsx"

    /** The workbook for [d], marked as made at [exportedOn] (any readable date and time, shown on the Info sheet). */
    fun build(d: MealsData, exportedOn: String): Workbook = Workbook(
        listOf(mealsSheet(d), ingredientsSheet(d), perPersonSheet(d), totalsSheet(d), infoSheet(d, exportedOn)),
    )

    // ---- Styles ----

    private fun header(align: Align = Align.LEFT) = CellStyle(bold = true, color = "FFFFFF", fill = HEADER_FILL, wrap = true, horizontal = align)

    private fun body(band: Boolean, format: NumberFormat = NumberFormat.GENERAL, wrap: Boolean = false, align: Align = Align.GENERAL, bold: Boolean = false) =
        CellStyle(bold = bold, color = INK, fill = if (band) BAND_FILL else null, format = format, wrap = wrap, horizontal = align)

    private fun h(text: String, align: Align = Align.LEFT) = Cell.Text(text, header(align))
    private fun t(text: String, band: Boolean, wrap: Boolean = false, align: Align = Align.GENERAL) = Cell.Text(text, body(band, wrap = wrap, align = align))
    private fun n(value: Double?, band: Boolean, format: NumberFormat = NumberFormat.GENERAL): Cell =
        if (value == null) Cell.Blank(body(band)) else Cell.Number(value, body(band, format))
    private fun day(date: String?, band: Boolean): Cell =
        if (date.isNullOrBlank()) Cell.Blank(body(band)) else Cell.Number(Xlsx.serialDate(date), body(band, NumberFormat.DAY, align = Align.LEFT))

    private fun round2(v: Double) = round(v * 100) / 100

    /** Rows shaded by day: the first date plain, the next shaded, and so on. */
    private fun <T> banded(items: List<T>, date: (T) -> String): List<Pair<T, Boolean>> {
        var last: String? = null
        var band = true
        return items.map { item ->
            if (date(item) != last) { band = !band; last = date(item) }
            item to band
        }
    }

    private fun empty(columns: Int, message: String): List<List<Cell>> =
        listOf(listOf<Cell>(Cell.Text(message, CellStyle(italic = true, color = QUIET))) + List(columns - 1) { Cell.Blank() })

    // ---- Sheets ----

    private fun mealsSheet(d: MealsData): Sheet {
        val head = listOf(h("Day"), h("Meal time"), h("Meal"), h("Who"), h("kcal", Align.RIGHT), h("Protein g", Align.RIGHT), h("Carbs g", Align.RIGHT), h("Fat g", Align.RIGHT), h("Servings", Align.RIGHT), h("Cooked"), h("Eaten", Align.CENTER), h("Note"))
        val rows = banded(d.meals) { it.date }.map { (m, band) ->
            val x = m.nutrients
            listOf(
                day(m.date, band), t(m.occasion, band), t(m.meal, band, wrap = true), t(m.person, band),
                n(x?.kcal, band, NumberFormat.WHOLE), n(x?.proteinG, band, NumberFormat.ONE_DECIMAL), n(x?.carbsTotalG, band, NumberFormat.ONE_DECIMAL), n(x?.fatG, band, NumberFormat.ONE_DECIMAL),
                n(round2(m.servings), band), day(m.cookedOn, band), t(if (m.eaten) "Yes" else "", band, align = Align.CENTER), t(m.note.orEmpty(), band, wrap = true),
            )
        }
        return Sheet("Meals", listOf(head) + rows.ifEmpty { empty(head.size, "No meals are planned for these days.") }, tabColor = HEADER_FILL, maxWidth = 44.0)
    }

    private fun ingredientsSheet(d: MealsData): Sheet {
        val head = listOf(h("Day"), h("Meal time"), h("Meal"), h("Ingredient"), h("Note"), h("Amount", Align.RIGHT), h("Unit"), h("Grams", Align.RIGHT), h("For"))
        val lines = Amounts.byMeal(d.lines, d.system)
        val rows = banded(lines) { it.line.date }.map { (m, band) ->
            listOf(
                day(m.line.date, band), t(m.line.occasion, band), t(m.line.meal, band, wrap = true), t(m.line.ingredient, band, wrap = true), t(m.line.prep.orEmpty(), band, wrap = true),
                n(m.amount?.amount?.let(::round2), band), t(m.amount?.unit.orEmpty(), band), n(m.amount?.grams, band, NumberFormat.WHOLE), t(m.people.joinToString(", "), band, wrap = true),
            )
        }
        return Sheet("Ingredients", listOf(head) + rows.ifEmpty { empty(head.size, "No meals are planned for these days.") }, tabColor = HEADER_FILL, maxWidth = 40.0)
    }

    private fun perPersonSheet(d: MealsData): Sheet {
        val head = listOf(h("Day"), h("Meal time"), h("Meal"), h("Person"), h("Ingredient"), h("Note"), h("Amount", Align.RIGHT), h("Unit"), h("Grams", Align.RIGHT))
        val rows = banded(d.lines) { it.date }.map { (l, band) ->
            val shown = l.quantity?.let { MealsCsv.shown(it, d.system) }
            listOf(
                day(l.date, band), t(l.occasion, band), t(l.meal, band, wrap = true), t(l.person, band), t(l.ingredient, band, wrap = true), t(l.prep.orEmpty(), band, wrap = true),
                n(shown?.first?.let(::round2), band), t(shown?.second.orEmpty(), band), n(l.grams, band, NumberFormat.WHOLE),
            )
        }
        return Sheet("Per person", listOf(head) + rows.ifEmpty { empty(head.size, "No meals are planned for these days.") }, tabColor = QUIET, maxWidth = 40.0)
    }

    private fun totalsSheet(d: MealsData): Sheet {
        val head = listOf(h("Ingredient"), h("Amount", Align.RIGHT), h("Unit"), h("Grams", Align.RIGHT), h("In meals", Align.RIGHT), h("Note"))
        val rows = mutableListOf<List<Cell>>()
        var sum = 0.0
        var shade = true
        Amounts.totals(d.lines, d.system).forEach { total ->
            shade = !shade
            val amounts = total.amounts.ifEmpty { listOf(null) }
            amounts.forEach { a ->
                a?.grams?.let { sum += it }
                rows += listOf(
                    t(total.ingredient, shade, wrap = true), n(a?.amount?.let(::round2), shade), t(a?.unit.orEmpty(), shade), n(a?.grams, shade, NumberFormat.WHOLE),
                    n(total.meals.toDouble(), shade, NumberFormat.WHOLE), t(total.note, shade, wrap = true),
                )
            }
        }
        if (rows.isEmpty()) return Sheet("Totals", listOf(head) + empty(head.size, "No meals are planned for these days."), tabColor = HEADER_FILL, maxWidth = 40.0)
        val first = 2
        val last = rows.size + 1
        val footStyle = CellStyle(bold = true, color = INK, fill = TOTAL_FILL, topBorder = true)
        val foot = listOf<Cell>(
            Cell.Text("Total weight where known", footStyle), Cell.Blank(footStyle), Cell.Blank(footStyle),
            Cell.Formula("SUM(D$first:D$last)", sum, footStyle.copy(format = NumberFormat.WHOLE)), Cell.Blank(footStyle), Cell.Blank(footStyle),
        )
        return Sheet("Totals", listOf(head) + rows + listOf(foot), footerRows = 1, tabColor = HEADER_FILL, maxWidth = 40.0)
    }

    private fun infoSheet(d: MealsData, exportedOn: String): Sheet {
        val label = CellStyle(bold = true, color = INK, wrap = false)
        val value = CellStyle(color = INK, wrap = true)
        fun row(k: String, v: String): List<Cell> = listOf(Cell.Text(k, label), Cell.Text(v, value))
        val title = CellStyle(bold = true, size = 16, color = HEADER_FILL)
        val units = if (d.system == UnitSystem.US) "US: ounces, pounds, teaspoons, tablespoons and cups" else "Metric: grams, kilograms, millilitres and litres"
        val eaters = d.people.joinToString(", ") { it.name }
        val rows = listOf(
            listOf<Cell>(Cell.Text("BatchWise meals and ingredients", title), Cell.Blank()),
            listOf(Cell.Blank(), Cell.Blank()),
            row("For", if (d.scopeLabel.isEmpty()) "The household at home" else d.scopeLabel.replaceFirstChar { it.uppercase() }),
            row("Days", if (d.from == d.to) d.from else "${d.from} to ${d.to}"),
            row("People", eaters.ifEmpty { "Nobody" }),
            row("Meals", d.meals.map { it.entryId }.distinct().size.toString()),
            row("Units", units),
            row("Exported", exportedOn),
            listOf(Cell.Blank(), Cell.Blank()),
            listOf<Cell>(Cell.Text("About the sheets", label), Cell.Text(
                "Meals: a row for each meal and person, with their calories and macros. Ingredients: each meal's ingredients added up for everyone eating it. " +
                    "Per person: the same ingredients for each person's portion. Totals: each ingredient over all these days, before anything at home is taken off. " +
                    "Every Grams column is in grams whichever units are shown, so it can be added up.",
                value,
            )),
        )
        return Sheet("Info", rows, widths = listOf(20.0, 78.0), headerRows = 0, filter = false, landscape = false, tabColor = QUIET)
    }
}
