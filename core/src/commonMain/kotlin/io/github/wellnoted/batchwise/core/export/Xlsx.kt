package io.github.wellnoted.batchwise.core.export

import kotlin.math.abs
import kotlin.math.round

/** How a number or date cell is displayed. */
enum class NumberFormat(val code: String?) {
    GENERAL(null),

    /** 1,234 */
    WHOLE("#,##0"),

    /** 1,234.5 */
    ONE_DECIMAL("#,##0.0"),

    /** "Mon 2 Nov". */
    DAY("ddd d mmm"),
}

/** A cell's look. Equal styles share one entry in the file's style table. */
data class CellStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val size: Int = 11,
    /** Text colour as RRGGBB. Always set, so a viewer's dark mode never turns text invisible on a light fill. */
    val color: String = "1F2933",
    /** Fill colour as RRGGBB, or null for none. */
    val fill: String? = null,
    val format: NumberFormat = NumberFormat.GENERAL,
    val wrap: Boolean = false,
    val horizontal: Align = Align.GENERAL,
    val topBorder: Boolean = false,
    val bottomBorder: Boolean = false,
)

enum class Align(val xml: String?) { GENERAL(null), LEFT("left"), CENTER("center"), RIGHT("right") }

/** One cell. A blank styled cell still carries its fill, so a banded row has no gaps. */
sealed class Cell {
    abstract val style: CellStyle

    data class Text(val value: String, override val style: CellStyle = CellStyle()) : Cell()
    data class Number(val value: Double, override val style: CellStyle = CellStyle()) : Cell()

    /** A formula with the value it works out to, so a viewer that doesn't calculate still shows the number. */
    data class Formula(val formula: String, val cached: Double, override val style: CellStyle = CellStyle()) : Cell()
    data class Blank(override val style: CellStyle = CellStyle()) : Cell()
}

/**
 * One sheet. The first [headerRows] rows stay in view when scrolling and repeat on every printed page, and
 * [filterRows] is the header row the filter dropdowns sit on (the rows after it, to [footerRows] before the end, are filtered).
 */
class Sheet(
    val name: String,
    val rows: List<List<Cell>>,
    /** A column's width in characters; null sizes it to its content. */
    val widths: List<Double?> = emptyList(),
    val headerRows: Int = 1,
    val filter: Boolean = true,
    val footerRows: Int = 0,
    val landscape: Boolean = true,
    val tabColor: String? = null,
    /** The longest a content-sized column grows, so a long note wraps instead of stretching the sheet. */
    val maxWidth: Double = 48.0,
) {
    init {
        require(name.isNotEmpty() && name.length <= 31 && name.none { it in "[]:*?/\\" }) { "not a sheet name: '$name'" }
    }
}

/**
 * A workbook as the xlsx format writes it: XML parts in a zip, with shared strings, a style table, frozen header
 * rows, filters, column widths, wrapped text, real dates and numbers, and print setup (landscape, fit to one page
 * wide, header row repeated). Pure Kotlin so the phone, the browser and the server write the same file.
 */
class Workbook(val sheets: List<Sheet>) {
    init {
        require(sheets.isNotEmpty()) { "a workbook needs a sheet" }
        require(sheets.map { it.name.lowercase() }.distinct().size == sheets.size) { "sheet names must differ" }
    }

    fun toBytes(): ByteArray = Xlsx.write(this)
}

object Xlsx {
    /** The xlsx file for [workbook]. */
    fun write(workbook: Workbook): ByteArray {
        val styles = Styles()
        val strings = SharedStrings()
        val sheetXml = workbook.sheets.mapIndexed { i, sheet -> sheetXml(sheet, i == 0, styles, strings) }
        val parts = buildList {
            add(Zip.Entry("[Content_Types].xml", contentTypes(workbook.sheets.size).encodeToByteArray()))
            add(Zip.Entry("_rels/.rels", rootRels.encodeToByteArray()))
            add(Zip.Entry("xl/workbook.xml", workbookXml(workbook).encodeToByteArray()))
            add(Zip.Entry("xl/_rels/workbook.xml.rels", workbookRels(workbook.sheets.size).encodeToByteArray()))
            add(Zip.Entry("xl/styles.xml", styles.toXml().encodeToByteArray()))
            add(Zip.Entry("xl/sharedStrings.xml", strings.toXml().encodeToByteArray()))
            sheetXml.forEachIndexed { i, x -> add(Zip.Entry("xl/worksheets/sheet${i + 1}.xml", x.encodeToByteArray())) }
        }
        return Zip.write(parts)
    }

    // ---- Parts ----

    private const val XML = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
    private const val MAIN_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    private fun contentTypes(sheets: Int) = XML +
        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
        (1..sheets).joinToString("") { "<Override PartName=\"/xl/worksheets/sheet$it.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" } +
        "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>" +
        "<Override PartName=\"/xl/sharedStrings.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml\"/>" +
        "</Types>"

    private val rootRels = XML +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"$REL_NS/officeDocument\" Target=\"xl/workbook.xml\"/>" +
        "</Relationships>"

    private fun workbookRels(sheets: Int) = XML +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        (1..sheets).joinToString("") { "<Relationship Id=\"rId$it\" Type=\"$REL_NS/worksheet\" Target=\"worksheets/sheet$it.xml\"/>" } +
        "<Relationship Id=\"rId${sheets + 1}\" Type=\"$REL_NS/styles\" Target=\"styles.xml\"/>" +
        "<Relationship Id=\"rId${sheets + 2}\" Type=\"$REL_NS/sharedStrings\" Target=\"sharedStrings.xml\"/>" +
        "</Relationships>"

    private fun workbookXml(w: Workbook): String {
        val names = w.sheets.mapIndexedNotNull { i, s ->
            if (s.headerRows > 0) "<definedName name=\"_xlnm.Print_Titles\" localSheetId=\"$i\">${esc(quote(s.name))}!\$1:\$${s.headerRows}</definedName>" else null
        }
        return XML + "<workbook xmlns=\"$MAIN_NS\" xmlns:r=\"$REL_NS\">" +
            "<bookViews><workbookView activeTab=\"0\"/></bookViews>" +
            "<sheets>" + w.sheets.mapIndexed { i, s -> "<sheet name=\"${esc(s.name)}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>" }.joinToString("") + "</sheets>" +
            (if (names.isEmpty()) "" else "<definedNames>${names.joinToString("")}</definedNames>") +
            "</workbook>"
    }

    private fun sheetXml(s: Sheet, selected: Boolean, styles: Styles, strings: SharedStrings): String {
        val cols = s.rows.maxOfOrNull { it.size } ?: 0
        val widths = (0 until cols).map { c -> s.widths.getOrNull(c) ?: autoWidth(s, c) }
        val sb = StringBuilder(XML)
        sb.append("<worksheet xmlns=\"$MAIN_NS\" xmlns:r=\"$REL_NS\">")
        sb.append("<sheetPr>")
        s.tabColor?.let { sb.append("<tabColor rgb=\"FF$it\"/>") }
        sb.append("<pageSetUpPr fitToPage=\"1\"/></sheetPr>")
        val last = if (cols == 0) "A1" else "${columnName(cols - 1)}${s.rows.size.coerceAtLeast(1)}"
        sb.append("<dimension ref=\"A1:$last\"/>")
        sb.append("<sheetViews><sheetView workbookViewId=\"0\" showGridLines=\"0\"")
        sb.append(if (selected) " tabSelected=\"1\">" else ">")
        if (s.headerRows > 0) {
            sb.append("<pane ySplit=\"${s.headerRows}\" topLeftCell=\"A${s.headerRows + 1}\" activePane=\"bottomLeft\" state=\"frozen\"/>")
            sb.append("<selection pane=\"bottomLeft\" activeCell=\"A${s.headerRows + 1}\" sqref=\"A${s.headerRows + 1}\"/>")
        }
        sb.append("</sheetView></sheetViews>")
        sb.append("<sheetFormatPr defaultRowHeight=\"15\"/>")
        if (cols > 0) {
            sb.append("<cols>")
            widths.forEachIndexed { c, w -> sb.append("<col min=\"${c + 1}\" max=\"${c + 1}\" width=\"${num(w)}\" customWidth=\"1\"/>") }
            sb.append("</cols>")
        }
        sb.append("<sheetData>")
        s.rows.forEachIndexed { r, row ->
            sb.append("<row r=\"${r + 1}\">")
            row.forEachIndexed { c, cell ->
                val ref = "${columnName(c)}${r + 1}"
                val st = styles.index(cell.style)
                when (cell) {
                    is Cell.Text -> if (cell.value.isEmpty()) sb.append("<c r=\"$ref\" s=\"$st\"/>") else sb.append("<c r=\"$ref\" s=\"$st\" t=\"s\"><v>${strings.index(cell.value)}</v></c>")
                    is Cell.Number -> sb.append("<c r=\"$ref\" s=\"$st\"><v>${num(cell.value)}</v></c>")
                    is Cell.Formula -> sb.append("<c r=\"$ref\" s=\"$st\"><f>${esc(cell.formula)}</f><v>${num(cell.cached)}</v></c>")
                    is Cell.Blank -> sb.append("<c r=\"$ref\" s=\"$st\"/>")
                }
            }
            sb.append("</row>")
        }
        sb.append("</sheetData>")
        if (s.filter && s.headerRows > 0 && s.rows.size > s.headerRows && cols > 0) {
            val headerRow = s.headerRows
            val lastData = s.rows.size - s.footerRows
            sb.append("<autoFilter ref=\"A$headerRow:${columnName(cols - 1)}${lastData.coerceAtLeast(headerRow)}\"/>")
        }
        sb.append("<pageMargins left=\"0.5\" right=\"0.5\" top=\"0.6\" bottom=\"0.6\" header=\"0.3\" footer=\"0.3\"/>")
        sb.append("<pageSetup orientation=\"${if (s.landscape) "landscape" else "portrait"}\" fitToWidth=\"1\" fitToHeight=\"0\"/>")
        sb.append("<headerFooter><oddFooter>&amp;L&amp;A&amp;RPage &amp;P of &amp;N</oddFooter></headerFooter>")
        sb.append("</worksheet>")
        return sb.toString()
    }

    /** A column's width: its longest line plus room for the filter arrow, within the sheet's limit. */
    private fun autoWidth(s: Sheet, c: Int): Double {
        var longest = 6.0
        s.rows.forEachIndexed { r, row ->
            val cell = row.getOrNull(c) ?: return@forEachIndexed
            val chars = when (cell) {
                is Cell.Text -> cell.value.lines().maxOfOrNull { it.length }?.toDouble() ?: 0.0
                is Cell.Number -> 9.0
                is Cell.Formula -> 9.0
                is Cell.Blank -> 0.0
            }
            val bold = if (cell.style.bold) 1.15 else 1.0
            val extra = if (r < s.headerRows && s.filter) 3.0 else 0.0
            longest = maxOf(longest, chars * bold + extra)
            if (cell is Cell.Number && cell.style.format == NumberFormat.DAY) longest = maxOf(longest, 12.0)
        }
        return (longest + 2.0).coerceAtMost(s.maxWidth)
    }

    /** "A", "B", … "Z", "AA". */
    fun columnName(index: Int): String {
        var n = index
        val sb = StringBuilder()
        do {
            sb.insert(0, 'A' + n % 26)
            n = n / 26 - 1
        } while (n >= 0)
        return sb.toString()
    }

    /** Days since 1899-12-30, the number a spreadsheet stores for a date. */
    fun serialDate(isoDate: String): Double =
        (io.github.wellnoted.batchwise.core.household.IsoDates.daysBetween("1970-01-01", isoDate) + 25569).toDouble()

    private fun quote(sheetName: String) = if (sheetName.all { it.isLetterOrDigit() || it == '_' }) sheetName else "'" + sheetName.replace("'", "''") + "'"

    /** A number the way a file stores it: plain decimals, no exponent. */
    internal fun num(v: Double): String {
        if (!v.isFinite()) return "0"
        val r = round(v * 1e6) / 1e6
        if (r == r.toLong().toDouble()) return r.toLong().toString()
        val a = abs(r)
        val whole = a.toLong()
        val frac = round((a - whole) * 1e6).toLong().toString().padStart(6, '0').trimEnd('0')
        return (if (r < 0) "-" else "") + whole + (if (frac.isEmpty()) "" else ".$frac")
    }

    /** XML text: markup characters escaped and control characters dropped. */
    fun esc(text: String): String {
        val sb = StringBuilder(text.length + 8)
        for (ch in text) when {
            ch == '&' -> sb.append("&amp;")
            ch == '<' -> sb.append("&lt;")
            ch == '>' -> sb.append("&gt;")
            ch == '"' -> sb.append("&quot;")
            ch == '\n' || ch == '\t' -> sb.append(ch)
            ch.code < 0x20 || ch.code in 0xFFFE..0xFFFF -> {}
            else -> sb.append(ch)
        }
        return sb.toString()
    }

    // ---- Styles ----

    private class Styles {
        /** Index 0 is the plain default style every file needs. */
        private val xfs = mutableListOf(CellStyle())

        fun index(style: CellStyle): Int {
            val i = xfs.indexOf(style)
            if (i >= 0) return i
            xfs += style
            return xfs.size - 1
        }

        fun toXml(): String {
            val fontKeys = linkedMapOf<List<Any?>, Int>()
            val fillKeys = linkedMapOf<String, Int>()
            val customFormats = linkedMapOf<String, Int>()
            xfs.forEach { s ->
                fontKeys.getOrPut(listOf(s.bold, s.italic, s.size, s.color)) { fontKeys.size }
                s.fill?.let { fillKeys.getOrPut(it) { fillKeys.size + 2 } }
                s.format.code?.let { customFormats.getOrPut(it) { 164 + customFormats.size } }
            }
            val sb = StringBuilder(XML)
            sb.append("<styleSheet xmlns=\"$MAIN_NS\">")
            if (customFormats.isNotEmpty()) {
                sb.append("<numFmts count=\"${customFormats.size}\">")
                customFormats.forEach { (code, id) -> sb.append("<numFmt numFmtId=\"$id\" formatCode=\"${esc(code)}\"/>") }
                sb.append("</numFmts>")
            }
            sb.append("<fonts count=\"${fontKeys.size}\">")
            fontKeys.keys.forEach { k ->
                sb.append("<font>${if (k[0] == true) "<b/>" else ""}${if (k[1] == true) "<i/>" else ""}<sz val=\"${k[2]}\"/><color rgb=\"FF${k[3]}\"/><name val=\"Calibri\"/><family val=\"2\"/></font>")
            }
            sb.append("</fonts>")
            sb.append("<fills count=\"${fillKeys.size + 2}\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill>")
            fillKeys.keys.forEach { c -> sb.append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF$c\"/><bgColor indexed=\"64\"/></patternFill></fill>") }
            sb.append("</fills>")
            // 0 none, 1 top, 2 bottom, 3 both.
            sb.append("<borders count=\"4\"><border><left/><right/><top/><bottom/><diagonal/></border>")
            sb.append("<border><left/><right/><top style=\"thin\"><color rgb=\"FF8A9A94\"/></top><bottom/><diagonal/></border>")
            sb.append("<border><left/><right/><top/><bottom style=\"thin\"><color rgb=\"FF8A9A94\"/></bottom><diagonal/></border>")
            sb.append("<border><left/><right/><top style=\"thin\"><color rgb=\"FF8A9A94\"/></top><bottom style=\"thin\"><color rgb=\"FF8A9A94\"/></bottom><diagonal/></border></borders>")
            sb.append("<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>")
            sb.append("<cellXfs count=\"${xfs.size}\">")
            xfs.forEach { s ->
                val fontId = fontKeys.getValue(listOf(s.bold, s.italic, s.size, s.color))
                val fillId = s.fill?.let { fillKeys.getValue(it) } ?: 0
                val fmtId = s.format.code?.let { customFormats.getValue(it) } ?: 0
                val border = (if (s.topBorder) 1 else 0) + (if (s.bottomBorder) 2 else 0)
                val align = buildString {
                    if (s.horizontal.xml != null) append(" horizontal=\"${s.horizontal.xml}\"")
                    append(" vertical=\"${if (s.wrap) "top" else "center"}\"")
                    if (s.wrap) append(" wrapText=\"1\"")
                }
                sb.append("<xf numFmtId=\"$fmtId\" fontId=\"$fontId\" fillId=\"$fillId\" borderId=\"$border\" xfId=\"0\"")
                sb.append(" applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\" applyNumberFormat=\"1\" applyAlignment=\"1\"><alignment$align/></xf>")
            }
            sb.append("</cellXfs>")
            sb.append("<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>")
            sb.append("</styleSheet>")
            return sb.toString()
        }
    }

    private class SharedStrings {
        private val index = linkedMapOf<String, Int>()
        private var refs = 0

        fun index(s: String): Int {
            refs++
            return index.getOrPut(s) { index.size }
        }

        fun toXml(): String {
            val sb = StringBuilder(XML)
            sb.append("<sst xmlns=\"$MAIN_NS\" count=\"$refs\" uniqueCount=\"${index.size}\">")
            index.keys.forEach { sb.append("<si><t xml:space=\"preserve\">${esc(it)}</t></si>") }
            sb.append("</sst>")
            return sb.toString()
        }
    }
}
