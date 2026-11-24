package io.github.wellnoted.batchwise.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.wellnoted.batchwise.core.export.ExportSheet
import io.github.wellnoted.batchwise.core.export.MealsCsv
import io.github.wellnoted.batchwise.core.export.MealsWorkbook
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDates
import io.github.wellnoted.batchwise.core.household.PlanScope

/**
 * The export card in Settings: which days, whose meals (the household's, or a trip's party), and the units the
 * amounts are shown in. The spreadsheet (one formatted xlsx file) and each CSV table are plain links to the server's export
 * routes, so the browser downloads them with this device's sign-in. It starts on this week and on the signed-in person's own plan.
 */
class ExportModel(today: String, trip: String?, usUnits: Boolean) {
    var from by mutableStateOf(Week.monday(today))
    var to by mutableStateOf(IsoDates.plusDays(Week.monday(today), 6))
    /** The trip whose meals to export, or null for the household's. */
    var trip by mutableStateOf(trip)
    var us by mutableStateOf(usUnits)

    /** Picks the first day. A first day after the last day moves the last day along with it, so the range is never backwards. */
    fun pickFrom(day: String) {
        if (day.isEmpty()) return
        from = day
        if (to < day) to = day
    }

    /** Picks the last day. A last day before the first moves the first day back with it. */
    fun pickTo(day: String) {
        if (day.isEmpty()) return
        to = day
        if (from > day) from = day
    }

    /** Why the days can't be exported, or null when they can. */
    val problem: String? get() = when {
        valid -> null
        runCatching { from <= to }.getOrDefault(false) -> "That's more than a year. Pick $MAX_DAYS days or fewer."
        else -> "Pick a first day on or before the last day."
    }

    /** Whether the days make a range the server will export. */
    val valid: Boolean get() = runCatching { from <= to && IsoDates.daysBetween(from, to) < MAX_DAYS }.getOrDefault(false)

    /** The download link for [sheet]. */
    fun href(sheet: ExportSheet): String =
        "/api/export/${sheet.key}.csv?from=${BatchWiseApi.enc(from)}&to=${BatchWiseApi.enc(to)}&units=${if (us) "us" else "metric"}" +
            (trip?.let { "&trip=${BatchWiseApi.enc(it)}" } ?: "")

    /** The download link for the formatted workbook, the main export. */
    fun workbookHref(): String = href(ExportSheet.MEALS).replace("/export/meals.csv", "/export/workbook.xlsx")

    /** The workbook's file name, the same the server gives it. */
    fun workbookName(h: Household): String = MealsWorkbook.fileName(from, to, MealsCsv.scopeLabel(h, PlanScope.of(trip)))

    /** The name the file is saved under, the same the server gives it. */
    fun fileName(sheet: ExportSheet, h: Household): String =
        MealsCsv.fileName(sheet, from, to, MealsCsv.scopeLabel(h, PlanScope.of(trip)))

    companion object {
        const val MAX_DAYS = 366

        /** Ounces and pounds for a US browser, grams for the rest: the same guess the body form makes. */
        fun prefersUs(language: String): Boolean = language.endsWith("-US") || language == "en"
    }
}
