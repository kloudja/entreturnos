package pt.escala.offline

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

class ShiftCalendarPresentationTest {
    @Test fun mondayFirstGridCoversLeapDayAndNeverAddsAnUnnecessaryWeek() {
        val ordinary = calendarWeeks(YearMonth.of(2021, 2))
        assertEquals(4, ordinary.size)
        assertEquals(LocalDate.of(2021, 2, 1), ordinary.first().first())
        assertEquals(LocalDate.of(2021, 2, 28), ordinary.last().last())

        val leap = calendarWeeks(YearMonth.of(2024, 2))
        assertEquals(5, leap.size)
        assertEquals(LocalDate.of(2024, 1, 29), leap.first().first())
        assertEquals(LocalDate.of(2024, 2, 29), leap.last()[3])
        assertEquals(LocalDate.of(2024, 3, 3), leap.last().last())
        leap.forEach { week -> assertEquals(DayOfWeek.values().toList(), week.map(LocalDate::getDayOfWeek)) }
    }

    @Test fun sixWeekMonthContinuesAcrossTheYearBoundary() {
        val days = calendarWeeks(YearMonth.of(2024, 12)).flatten()
        val expectedStart = LocalDate.of(2024, 11, 25)
        assertEquals(List(42) { index -> expectedStart.plusDays(index.toLong()) }, days)
        assertEquals(LocalDate.of(2025, 1, 5), days.last())
    }

    @Test fun standaloneWeekKeepsMondayAndSundayAcrossTheYearBoundary() {
        val date = LocalDate.of(2027, 1, 1)
        val days = calendarWeek(date)
        assertEquals(LocalDate.of(2026, 12, 28), days.first())
        assertEquals(LocalDate.of(2027, 1, 3), days.last())
        assertEquals(date, days[4])
    }

    @Test fun acceptedOvernightOverlapMarkersMatchImportAndIgnoreTouchingIntervals() {
        val thursday = LocalDate.of(2032, 5, 6)
        val friday = thursday.plusDays(1)
        val overnight = testShift(thursday, "22:00", "05:00")
        val overlapping = testShift(friday, "04:30", "06:00", source = "source-2")
        val following = testShift(friday, "06:00", "12:00")
        assertEquals(setOf(thursday, friday), calendarConflictDays(listOf(following, overlapping, overnight)))
        assertEquals(emptySet<LocalDate>(), calendarConflictDays(listOf(overnight, following, overnight)))
        assertEquals(emptySet<LocalDate>(), calendarConflictDays(listOf(overlapping, following)))
    }

    @Test fun selectionPrefersExplicitDayThenLisbonTodayThenAnInMonthShift() {
        val today = Instant.parse("2026-03-31T23:30:00Z").atZone(LISBON).toLocalDate()
        val april = YearMonth.of(2026, 4)
        val may = april.plusMonths(1)
        val chosen = april.atDay(29)
        val scheduled = setOf(may.atDay(22), april.atDay(21), may.atDay(6))
        assertEquals(april.atDay(1), today)
        assertEquals(chosen, calendarSelectedDate(april, today, chosen, scheduled))
        assertEquals(today, calendarSelectedDate(april, today, null, scheduled))
        assertEquals(may.atDay(6), calendarSelectedDate(may, today, chosen, scheduled))
        assertEquals(may.atDay(1), calendarSelectedDate(may, today, chosen, emptySet()))
    }
}
