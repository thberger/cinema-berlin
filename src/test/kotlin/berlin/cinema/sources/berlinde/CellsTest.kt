package berlin.cinema.sources.berlinde

import berlin.cinema.testsupport.FixtureTime
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CellsTest {

    @Test
    fun `a date cell has a German weekday and a two-digit year`() {
        assertEquals(RowDate(LocalDate(2026, 11, 28), weekdayMatches = true), RowDate.parse("Sa, 28.11.26", FixtureTime.TODAY))
        assertEquals(RowDate(LocalDate(2026, 12, 2), weekdayMatches = true), RowDate.parse(" Mi, 02.12.26 ", FixtureTime.TODAY))
    }

    @Test
    fun `a film week across New Year resolves each two-digit year to the year nearest today`() {
        val newYearsEve = LocalDate(2026, 12, 31)

        assertEquals(RowDate(LocalDate(2026, 12, 31), weekdayMatches = true), RowDate.parse("Do, 31.12.26", newYearsEve))
        assertEquals(RowDate(LocalDate(2027, 1, 1), weekdayMatches = true), RowDate.parse("Fr, 01.01.27", newYearsEve))
        // A page fetched on New Year's Day can still show the old year's last day.
        assertEquals(LocalDate(2026, 12, 31), RowDate.parse("Do, 31.12.26", LocalDate(2027, 1, 1))?.date)
        // Even a century boundary works.
        assertEquals(LocalDate(2100, 1, 1), RowDate.parse("Fr, 01.01.00", LocalDate(2099, 12, 31))?.date)
    }

    @Test
    fun `a weekday that doesn't match the date is flagged but the date is kept`() {
        assertEquals(RowDate(LocalDate(2026, 11, 28), weekdayMatches = false), RowDate.parse("So, 28.11.26", FixtureTime.TODAY))
    }

    @Test
    fun `anything else is not a date cell`() {
        listOf("", "Sa 28.11.26", "Sat, 28.11.26", "Sa, 28.11.2026", "Sa, 31.02.26", "Tag").forEach {
            assertNull(RowDate.parse(it, FixtureTime.TODAY), "'$it'")
        }
    }

    @Test
    fun `a times cell splits on commas and keeps each time's own suffix`() {
        val unreadable = mutableListOf<String>()

        val entries = TimeEntry.parseCell("11:00 (OV), 13:00,16:45 (DFmEnglU), 25:00, abends") { unreadable += it }

        assertEquals(
            listOf(TimeEntry(LocalTime(11, 0), "OV"), TimeEntry(LocalTime(13, 0), null), TimeEntry(LocalTime(16, 45), "DFmEnglU")),
            entries,
        )
        assertEquals(listOf("25:00", "abends"), unreadable)
    }

    @Test
    fun `a midnight show stays on its row's day`() {
        assertEquals(TimeEntry(LocalTime(23, 59), "OmenglU"), TimeEntry.parse("23:59 (OmenglU)"))
    }

    @Test
    fun `times that run backwards in a cell continue on the next day`() {
        val saturday = LocalDate(2026, 11, 28)
        val times = listOf(LocalTime(22, 30), LocalTime(23, 59), LocalTime(0, 15), LocalTime(1, 30))

        assertEquals(
            listOf(LocalDateTime(2026, 11, 28, 22, 30), LocalDateTime(2026, 11, 28, 23, 59), LocalDateTime(2026, 11, 29, 0, 15), LocalDateTime(2026, 11, 29, 1, 30)),
            startsOf(saturday, times),
        )
        assertEquals(listOf(LocalDateTime(2026, 11, 28, 0, 15)), startsOf(saturday, listOf(LocalTime(0, 15))))
    }
}
