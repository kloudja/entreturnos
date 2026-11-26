package pt.escala.offline

import org.junit.Test
import org.junit.Assert.*
import escala.*
import java.time.*
import java.math.BigDecimal

class MonthPresentationTest {
    private fun shift(date: LocalDate, source: String = "source-1", minutes: Long? = 60) = Shift(source, APP_PERSON_KEY, date, date.atTime(8,0), date.atTime(9,0),60,0,minutes,"test",emptyList(),"$date-$source")
    @Test fun monthCountsDistinctDaysAndUsesActualCalendarLength() {
        val may = YearMonth.of(2032, 5)
        val date = may.atDay(7)
        val result = monthCoverage(listOf(shift(date),shift(date,"source-2"),shift(date.plusMonths(1))), may)
        assertEquals(MonthCoverage(1,31,3), result)
        assertEquals("1 de 31 dias do mês com turnos (3%)", result.text)
        assertEquals(29,monthCoverage(emptyList(),YearMonth.of(2024,2)).monthDays)
        assertEquals(28,monthCoverage(emptyList(),YearMonth.of(2023,2)).monthDays)
        assertEquals(0,monthCoverage(emptyList(),may).percent)
        assertEquals(100,monthCoverage((1..31).map { shift(may.atDay(it)) },may).percent)
    }
    @Test fun onlyConfiguredPersonAndSelectedMonthProducePlainLanguageNotices() {
        val may = YearMonth.of(2032,5)
        val warnings = listOf(
            ParseWarning("source-1",1,"AF3","INVALID_DAY",month=may),
            ParseWarning("source-1",1,"AF5","CODE_WITHOUT_VALID_DAY","someone-else",may),
            ParseWarning("source-1",2,"AF4","CODE_WITHOUT_VALID_DAY",APP_PERSON_KEY,may.minusMonths(1)),
            ParseWarning("source-1",1,"H4","UNKNOWN_OR_AMBIGUOUS_CODE",APP_PERSON_KEY,may,may.atDay(7)),
            ParseWarning("source-1",1,null,"HIDDEN_SHEET_SKIPPED",APP_PERSON_KEY,may))
        val snapshot = Snapshot(listOf(SourceData("source-1",ParseResult(emptyList(),warnings,1,1),0)))
        val notes = personalNotices(snapshot,may)
        assertEquals(1,notes.size)
        assertEquals(may.atDay(7),notes.single().date)
        assertFalse(notes.single().message.contains("célula"))
        assertFalse(notes.single().message.contains("UNKNOWN"))
        assertTrue(personalNotices(snapshot,may,"source-2").isEmpty())
    }
    @Test fun dailyAmountsSumExactlyToEachMonthlySubtotalAndOverallTotal() {
        val date = LocalDate.of(2032,5,7)
        val entries = listOf(shift(date,minutes=1),shift(date.plusDays(1),minutes=1),shift(date.plusDays(1),"source-2",1))
        val settings = Settings()
        val daily = dailyEarnings(entries,settings)
        assertEquals(BigDecimal("0.27"),daily[date])
        assertEquals(BigDecimal("0.53"),daily[date.plusDays(1)])
        assertEquals(monthlyEarnings(entries,settings),daily.values.fold(BigDecimal.ZERO.setScale(2)) { a,b -> a + b!! })
        val local = dailyEarnings(entries.filter { it.sourceId == "source-1" },settings)
        assertEquals(BigDecimal("0.26"),local[date.plusDays(1)])
    }
    @Test fun unknownWorkMinutesDoNotInventDailyPay() {
        val date = LocalDate.of(2032,5,7)
        assertNull(dailyEarnings(listOf(shift(date,minutes=null)),Settings())[date])
    }
    @Test fun centAllocationIsStableForUnorderedDaysAndDifferentPrices() {
        val start = LocalDate.of(2032, 5, 1)
        // Integer rational cents provide an independent oracle, including exact half cents.
        for ((rate1, rate2) in listOf(30L to 90L, 1600L to 2057L, 0L to 1L, 999999L to 1750L)) {
            val settings = Settings(rate1Cents = rate1, rate2Cents = rate2)
            val entries = (0..30).flatMap { day -> listOf(
                shift(start.plusDays(day.toLong()), minutes = (day * 17 + 1).toLong()),
                shift(start.plusDays(day.toLong()), "source-2", (day * 13 + 7).toLong())) }
            var expectedCents = 0L
            entries.groupBy { it.sourceId }.forEach { (source, local) ->
                val cents = (local.sumOf { it.workedMinutes!! } * settings.rate(source) + 30) / 60
                expectedCents += cents
                assertEquals(BigDecimal.valueOf(cents, 2), dailyEarnings(local.reversed(), settings).values.reduce { a, b -> a!! + b!! })
            }
            val daily = dailyEarnings(entries.reversed(), settings)
            assertEquals(dailyEarnings(entries, settings), daily)
            assertEquals(BigDecimal.valueOf(expectedCents, 2), monthlyEarnings(entries, settings))
            assertEquals(monthlyEarnings(entries, settings), daily.values.reduce { a, b -> a!! + b!! })
        }
    }
    @Test fun unknownPauseKeepsKnownDaysAndOtherLocationWithoutFabricatingTotals() {
        val date = LocalDate.of(2032, 5, 7)
        val entries = listOf(shift(date, minutes = 1), shift(date.plusDays(1), minutes = null),
            shift(date.plusDays(1), "source-2", 60))
        val settings = Settings(rate2Cents = 2050)
        assertNull(acceptedMinutes(entries))
        assertNull(monthlyEarnings(entries, settings))
        assertEquals(BigDecimal("0.27"), dailyEarnings(entries, settings)[date])
        assertNull(dailyEarnings(entries, settings)[date.plusDays(1)])
        assertEquals(BigDecimal("20.50"), monthlyEarnings(entries.filter { it.sourceId == "source-2" }, settings))
    }
}
