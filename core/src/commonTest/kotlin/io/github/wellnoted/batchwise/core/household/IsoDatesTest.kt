package io.github.wellnoted.batchwise.core.household

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class IsoDatesTest {
    @Test
    fun crossesMonthsYearsAndLeapDays() {
        assertEquals("2026-11-01", IsoDates.plusDays("2026-10-31", 1))
        assertEquals("2027-01-01", IsoDates.plusDays("2026-12-31", 1))
        assertEquals("2028-02-29", IsoDates.plusDays("2028-03-01", -1))
        assertEquals("2026-02-28", IsoDates.plusDays("2026-03-01", -1))
        assertEquals("1970-01-01", IsoDates.plusDays("1969-12-31", 1))
        assertEquals("2026-10-19", IsoDates.plusDays("2026-10-26", -7))
    }

    @Test
    fun rangesAreInclusive() {
        assertEquals(listOf("2026-10-30", "2026-10-31", "2026-11-01"), IsoDates.range("2026-10-30", "2026-11-01"))
        assertEquals(listOf("2026-10-30"), IsoDates.range("2026-10-30", "2026-10-30"))
        assertTrue(IsoDates.range("2026-10-31", "2026-10-30").isEmpty())
        assertFailsWith<IllegalArgumentException> { IsoDates.range("2026-13-01", "2026-13-02") }
    }
}
