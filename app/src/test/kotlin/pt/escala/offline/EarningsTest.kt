package pt.escala.offline

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import escala.Shift
import java.time.LocalDate

class EarningsTest {
    @Test fun ratesAcceptPortugueseDecimalsAndRejectInvalidValues() {
        assertEquals(1600L, parseRateCents("16")); assertEquals(1650L, parseRateCents("16,50"))
        assertEquals(1650L, parseRateCents("16.50")); assertEquals(0L, parseRateCents("0"))
        for (invalid in listOf("", "-1", "1,234", "1.000,00", "NaN", "10000", "16e2")) assertNull(parseRateCents(invalid))
    }
    @Test fun actualMinutesAndHalfUpRoundingAreUsed() {
        assertEquals(BigDecimal("72.00"), earnings(270, 1600))
        assertEquals(BigDecimal("0.27"), earnings(1, 1600))
        assertEquals(BigDecimal("0.00"), earnings(0, 1600))
        assertNull(earnings(null, 1600))
    }
    private fun shift(id: String, minutes: Long?) = LocalDate.of(2032, 5, 7).let { date -> Shift(id, "test", date, date.atTime(8,0), date.atTime(9,0),60,0,minutes,"test",emptyList(),id) }
    @Test fun sourcesArePricedSeparatelyBeforeSumming() {
        val settings = Settings(rate1Cents = 2000, rate2Cents = 1600)
        assertEquals(BigDecimal("414.00"), monthlyEarnings(listOf(shift("source-1",810),shift("source-2",540)), settings))
        assertEquals(BigDecimal("0.54"), monthlyEarnings(listOf(shift("source-1",1),shift("source-2",1)), Settings()))
    }
    @Test fun unconfirmedMinutesNeverBecomeAnAmount() {
        assertNull(monthlyEarnings(listOf(shift("source-1",60),shift("source-2",null)), Settings()))
    }
    @Test fun exactHalfCentRoundsUpOncePerLocationAndNotPerShift() {
        val settings = Settings(rate1Cents = 30, rate2Cents = 90)
        assertEquals(BigDecimal("0.01"), earnings(1, 30)) // Exactly 0.005 EUR.
        assertEquals(BigDecimal("0.02"), earnings(1, 90)) // Exactly 0.015 EUR.
        val first = listOf(shift("source-1", 1), shift("source-1", 1))
        assertEquals(BigDecimal("0.01"), monthlyEarnings(first, settings))
        assertEquals(BigDecimal("0.03"), monthlyEarnings(listOf(first.first(), shift("source-2", 1)), settings))
    }
    @Test fun emptyMonthZeroRateAndRateBoundariesAreExplicit() {
        assertEquals(1600L, Settings().rate1Cents)
        assertEquals(1600L, Settings().rate2Cents)
        assertEquals(999999L, parseRateCents("9999,99"))
        assertEquals(BigDecimal("0.00"), monthlyEarnings(emptyList(), Settings()))
        assertTrue(dailyEarnings(emptyList(), Settings()).isEmpty())
        assertEquals(BigDecimal("0.00"), monthlyEarnings(listOf(shift("source-1", 127)), Settings(rate1Cents = 0)))
        assertNull(monthlyEarnings(listOf(shift("source-1", null)), Settings(rate1Cents = 0)))
    }
}
