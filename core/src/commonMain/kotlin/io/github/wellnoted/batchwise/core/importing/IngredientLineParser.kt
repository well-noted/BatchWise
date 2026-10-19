package io.github.wellnoted.batchwise.core.importing

import io.github.wellnoted.batchwise.core.recipe.RecipeIngredient
import io.github.wellnoted.batchwise.core.units.MeasureUnit

/**
 * Parses free-text ingredient lines such as "1 ½ cups (360 ml) whole milk,
 * warmed" into structured ingredients. It's best-effort: the original line is
 * always kept in [RecipeIngredient.sourceText].
 */
object IngredientLineParser {
    private val UNICODE_FRACTIONS = mapOf(
        '½' to "1/2", '⅓' to "1/3", '⅔' to "2/3", '¼' to "1/4", '¾' to "3/4", '⅕' to "1/5",
        '⅖' to "2/5", '⅗' to "3/5", '⅘' to "4/5", '⅙' to "1/6", '⅚' to "5/6", '⅛' to "1/8",
        '⅜' to "3/8", '⅝' to "5/8", '⅞' to "7/8",
    )
    private const val NUM = """\d+\s+\d+/\d+|\d+/\d+|\d+(?:\.\d+)?"""
    private val QUANTITY = Regex("""^($NUM)(?:\s*(?:-|–|to)\s*($NUM))?\s*""")
    private val LEADING_PAREN = Regex("""^\(([^)]*)\)\s*""")
    private val TRAILING_PAREN = Regex("""\s*\(([^)]*)\)\s*$""")
    private val TO_TASTE = Regex("""[,\s]*\b(to taste|as needed|for serving|optional)\b\.?$""", RegexOption.IGNORE_CASE)
    private val BULLET = Regex("""^[\s•*·\-–▢□]+""")

    fun parse(line: String): RecipeIngredient {
        val original = line.trim()
        var s = normalize(original)

        var quantity: Double? = null
        QUANTITY.find(s)?.let { m ->
            val lo = number(m.groupValues[1])
            val hi = m.groupValues[2].ifEmpty { null }?.let(::number)
            quantity = if (hi != null) (lo + hi) / 2 else lo
            s = s.substring(m.range.last + 1)
        }

        val notes = mutableListOf<String>()
        LEADING_PAREN.find(s)?.let { notes += it.groupValues[1].trim(); s = s.substring(it.range.last + 1) }

        var unit: MeasureUnit? = null
        if (quantity != null) {
            val words = s.split(Regex("\\s+"), limit = 3)
            // Try two-word units first ("fl oz"), then one word.
            val two = if (words.size >= 2) MeasureUnit.parse(words[0] + " " + words[1]) else null
            if (two != null) {
                unit = two; s = words.drop(2).joinToString(" ")
            } else MeasureUnit.parse(words.firstOrNull())?.let {
                unit = it; s = words.drop(1).joinToString(" ")
            }
            if (unit == null) unit = MeasureUnit.ITEM
            s = s.removePrefix("of ").trim()
        }
        LEADING_PAREN.find(s)?.let { notes += it.groupValues[1].trim(); s = s.substring(it.range.last + 1) }

        TO_TASTE.find(s)?.let { notes += it.groupValues[1].lowercase(); s = s.substring(0, it.range.first) }
        TRAILING_PAREN.find(s)?.let { notes.add(0, it.groupValues[1].trim()); s = s.substring(0, it.range.first) }

        val comma = s.indexOf(',')
        val name: String
        if (comma > 0) {
            name = s.substring(0, comma).trim()
            notes.add(0, s.substring(comma + 1).trim())
        } else {
            name = s.trim()
        }
        return RecipeIngredient(
            name = name.ifEmpty { original },
            quantity = quantity,
            unit = unit,
            prep = notes.filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { null },
            optional = notes.any { it.equals("optional", ignoreCase = true) },
            sourceText = original,
        )
    }

    private fun normalize(s: String): String {
        val sb = StringBuilder()
        for (c in Html.decodeEntities(s).replace(BULLET, "")) {
            val f = UNICODE_FRACTIONS[c]
            if (f != null) {
                // "1½" → "1 1/2"
                if (sb.isNotEmpty() && sb.last().isDigit()) sb.append(' ')
                sb.append(f)
            } else sb.append(c)
        }
        return sb.toString().replace(' ', ' ').replace(Regex("\\s+"), " ").trim()
    }

    private fun number(s: String): Double {
        val parts = s.trim().split(Regex("\\s+"))
        return parts.sumOf { p ->
            if ('/' in p) p.substringBefore('/').toDouble() / p.substringAfter('/').toDouble() else p.toDouble()
        }
    }
}

internal object Html {
    private val NAMED = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "frac12" to "½", "frac14" to "¼", "frac34" to "¾", "deg" to "°", "ndash" to "–", "mdash" to "—",
        "rsquo" to "’", "lsquo" to "‘", "rdquo" to "”", "ldquo" to "“", "hellip" to "…", "eacute" to "é",
    )
    private val ENTITY = Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z]+\d*);""")
    private val TAG = Regex("""<[^>]+>""")

    fun decodeEntities(s: String): String = ENTITY.replace(s) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") || e.startsWith("#X") -> e.drop(2).toIntOrNull(16)?.let(::codePoint)
            e.startsWith("#") -> e.drop(1).toIntOrNull()?.let(::codePoint)
            else -> NAMED[e]
        } ?: m.value
    }

    fun text(s: String): String = decodeEntities(TAG.replace(s, " ")).replace(Regex("\\s+"), " ").trim()

    private fun codePoint(cp: Int): String? = when {
        cp in 0..0xFFFF -> cp.toChar().toString()
        cp in 0x10000..0x10FFFF -> {
            val v = cp - 0x10000
            charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
        }
        else -> null
    }
}
