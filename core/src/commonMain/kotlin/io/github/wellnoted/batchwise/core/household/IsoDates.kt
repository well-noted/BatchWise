package io.github.wellnoted.batchwise.core.household

/** Calendar arithmetic on [IsoDate] strings, without a date library (core is multiplatform). */
object IsoDates {
    /** [date] moved by [days] (negative goes back). */
    fun plusDays(date: IsoDate, days: Int): IsoDate = fromEpochDay(toEpochDay(requireIsoDate(date)) + days)

    /** Days from [from] to [to]: positive when [to] is later. */
    fun daysBetween(from: IsoDate, to: IsoDate): Int = (toEpochDay(requireIsoDate(to)) - toEpochDay(requireIsoDate(from))).toInt()

    /** Every date from [from] to [to], inclusive; empty when [to] is before [from]. */
    fun range(from: IsoDate, to: IsoDate): List<IsoDate> {
        val a = toEpochDay(requireIsoDate(from))
        val b = toEpochDay(requireIsoDate(to))
        return (a..b).map(::fromEpochDay)
    }

    // Days since 1970-01-01 in the proleptic Gregorian calendar (H. Hinnant's civil-date algorithms).
    private fun toEpochDay(d: IsoDate): Long {
        var y = d.substring(0, 4).toLong()
        val m = d.substring(5, 7).toLong()
        val day = d.substring(8, 10).toLong()
        require(m in 1..12 && day in 1..31) { "not a date: '$d'" }
        if (m <= 2) y -= 1
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }

    private fun fromEpochDay(n: Long): IsoDate {
        val z = n + 719468
        val era = (if (z >= 0) z else z - 146096) / 146097
        val doe = z - era * 146097
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val y = yoe + era * 400 + (if (m <= 2) 1 else 0)
        return "${y.toString().padStart(4, '0')}-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}"
    }
}
