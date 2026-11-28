package berlin.cinema.sources.cinestar

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.sources.cinestar.CineStarFixtures.CUBIX
import berlin.cinema.sources.cinestar.CineStarFixtures.HTML_PAGE
import berlin.cinema.sources.cinestar.CineStarFixtures.KULTURBRAUEREI
import berlin.cinema.sources.cinestar.CineStarFixtures.cubix
import berlin.cinema.sources.cinestar.CineStarFixtures.kulturbrauerei
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.FixtureTime.TODAY
import berlin.cinema.testsupport.FixtureTime.TOMORROW
import berlin.cinema.testsupport.mockHttpClient
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CineStarAdapterTest {

    private val cubixUrl = "https://www.cinestar.de/api/cinema/3/show/?appVersion=1.6.0"
    private val kulturbrauereiUrl = "https://www.cinestar.de/api/cinema/9/show/?appVersion=1.6.0"

    /** Answers each cinema's API URL from [bodies]; anything else is a 404. */
    private fun MockRequestHandleScope.respondFrom(request: HttpRequestData, bodies: Map<String, Pair<HttpStatusCode, String>>): HttpResponseData {
        val (status, body) = bodies[request.url.toString()] ?: (HttpStatusCode.NotFound to "")
        return respond(body, status, headersOf(HttpHeaders.ContentType, "application/json"))
    }

    private fun fetch(
        bodies: Map<String, Pair<HttpStatusCode, String>>,
        dates: List<LocalDate> = listOf(TODAY, TOMORROW),
    ): List<SourceResult> {
        val http = mockHttpClient { request -> respondFrom(request, bodies) }
        return runBlocking { CineStarAdapter(http, FixtureTime.clock).fetch(dates, listOf(cubix, kulturbrauerei)) }
    }

    private fun ok(fixture: String) = HttpStatusCode.OK to CineStarFixtures.text(fixture)

    @Test
    fun `both cinemas are fetched one after another from the JSON API`() {
        val requests = mutableListOf<HttpRequestData>()
        val inFlight = AtomicInteger()
        val maxInFlight = AtomicInteger()
        val http = mockHttpClient { request ->
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet()) { a, b -> maxOf(a, b) }
            delay(20) // a parallel implementation would start the second request meanwhile
            requests += request
            inFlight.decrementAndGet()
            respondFrom(request, mapOf(cubixUrl to ok(CUBIX), kulturbrauereiUrl to ok(KULTURBRAUEREI)))
        }

        val results = runBlocking { CineStarAdapter(http, FixtureTime.clock).fetch(listOf(TODAY, TOMORROW), listOf(cubix, kulturbrauerei)) }

        assertEquals(listOf(cubixUrl, kulturbrauereiUrl), requests.map { it.url.toString() })
        assertTrue(requests.all { it.headers[HttpHeaders.Accept] == "application/json" })
        assertEquals(1, maxInFlight.get())

        assertEquals(listOf(TODAY, TOMORROW), results.map { it.date })
        val counts = results.map { result ->
            assertIs<SourceResult.Fetched>(result).cinemas.mapValues { (_, outcome) -> assertIs<CinemaOutcome.Current>(outcome).showtimes.size }
        }
        assertEquals(
            listOf(
                mapOf(CinemaId("cinestar-cubix") to 5, CinemaId("kulturbrauerei") to 5),
                mapOf(CinemaId("cinestar-cubix") to 36, CinemaId("kulturbrauerei") to 31),
            ),
            counts,
        )
        assertTrue(results.all { it.source == SourceId.CINESTAR && it.fetchedAt == FixtureTime.NOW })
    }

    @Test
    fun `an HTTP 500 for one cinema leaves the other current`() {
        val results = fetch(mapOf(cubixUrl to (HttpStatusCode.InternalServerError to "oops"), kulturbrauereiUrl to ok(KULTURBRAUEREI)))

        val tomorrow = assertIs<SourceResult.Fetched>(results[1])
        assertIs<CinemaOutcome.Unreachable>(tomorrow.cinemas[CinemaId("cinestar-cubix")])
        assertEquals(31, assertIs<CinemaOutcome.Current>(tomorrow.cinemas[CinemaId("kulturbrauerei")]).showtimes.size)
    }

    @Test
    fun `HTML instead of JSON makes that cinema unreachable`() {
        val results = fetch(mapOf(cubixUrl to ok(HTML_PAGE), kulturbrauereiUrl to ok(KULTURBRAUEREI)))

        val today = assertIs<SourceResult.Fetched>(results[0])
        assertIs<CinemaOutcome.Unreachable>(today.cinemas[CinemaId("cinestar-cubix")])
        assertIs<CinemaOutcome.Current>(today.cinemas[CinemaId("kulturbrauerei")])
    }

    @Test
    fun `when every cinema fails the whole source is unreachable, once per date`() {
        val results = fetch(mapOf(cubixUrl to ok(HTML_PAGE), kulturbrauereiUrl to (HttpStatusCode.ServiceUnavailable to "")))

        assertEquals(listOf(TODAY, TOMORROW), results.map { it.date })
        results.forEach { result ->
            val unreachable = assertIs<SourceResult.Unreachable>(result)
            assertTrue("HTTP 503" in unreachable.reason, unreachable.reason)
        }
    }

    @Test
    fun `each date gets its own outcome, in the requested order`() {
        val thursday = LocalDate(2026, 12, 3)
        val results = fetch(mapOf(cubixUrl to ok(CUBIX), kulturbrauereiUrl to ok(KULTURBRAUEREI)), dates = listOf(thursday, TOMORROW))

        assertEquals(listOf(thursday, TOMORROW), results.map { it.date })
        val thursdayResult = assertIs<SourceResult.Fetched>(results[0])
        assertTrue(thursdayResult.cinemas.values.all { it is CinemaOutcome.NotYetPublished })
        assertTrue(assertIs<SourceResult.Fetched>(results[1]).cinemas.values.all { it is CinemaOutcome.Current })
    }

    @Test
    fun `a program for the wrong cinema is stale`() {
        val results = fetch(mapOf(cubixUrl to ok(KULTURBRAUEREI), kulturbrauereiUrl to ok(KULTURBRAUEREI)))

        val tomorrow = assertIs<SourceResult.Fetched>(results[1])
        assertIs<CinemaOutcome.Stale>(tomorrow.cinemas[CinemaId("cinestar-cubix")])
        assertIs<CinemaOutcome.Current>(tomorrow.cinemas[CinemaId("kulturbrauerei")])
    }
}
