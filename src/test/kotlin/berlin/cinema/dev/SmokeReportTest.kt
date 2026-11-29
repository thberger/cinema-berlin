package berlin.cinema.dev

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.service.RefreshTrigger
import berlin.cinema.service.buildSnapshot
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.fetched
import berlin.cinema.testsupport.showtime
import berlin.cinema.testsupport.testCatalog
import berlin.cinema.testsupport.unreachable
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The smoke check's summary, on made-up results: running it for real costs the sources ~40 requests. */
class SmokeReportTest {

    private val dates = listOf(FixtureTime.TODAY, FixtureTime.TOMORROW)

    @Test
    fun `the summary names each source's state, the merged program and a verdict`() {
        val kant = CinemaId("kant-kino")
        val results = dates.flatMap { date ->
            listOf(
                fetched(SourceId.YORCK, date, mapOf(kant to CinemaOutcome.Current(listOf(showtime("kant-kino", "Hamnet", "${date}T20:00", Version.OV, setOf("Drama")))))),
                unreachable(SourceId.CINEMAXX, date, "HTTP 401"),
            )
        }
        val snapshot = buildSnapshot(RefreshTrigger.ON_DEMAND, FixtureTime.NOW, FixtureTime.NOW, dates, testCatalog.cinemas, results, previous = null)

        val report = SmokeReport.render(snapshot, results, 42.seconds, withDetails = false)

        assertTrue(report.startsWith("Smoke check 2026-11-28 22:40 Berlin · 2026-11-28 and 2026-11-29 · program pages only"), report)
        assertTrue("  Yorck      current     cinema-days: 2 current, 0 not yet published, 0 stale, 0 unreachable · 2 showtimes, 1 films, 100% with genres" in report, report)
        assertTrue("  CinemaxX: 2026-11-28, 2026-11-29: unreachable: HTTP 401" in report, report)
        assertTrue("  2026-11-28: 1 showtimes at 1 of 48 cinemas · OV 1" in report, report)
        assertTrue(report.endsWith("Result: ATTENTION, CinemaxX unreachable."), report)
    }
}
