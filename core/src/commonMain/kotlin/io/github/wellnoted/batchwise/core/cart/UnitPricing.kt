package io.github.wellnoted.batchwise.core.cart

import io.github.wellnoted.batchwise.core.units.Dimension
import io.github.wellnoted.batchwise.core.units.MeasureUnit
import io.github.wellnoted.batchwise.core.units.Quantity
import io.github.wellnoted.batchwise.core.units.UnitSystem
import kotlin.math.abs
import kotlin.math.roundToLong

/** What a size measures. Prices are only comparable within one kind. */
enum class SizeKind { WEIGHT, VOLUME, COUNT }

/**
 * A price normalized to a standard unit: cents per [unit] (oz for weight, fl oz for volume, count for countable).
 * [perLbCents] is also set for weight, since shelf tags and bulk buying think in pounds.
 */
data class NormalizedPrice(
    val kind: SizeKind,
    val unit: UnitPriceUnit,
    val cents: Double,
    val perLbCents: Double? = null,
)

/** Products in one line (same name apart from the size), cheapest unit price first. [bestIndex] is the best-value size in stock, if any. */
data class SizeGroup<T>(val line: String, val members: List<T>, val bestIndex: Int?)

/** Unit prices that compare across sizes of the same item. Pure: no clock, no network. */
object UnitPricing {
    /** A recorded price older than this many days is flagged stale. */
    const val STALE_AFTER_DAYS = 14

    private const val OZ_PER_LB = 16.0

    /** Null when the price or size is missing, or the size is not positive: callers report "unit price unknown", never a guess. */
    fun normalize(priceCents: Long?, size: Quantity?): NormalizedPrice? {
        if (priceCents == null || size == null) return null
        val (cents, unit) = UnitPrice.of(priceCents, size) ?: return null
        return when (unit) {
            UnitPriceUnit.OZ, UnitPriceUnit.LB -> NormalizedPrice(SizeKind.WEIGHT, UnitPriceUnit.OZ, cents, cents * OZ_PER_LB)
            UnitPriceUnit.FL_OZ -> NormalizedPrice(SizeKind.VOLUME, UnitPriceUnit.FL_OZ, cents)
            UnitPriceUnit.COUNT -> NormalizedPrice(SizeKind.COUNT, UnitPriceUnit.COUNT, cents)
        }
    }

    fun kindOf(size: Quantity): SizeKind = when (size.unit.dimension) {
        Dimension.MASS -> SizeKind.WEIGHT
        Dimension.VOLUME -> SizeKind.VOLUME
        Dimension.COUNT -> SizeKind.COUNT
    }

    /** "$0.25/oz ($4.00/lb)", "$0.88/100 g", "$0.12/fl oz", "$0.20/count". */
    fun unitText(n: NormalizedPrice, system: UnitSystem): String = when (n.kind) {
        SizeKind.WEIGHT -> if (system == UnitSystem.US) "${dollars(n.cents)}/oz (${dollars(n.perLbCents!!)}/lb)"
        else "${dollars(n.cents / MeasureUnit.OZ.toBase * 100)}/100 g"
        SizeKind.VOLUME -> if (system == UnitSystem.US) "${dollars(n.cents)}/fl oz"
        else "${dollars(n.cents / MeasureUnit.FL_OZ.toBase * 100)}/100 ml"
        SizeKind.COUNT -> "${dollars(n.cents)}/count"
    }

    /** "2 lb", "24 oz", "64 fl oz", "18 count"; metric turns weight into g/kg and volume into ml/L. */
    fun sizeText(size: Quantity, system: UnitSystem): String = when (kindOf(size)) {
        SizeKind.WEIGHT -> {
            val g = size.amount * size.unit.toBase
            if (system == UnitSystem.US) {
                val oz = g / MeasureUnit.OZ.toBase
                if (oz >= OZ_PER_LB) "${num(oz / OZ_PER_LB)} lb" else "${num(oz)} oz"
            } else if (g >= 1000) "${num(g / 1000)} kg" else "${num(g)} g"
        }
        SizeKind.VOLUME -> {
            val ml = size.amount * size.unit.toBase
            if (system == UnitSystem.US) "${num(ml / MeasureUnit.FL_OZ.toBase)} fl oz"
            else if (ml >= 1000) "${num(ml / 1000)} L" else "${num(ml)} ml"
        }
        SizeKind.COUNT -> "${num(size.amount)} count"
    }

    /**
     * Cheapest unit price first. Sizes of different kinds are never compared:
     * kinds appear in the order their first item does, and items with no unit
     * price go last in their original order.
     */
    fun <T> sortByUnitPrice(items: List<T>, price: (T) -> NormalizedPrice?): List<T> {
        val kindOrder = items.mapNotNull { price(it)?.kind }.distinct()
        return items.sortedWith(
            compareBy<T> { price(it)?.kind?.let(kindOrder::indexOf) ?: Int.MAX_VALUE }
                .thenBy { price(it)?.cents ?: Double.MAX_VALUE },
        )
    }

    /** The product-line key: the name without its size, e.g. "Great Value Large White Eggs, 18 Count" → "great value large white eggs". */
    fun lineKey(name: String): String = name.lowercase()
        .replace(PackageSize.MULTIPACK, " ")
        .replace(PackageSize.PATTERN, " ")
        .replace(Regex("""\b(pack|pk|family|size|bulk)\b"""), " ")
        .replace(Regex("""[^a-z0-9']+"""), " ")
        .trim()
        .replace(Regex("""\s+"""), " ")

    /**
     * Groups sizes of one product line together, in order of each line's first
     * appearance. Within a line the cheapest unit price comes first; [bestIndex]
     * is the cheapest in-stock size of the line's first kind (stock unknown counts as in stock).
     */
    fun <T> groupSizes(
        items: List<T>,
        name: (T) -> String,
        price: (T) -> NormalizedPrice?,
        inStock: (T) -> Boolean?,
    ): List<SizeGroup<T>> =
        items.groupBy { lineKey(name(it)).ifEmpty { name(it).lowercase() } }.map { (line, members) ->
            val sorted = sortByUnitPrice(members, price)
            val kind = sorted.firstNotNullOfOrNull { price(it)?.kind }
            val best = sorted.indexOfFirst { price(it)?.kind == kind && kind != null && inStock(it) != false }.takeIf { it >= 0 }
            SizeGroup(line, sorted, best)
        }

    /** Whole days from [recordedIso] to [todayIso] (yyyy-MM-dd), or null when either is not a date. */
    fun daysBetween(recordedIso: String?, todayIso: String): Int? {
        val a = epochDay(recordedIso) ?: return null
        val b = epochDay(todayIso) ?: return null
        return (b - a).toInt()
    }

    /** True when the price was recorded more than [STALE_AFTER_DAYS] days before [todayIso]. An unknown date counts as stale. */
    fun isStale(recordedIso: String?, todayIso: String): Boolean =
        daysBetween(recordedIso, todayIso)?.let { it > STALE_AFTER_DAYS } ?: true

    private fun epochDay(iso: String?): Long? {
        val m = Regex("""(\d{4})-(\d{2})-(\d{2})""").matchEntire(iso?.trim().orEmpty()) ?: return null
        val (y0, mo, d) = m.destructured.let { (a, b, c) -> Triple(a.toLong(), b.toInt(), c.toInt()) }
        if (mo !in 1..12 || d !in 1..31) return null
        val y = if (mo <= 2) y0 - 1 else y0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (if (mo > 2) mo - 3 else mo + 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }

    private fun dollars(cents: Double): String {
        val thousandths = (abs(cents) * 10).roundToLong() // cents → tenths of a cent
        val whole = thousandths / 1000
        val frac = (thousandths % 1000).toString().padStart(3, '0').let { if (it.endsWith("0")) it.dropLast(1) else it }
        return "$$whole.$frac"
    }

    private fun num(v: Double): String {
        val r = (v * 100).roundToLong() / 100.0
        return if (r == r.toLong().toDouble()) r.toLong().toString() else r.toString().trimEnd('0')
    }
}
