package berlin.cinema.sources

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.SourceResult
import berlin.cinema.sources.berlinde.BerlinDeAdapter
import berlin.cinema.sources.berlinde.CinemaPageParser
import berlin.cinema.sources.berlinde.outcomeOn
import berlin.cinema.sources.uci.UciAdapter
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.Fixtures
import berlin.cinema.testsupport.mockHttpClient
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateRange
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** The causes that people get to read, from the sources that were seen to have them. */
class ProblemCauseTest {

    private val today = FixtureTime.TODAY
    private val fsk = checkNotNull(testCatalog[CinemaId("fsk")])
    private val page = CinemaPageParser.parse(Fixtures.text("berlinde/cinema-fsk-omu-multi-time-cells.html"), today)
    private val lastDay = page.screenings.maxOf { it.start.date }

    private fun causeOn(date: kotlinx.datetime.LocalDate, published: LocalDateRange) =
        assertIs<CinemaOutcome.Stale>(page.outcomeOn(date, published) { error("not needed") }).cause

    @Test
    fun `berlin de says whether it dropped the day or the cinema's list ends early`() {
        val published = today..lastDay.plus(3, DateTimeUnit.DAY)

        assertEquals(ProblemCause.DAY_DROPPED, causeOn(today.minus(1, DateTimeUnit.DAY), published))
        assertEquals(ProblemCause.ENDS_EARLIER, causeOn(lastDay.plus(1, DateTimeUnit.DAY), published))
    }

    @Test
    fun `a cinema whose page is gone, next to one that works`() = runTest {
        val other = checkNotNull(testCatalog[CinemaId("wolf")])
        val http = mockHttpClient { request ->
            if (request.url.encodedPath.endsWith("/" + fsk.externalIds.values.first())) respond("", HttpStatusCode.Gone)
            else respond(Fixtures.text("berlinde/cinema-fsk-omu-multi-time-cells.html"))
        }

        val result = BerlinDeAdapter(http, FixtureTime.clock, maxFilmPagesPerFetch = 0).fetch(listOf(today), listOf(fsk, other)).single()

        val outcome = assertIs<SourceResult.Fetched>(result).cinemas.getValue(fsk.id)
        assertEquals(ProblemCause.PAGE_REMOVED, assertIs<CinemaOutcome.Unreachable>(outcome).cause)
    }

    @Test
    fun `UCI's bot check is named as one`() = runTest {
        val uci = checkNotNull(testCatalog[CinemaId("uci-luxe-mercedes-platz")])
        val http = mockHttpClient { respond(Fixtures.text("uci/cloudflare-challenge.html")) }

        val result = UciAdapter(http, FixtureTime.clock).fetch(listOf(today), listOf(uci)).single()

        assertEquals(ProblemCause.BOT_CHECK, assertIs<SourceResult.Unreachable>(result).cause)
    }
}
