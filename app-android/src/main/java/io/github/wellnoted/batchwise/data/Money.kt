package io.github.wellnoted.batchwise.data

import io.github.wellnoted.batchwise.core.shopping.ListItem
import kotlin.math.roundToLong

object Money {
    /** 1234 → "$12.34". */
    fun format(cents: Long): String = "$" + (cents / 100) + "." + (cents % 100).toString().padStart(2, '0')

    /** "4.98" or "$4.98" → 498. Null for blank or unreadable input. */
    fun parse(text: String): Long? = text.trim().removePrefix("$").trim().toDoubleOrNull()?.takeIf { it >= 0 }?.let { (it * 100).roundToLong() }

    /** What an item costs: packages × the mapped product's price. Null when either is unknown. */
    fun itemCents(i: ListItem): Long? {
        val price = i.product?.priceCents ?: return null
        return price * (i.packages ?: return null)
    }
}
