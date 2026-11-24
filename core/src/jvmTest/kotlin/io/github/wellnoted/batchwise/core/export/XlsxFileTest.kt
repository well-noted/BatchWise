package io.github.wellnoted.batchwise.core.export

import io.github.wellnoted.batchwise.core.Fixtures
import io.github.wellnoted.batchwise.core.household.Attendee
import io.github.wellnoted.batchwise.core.household.Household
import io.github.wellnoted.batchwise.core.household.MealSource
import io.github.wellnoted.batchwise.core.household.PlanCalculator
import io.github.wellnoted.batchwise.core.household.PlanEntry
import io.github.wellnoted.batchwise.core.household.PlanScope
import io.github.wellnoted.batchwise.core.people.Person
import io.github.wellnoted.batchwise.core.recipe.Recipe
import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.util.zip.CRC32
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The xlsx file itself: a real zip, every part well-formed XML, the parts pointing at each other, and the cells and styles readable back. */
class XlsxFileTest {
    private val thomas = Person("thomas", "Thomas, \"T\" <&>", kcalOverride = 2200.0)
    private val household = Household(people = listOf(thomas))
    private val rub = Recipe("rub", "Rub & <sauce>", 2.0, listOf(RecipeIngredient("Ground cumin", quantity = 2.0, unit = MeasureUnit.TSP)))
    private val recipes = mapOf("bowl" to Fixtures.bowl, "rub" to rub)
    private val plan = listOf(
        PlanEntry("a", "2026-11-09", "dinner", MealSource.FromRecipe("bowl"), listOf(Attendee("thomas")), note = "Line one\nline two, with a \"quote\" and a tab\t and \u0001 control"),
        PlanEntry("b", "2026-11-10", "lunch", MealSource.FromRecipe("rub"), listOf(Attendee("thomas"))),
    )

    private fun file(): ByteArray {
        val d = MealsData.collect(household, plan, PlanScope.Home, "2026-11-09", "2026-11-15", PlanCalculator(household, recipes::get, Fixtures.catalog, plan = plan), recipes::get)
        return MealsWorkbook.build(d, "2026-11-08 10:30").toBytes()
    }

    private fun parts(bytes: ByteArray): Map<String, ByteArray> {
        val out = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                out[e.name] = z.readBytes()
            }
        }
        return out
    }

    private fun xml(bytes: ByteArray) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement

    private fun Element.all(tag: String): List<Element> = getElementsByTagName(tag).let { l -> (0 until l.length).map { l.item(it) as Element } }

    @Test
    fun theFileIsAZipWithTheXlsxPartsAndEveryOneIsWellFormedXml() {
        val p = parts(file())
        assertEquals(
            listOf("[Content_Types].xml", "_rels/.rels", "xl/workbook.xml", "xl/_rels/workbook.xml.rels", "xl/styles.xml", "xl/sharedStrings.xml") + (1..5).map { "xl/worksheets/sheet$it.xml" },
            p.keys.toList(),
        )
        p.values.forEach { xml(it) }
        val wb = xml(p.getValue("xl/workbook.xml"))
        assertEquals(listOf("Meals", "Ingredients", "Per person", "Totals", "Info"), wb.all("sheet").map { it.getAttribute("name") })
        // Print titles repeat the header row on every page (the info sheet has none).
        assertEquals(4, wb.all("definedName").size)
        assertTrue(wb.all("definedName").all { it.textContent.endsWith("!\$1:\$1") }, wb.all("definedName").map { it.textContent }.toString())
        // Each sheet is related, and the content types name every part.
        val rels = xml(p.getValue("xl/_rels/workbook.xml.rels")).all("Relationship").associate { it.getAttribute("Id") to it.getAttribute("Target") }
        wb.all("sheet").forEach { s -> assertTrue("xl/" + rels.getValue(s.getAttribute("r:id")) in p.keys) }
        val overrides = xml(p.getValue("[Content_Types].xml")).all("Override").map { it.getAttribute("PartName").removePrefix("/") }
        assertTrue(overrides.all { it in p.keys })
    }

    @Test
    fun theZipHasValidChecksumsAndSizes() {
        val bytes = file()
        // java.util.zip checks the CRC of each stored entry as it reads it.
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            var n = 0
            while (true) {
                val e = z.nextEntry ?: break
                val data = z.readBytes()
                assertEquals(e.name.length > 0, true)
                assertTrue(data.isNotEmpty())
                assertEquals(CRC32().apply { update(data) }.value, Crc32.of(data).toLong() and 0xFFFFFFFFL, e.name)
                n++
            }
            assertEquals(11, n)
        }
        assertEquals(file().toList(), bytes.toList(), "the same data gives the same bytes")
        assertEquals(0x504b0304, bytes.take(4).fold(0) { a, b -> (a shl 8) or (b.toInt() and 0xFF) })
    }

    @Test
    fun cellsStylesAndTextComeBackOutAsWritten() {
        val p = parts(file())
        val strings = xml(p.getValue("xl/sharedStrings.xml")).all("t").map { it.textContent }
        assertTrue("Thomas, \"T\" <&>" in strings, "markup characters survive the round trip")
        assertTrue(strings.any { it.startsWith("Line one\nline two, with a \"quote\" and a tab\t and ") && "\u0001" !in it }, "control characters are dropped, line breaks kept")
        val styles = xml(p.getValue("xl/styles.xml"))
        assertTrue(styles.all("numFmt").any { it.getAttribute("formatCode") == "ddd d mmm" }, "dates show as Mon 2 Nov")
        val xfCount = styles.all("cellXfs").single().getAttribute("count").toInt()
        val meals = xml(p.getValue("xl/worksheets/sheet1.xml"))
        meals.all("c").forEach { assertTrue(it.getAttribute("s").toInt() < xfCount, "a style that exists") }
        // Frozen header, filter over the data, widths set, landscape and one page wide.
        assertEquals("frozen", meals.all("pane").single().getAttribute("state"))
        assertEquals("A1:L3", meals.all("autoFilter").single().getAttribute("ref"))
        assertTrue(meals.all("col").all { it.getAttribute("width").toDouble() in 6.0..48.0 })
        assertEquals("landscape", meals.all("pageSetup").single().getAttribute("orientation"))
        assertEquals("1", meals.all("pageSetUpPr").single().getAttribute("fitToPage"))
        // A date is a number, a count is a number, a name is a string.
        val a2 = meals.all("c").first { it.getAttribute("r") == "A2" }
        assertEquals("", a2.getAttribute("t"))
        assertEquals("46335", a2.getElementsByTagName("v").item(0).textContent)
        val d2 = meals.all("c").first { it.getAttribute("r") == "D2" }
        assertEquals("s", d2.getAttribute("t"))
        val kcal = meals.all("c").first { it.getAttribute("r") == "E2" }
        assertTrue(kcal.getElementsByTagName("v").item(0).textContent.toDouble() > 100)
        // Banding: the two days have different fills on the same column.
        assertTrue(meals.all("c").first { it.getAttribute("r") == "C2" }.getAttribute("s") != meals.all("c").first { it.getAttribute("r") == "C3" }.getAttribute("s"))
        // Totals carries its sum as a formula with the number cached.
        val totals = xml(p.getValue("xl/worksheets/sheet4.xml"))
        val f = totals.all("f").single()
        assertTrue(f.textContent.startsWith("SUM(D2:D"))
        assertTrue(f.parentNode.let { (it as Element).getElementsByTagName("v").item(0).textContent.toDouble() > 0 })
        assertEquals("A1:F${totals.all("row").size - 1}", totals.all("autoFilter").single().getAttribute("ref"), "the sum row isn't filtered away")
    }

    @Test
    fun sheetNamesAndColumnLettersFollowTheFormatsRules() {
        assertEquals("A", Xlsx.columnName(0)); assertEquals("Z", Xlsx.columnName(25)); assertEquals("AA", Xlsx.columnName(26)); assertEquals("AB", Xlsx.columnName(27))
        assertEquals(25569.0, Xlsx.serialDate("1970-01-01"))
        assertEquals(1.0, Xlsx.serialDate("1900-01-01") - Xlsx.serialDate("1899-12-31"))
        kotlin.test.assertFailsWith<IllegalArgumentException> { Sheet("Bad/name", emptyList()) }
        kotlin.test.assertFailsWith<IllegalArgumentException> { Sheet("x".repeat(32), emptyList()) }
        kotlin.test.assertFailsWith<IllegalArgumentException> { Workbook(listOf(Sheet("A", emptyList()), Sheet("a", emptyList()))) }
        assertEquals("1234.5", Xlsx.num(1234.5)); assertEquals("0.000001", Xlsx.num(0.000001)); assertEquals("-2.25", Xlsx.num(-2.25))
    }
}
