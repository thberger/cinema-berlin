package berlin.cinema.service

import berlin.cinema.domain.CinemaId
import berlin.cinema.testsupport.testCatalog
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ShowtimeQueryTest {

    /** Saturday 2026-11-28, 19:00 in Berlin. */
    private val evening = Instant.parse("2026-11-28T18:00:00Z")
    private val saturday = LocalDate(2026, 11, 28)
    private val sunday = LocalDate(2026, 11, 29)

    private fun at(date: LocalDate, hour: Int, minute: Int = 0) = LocalDateTime(date, LocalTime(hour, minute))

    @Test
    fun `by default the window runs from 15 minutes from now for two hours`() {
        assertEquals(TimeWindow(saturday, from = at(saturday, 19, 15), until = at(saturday, 21, 0)), ShowtimeQuery().window(evening))
    }

    @Test
    fun `the window's ends are whole minutes, rounded inwards`() {
        val oddSecond = Instant.parse("2026-11-28T18:00:07.986Z")

        assertEquals(TimeWindow(saturday, from = at(saturday, 19, 16), until = at(saturday, 21, 0)), ShowtimeQuery().window(oddSecond))
        assertEquals(at(saturday, 19, 1), ShowtimeQuery(minLead = Duration.ZERO).window(oddSecond).from)
    }

    @Test
    fun `the typical question - no lead, until 22 30`() {
        val window = ShowtimeQuery(minLead = Duration.ZERO, until = LocalTime(22, 30)).window(evening)

        assertEquals(TimeWindow(saturday, from = at(saturday, 19, 0), until = at(saturday, 22, 30)), window)
    }

    @Test
    fun `a later from moves the window, an earlier one never shows started showings`() {
        assertEquals(
            TimeWindow(saturday, from = at(saturday, 20, 0), until = at(saturday, 22, 0)),
            ShowtimeQuery(from = LocalTime(20, 0)).window(evening),
        )
        assertEquals(at(saturday, 19, 15), ShowtimeQuery(from = LocalTime(10, 0)).window(evening).from)
    }

    @Test
    fun `an until before 06 00 and earlier than from is the night after the day`() {
        val window = ShowtimeQuery(from = LocalTime(22, 0), until = LocalTime(1, 0)).window(evening)

        assertEquals(at(sunday, 1, 0), window.until)
        assertEquals(listOf(saturday, sunday), window.dates)
    }

    @Test
    fun `an until earlier than now during the day is an empty window, not tomorrow`() {
        val window = ShowtimeQuery(until = LocalTime(18, 0)).window(evening)

        assertEquals(at(saturday, 18, 0), window.until)
        assertEquals(emptyList(), window.dates)
        assertFalse(at(saturday, 18, 30) in window)
    }

    @Test
    fun `a later day without from is the whole day, with from it is two hours`() {
        val wholeDay = ShowtimeQuery(date = sunday).window(evening)
        assertEquals(at(sunday, 0, 0), wholeDay.from)
        assertEquals(LocalDateTime(sunday, LocalTime(23, 59, 59)), wholeDay.until)

        val evening2 = ShowtimeQuery(date = sunday, from = LocalTime(20, 0)).window(evening)
        assertEquals(TimeWindow(sunday, from = at(sunday, 20, 0), until = at(sunday, 22, 0)), evening2)
    }

    @Test
    fun `the default two hours run past midnight, and stay two hours on the night the clocks change`() {
        val lateNight = Instant.parse("2026-11-28T22:30:00Z") // 23:30 in Berlin
        assertEquals(at(sunday, 1, 30), ShowtimeQuery(minLead = Duration.ZERO).window(lateNight).until)

        // Summer time starts on 2027-03-28 at 02:00, which becomes 03:00. 00:30 + 2 h is 03:30.
        val dstNight = Instant.parse("2027-03-27T23:30:00Z")
        assertEquals(at(LocalDate(2027, 3, 28), 3, 30), ShowtimeQuery(minLead = Duration.ZERO).window(dstNight).until)
    }

    @Test
    fun `the lead time can't be negative`() {
        assertFailsWith<IllegalArgumentException> { ShowtimeQuery(minLead = (-5).minutes) }
    }

    @Test
    fun `districts accept Bezirke and Ortsteile in any spelling, and reject unknown names with the known ones`() {
        val area = Area.districts(listOf("kreuzberg", "Neukoelln"), testCatalog)

        assertEquals(Area.Districts(setOf("Kreuzberg", "Neukölln")), area)
        assertTrue(cinema("yorck") in area)
        assertTrue(cinema("passage") in area)
        assertFalse(cinema("kant-kino") in area)

        val error = assertFailsWith<IllegalArgumentException> { Area.districts(listOf("Kreutzberg"), testCatalog) }
        assertTrue("Unknown district Kreutzberg" in error.message.orEmpty())
        assertTrue("Friedrichshain-Kreuzberg" in error.message.orEmpty())
    }

    @Test
    fun `Mitte is the Bezirk, with Tiergarten and Wedding`() {
        val mitte = Area.districts(listOf("Mitte"), testCatalog)

        assertTrue(cinema("cinemaxx-potsdamer-platz") in mitte)
        assertTrue(cinema("arsenal") in mitte)
    }

    @Test
    fun `inside the ring follows cinemas yaml`() {
        assertTrue(cinema("kant-kino") in Area.InsideRing)
        assertFalse(cinema("cosima") in Area.InsideRing)
    }

    private fun cinema(id: String) = checkNotNull(testCatalog[CinemaId(id)])
}
