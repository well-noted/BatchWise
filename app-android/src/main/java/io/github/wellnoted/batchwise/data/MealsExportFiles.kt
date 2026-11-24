package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.export.ExportSheet
import io.github.wellnoted.batchwise.core.export.MealsCsv
import io.github.wellnoted.batchwise.core.export.MealsExport
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.IsoDate
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.household.Trips
import io.github.wellnoted.batchwise.core.units.UnitSystem
import java.io.File

/**
 * The spreadsheet export on the phone: meals and ingredients for a date range as CSV (core [MealsCsv], the same
 * as the server's and the browser's), for the household at home or one trip's party, with the numbers the Day screen shows.
 */
object MealsExportFiles {
    /** The export for [from]..[to] as [scope] sees it, with amounts in [system] (the phone's measurement setting). */
    fun build(store: Store, catalog: AppCatalog, from: IsoDate, to: IsoDate, scope: PlanScope, system: UnitSystem): MealsExport {
        val h = store.household() ?: Household()
        val plan = store.planEntries(from, to)
        // Portions are worked out against the meals this scope sees, so the household's meals never share a plate with a trip's.
        val calc = Balance.calculator(store, catalog, h, plan = Trips.inScope(h, plan, scope))
        val eaten = store.eaten(from, to).groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
        val inventory = store.inventory().associateBy { it.id }
        return MealsCsv.build(
            h, plan, scope, from, to, calc, store::recipe, system, eaten,
            leftoverName = { id -> inventory[id]?.name },
        )
    }

    /** Writes the formatted workbook (xlsx) into [dir] (made if needed), replacing an earlier export of the same range, and returns it. */
    fun writeWorkbook(dir: File, export: MealsExport, exportedOn: String = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))): File {
        dir.mkdirs()
        return File(dir, export.workbookName()).apply { writeBytes(export.workbook(exportedOn)) }
    }

    /** Writes the three CSV files into [dir] (made if needed), replacing an earlier export of the same range. */
    fun write(dir: File, export: MealsExport): List<File> {
        dir.mkdirs()
        return ExportSheet.entries.map { s -> File(dir, export.fileName(s)).apply { writeText(export.sheet(s), Charsets.UTF_8) } }
    }
}
