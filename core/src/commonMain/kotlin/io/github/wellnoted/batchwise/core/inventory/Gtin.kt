package io.github.wellnoted.batchwise.core.inventory

/**
 * Retail barcodes (GTINs): EAN-8, UPC-A (12), EAN-13 and the 14-digit code on
 * a case. Databases disagree about which form they store, and a case of beer
 * carries a different code from the bottles in it, so a lookup tries a few.
 */
object Gtin {
    /** The check digit for [body], the code without its last digit. */
    fun checkDigit(body: String): Int {
        val sum = body.reversed().withIndex().sumOf { (i, c) -> (c - '0') * if (i % 2 == 0) 3 else 1 }
        return (10 - sum % 10) % 10
    }

    /** True when the last digit is the right check digit for the rest. */
    fun isValid(code: String) = code.length in 8..14 && code.all(Char::isDigit) && checkDigit(code.dropLast(1)) == code.last() - '0'

    /**
     * The codes to try for a scanned [code], most likely first: as scanned,
     * the same code as EAN-13 and as UPC-A, then (for a case code whose
     * check digit is right) the single unit the case holds, in the same forms.
     */
    fun candidates(code: String): List<String> {
        val out = linkedSetOf(code)
        fun forms(c: String) {
            out += c
            if (c.length < 13) out += c.padStart(13, '0')
            if (c.length == 13 && c.startsWith("0")) out += c.drop(1)
            if (c.length == 14 && c.startsWith("00")) out += c.drop(1)
        }
        forms(code)
        // A case or inner pack: the indicator digit says "a pack of", the next twelve are the unit's code.
        if (code.length == 14 && code[0] != '0' && isValid(code)) {
            val body = code.substring(1, 13)
            forms(body + checkDigit(body))
        }
        return out.toList()
    }
}
