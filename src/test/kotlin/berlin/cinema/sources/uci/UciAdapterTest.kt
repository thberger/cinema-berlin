package berlin.cinema.sources.uci

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.sources.uci.UciTestData.mercedesPlatz
import berlin.cinema.sources.uci.UciTestData.uciCinema
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.mockHttpClient
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Adapter tests through Ktor's MockEngine. `runBlocking<Unit>` matters: JUnit only runs test methods that
 * return `Unit`, and without the type argument a test ending in `assertIs<…>(…)` would return that value.
 */
class UciAdapterTest {

    private val requests = mutableListOf<HttpRequestData>()

    /** An adapter at the fixture time whose HTTP client answers with [responder] and records every request. */
    private fun adapter(responder: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
        UciAdapter(
            http = mockHttpClient { request ->
                requests += request
                responder(request)
            },
            clock = FixtureTime.clock,
        )

    private fun MockRequestHandleScope.html(body: String, status: HttpStatusCode = HttpStatusCode.OK, cfMitigated: String? = null) =
        respond(
            content = body,
            status = status,
            headers = Headers.build {
                append(HttpHeaders.ContentType, "text/html; charset=UTF-8")
                cfMitigated?.let { append("cf-mitigated", it) }
            },
        )

    private val mercedesPlatzId = CinemaId("uci-luxe-mercedes-platz")

    @Test
    fun `one plain request per cinema, one result per date in the requested order`() = runBlocking<Unit> {
        val thursday = LocalDate(2026, 12, 3)
        val results = adapter { html(UciTestData.site82Html) }
            .fetch(listOf(FixtureTime.TOMORROW, FixtureTime.TODAY, thursday), listOf(mercedesPlatz))

        val request = requests.single()
        assertEquals("https://www.uci-kinowelt.de/kinoprogramm/berlin-east-side-gallery/82/list", request.url.toString())
        assertTrue(request.url.parameters.isEmpty())
        assertNull(request.headers[HttpHeaders.Cookie])
        assertTrue(request.headers[HttpHeaders.Accept].orEmpty().contains("text/html"))

        assertEquals(listOf(FixtureTime.TOMORROW, FixtureTime.TODAY, thursday), results.map { it.date })
        val outcomes = results.map { assertIs<SourceResult.Fetched>(it).cinemas.getValue(mercedesPlatzId) }
        assertEquals(56, assertIs<CinemaOutcome.Current>(outcomes[0]).showtimes.size)
        assertEquals(8, assertIs<CinemaOutcome.Current>(outcomes[1]).showtimes.size)
        assertIs<CinemaOutcome.NotYetPublished>(outcomes[2])
        assertTrue(results.all { it.source == SourceId.UCI && it.fetchedAt == FixtureTime.NOW })
    }

    @Test
    fun `HTTP 500 makes the source unreachable`() = runBlocking<Unit> {
        val results = adapter { html("Internal Server Error", HttpStatusCode.InternalServerError) }
            .fetch(listOf(FixtureTime.TODAY, FixtureTime.TOMORROW), listOf(mercedesPlatz))

        assertEquals(2, results.size)
        results.forEach { result ->
            val unreachable = assertIs<SourceResult.Unreachable>(result)
            assertTrue("HTTP 500" in unreachable.reason, unreachable.reason)
        }
    }

    @Test
    fun `the Cloudflare challenge makes the source unreachable, whatever its status`() = runBlocking<Unit> {
        val challenges = listOf(
            adapter { html(UciTestData.challengeHtml, HttpStatusCode.Forbidden, cfMitigated = "challenge") },
            adapter { html(UciTestData.challengeHtml, HttpStatusCode.OK, cfMitigated = "challenge") },
            adapter { html(UciTestData.challengeHtml) },
        )

        // With the header (on a 403 or a 200) or, without it, from the page title: the reason always names Cloudflare.
        challenges.forEach { adapter ->
            val result = adapter.fetch(listOf(FixtureTime.TODAY), listOf(mercedesPlatz)).single()
            val reason = assertIs<SourceResult.Unreachable>(result).reason
            assertTrue("Cloudflare" in reason, reason)
        }
    }

    @Test
    fun `a network error makes the source unreachable instead of throwing`() = runBlocking<Unit> {
        val result = adapter { throw IOException("connection reset") }
            .fetch(listOf(FixtureTime.TODAY), listOf(mercedesPlatz)).single()

        assertTrue("connection reset" in assertIs<SourceResult.Unreachable>(result).reason)
    }

    @Test
    fun `another cinema's page is stale, not current`() = runBlocking<Unit> {
        val result = adapter { html(UciTestData.site43Html) }.fetch(listOf(FixtureTime.TODAY), listOf(mercedesPlatz)).single()

        assertIs<CinemaOutcome.Stale>(assertIs<SourceResult.Fetched>(result).cinemas.getValue(mercedesPlatzId))
    }

    @Test
    fun `one failing cinema doesn't hide the others`() = runBlocking<Unit> {
        val gropius = uciCinema("uci-gropius-passagen", "43")
        val unknown = uciCinema("uci-somewhere", "99")

        val result = adapter { request ->
            if ("/82/" in request.url.encodedPath) html(UciTestData.site82Html) else html("down", HttpStatusCode.BadGateway)
        }.fetch(listOf(FixtureTime.TODAY), listOf(mercedesPlatz, gropius, unknown)).single()

        val cinemas = assertIs<SourceResult.Fetched>(result).cinemas
        assertEquals(setOf(mercedesPlatzId, gropius.id, unknown.id), cinemas.keys)
        assertEquals(8, assertIs<CinemaOutcome.Current>(cinemas.getValue(mercedesPlatzId)).showtimes.size)
        assertTrue("HTTP 502" in assertIs<CinemaOutcome.Unreachable>(cinemas.getValue(gropius.id)).reason)
        assertTrue("site 99" in assertIs<CinemaOutcome.Unreachable>(cinemas.getValue(unknown.id)).reason)
        // The unknown site is never requested.
        assertEquals(2, requests.size)
    }

    @Test
    fun `an unknown site ID alone makes the source unreachable without a request`() = runBlocking<Unit> {
        val result = adapter { html(UciTestData.site82Html) }
            .fetch(listOf(FixtureTime.TODAY), listOf(uciCinema("uci-potsdam", "59"))).single()

        assertTrue("site 59" in assertIs<SourceResult.Unreachable>(result).reason)
        assertEquals(0, requests.size)
    }
}
