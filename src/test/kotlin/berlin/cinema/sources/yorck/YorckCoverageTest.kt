package berlin.cinema.sources.yorck

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** The horizon rule on small hand-made snapshots. Saturday 2026-11-28 is the snapshot day unless said otherwise. */
class YorckCoverageTest {

    private val saturday = LocalDate(2026, 11, 28)
    private val sunday = LocalDate(2026, 11, 29)
    private val wednesday = LocalDate(2026, 12, 2)
    private val thursday = LocalDate(2026, 12, 3)

    private val fourCinemas = listOf("1001", "1002", "1003", "1004")

    private fun session(cinema: String, day: LocalDate, hour: Int = 20) = YorckSession(
        id = "$cinema-${day.day}$hour",
        cinemaVistaId = cinema,
        start = day.atTime(LocalTime(hour, 0)),
        film = YorckFilm("Film", filmId = "HO1", filmSlug = "film", bookingUrl = null, mainGenres = emptySet()),
        format = YorckFormats.classify(listOf("DF")),
    )

    /** Every cinema plays on each of [days]. */
    private fun fullProgram(days: Iterable<LocalDate>) = days.flatMap { day -> fourCinemas.map { session(it, day) } }

    @Test
    fun `late in the evening the run starts tomorrow and today still counts as covered`() {
        val sessions = listOf(session("1003", saturday, hour = 22)) +
            fullProgram(sunday..wednesday) +
            session("1001", thursday) // a presale

        val coverage = YorckCoverage.from(sessions, snapshotDay = saturday)

        assertEquals(wednesday, coverage.horizon)
        assertEquals(DayCoverage.Covered, coverage.forDate(saturday))
        assertEquals(DayCoverage.Covered, coverage.forDate(wednesday))
        assertIs<DayCoverage.NotYetPublished>(coverage.forDate(thursday))
    }

    @Test
    fun `a busy presale day weeks ahead does not extend the horizon`() {
        val sessions = fullProgram(saturday..wednesday) + fullProgram(listOf(LocalDate(2026, 12, 24)))

        val coverage = YorckCoverage.from(sessions, snapshotDay = saturday)

        assertEquals(wednesday, coverage.horizon)
        assertIs<DayCoverage.NotYetPublished>(coverage.forDate(LocalDate(2026, 12, 24)))
    }

    @Test
    fun `a day on which only a minority of cinemas plays ends the regular program`() {
        // Two of four cinemas is still half, so Thursday counts; one of four on Friday does not.
        val sessions = fullProgram(saturday..wednesday) +
            listOf(session("1001", thursday), session("1002", thursday), session("1001", LocalDate(2026, 12, 4)))

        assertEquals(thursday, YorckCoverage.from(sessions, snapshotDay = saturday).horizon)
    }

    @Test
    fun `Wednesday night before the next week is out nothing can be verified`() {
        val sessions = listOf(session("1001", wednesday, hour = 23), session("1002", thursday), session("1003", LocalDate(2026, 12, 6)))

        val coverage = YorckCoverage.from(sessions, snapshotDay = wednesday)

        assertNull(coverage.horizon)
        assertIs<DayCoverage.NotVerifiable>(coverage.forDate(wednesday))
        assertIs<DayCoverage.NotYetPublished>(coverage.forDate(thursday))
    }

    @Test
    fun `a day before the snapshot is never covered`() {
        val coverage = YorckCoverage.from(fullProgram(saturday..wednesday), snapshotDay = saturday)

        assertIs<DayCoverage.NotVerifiable>(coverage.forDate(LocalDate(2026, 11, 27)))
    }

    @Test
    fun `an empty snapshot covers nothing`() {
        val coverage = YorckCoverage.from(emptyList(), snapshotDay = saturday)

        assertNull(coverage.horizon)
        assertIs<DayCoverage.NotVerifiable>(coverage.forDate(saturday))
        assertIs<DayCoverage.NotYetPublished>(coverage.forDate(sunday))
    }

    @Test
    fun `cinemas with sessions anywhere in the snapshot are remembered`() {
        val sessions = fullProgram(saturday..wednesday) + session("1099", LocalDate(2027, 1, 5))

        assertEquals((fourCinemas + "1099").toSet(), YorckCoverage.from(sessions, saturday).cinemasWithSessions)
    }
}
