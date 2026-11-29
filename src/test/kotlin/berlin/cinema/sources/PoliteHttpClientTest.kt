package berlin.cinema.sources

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shared client against Ktor's MockEngine, on the virtual time of `runTest`: `delay` (backoff,
 * rate limit) advances `testScheduler.currentTime` instantly, so the timings can be asserted exactly.
 */
class PoliteHttpClientTest {

    /** When each request reached the "network", in virtual milliseconds, and which URL it was for. */
    private val attempts = mutableListOf<Pair<Long, String>>()

    private fun TestScope.client(
        config: PoliteHttpConfig = PoliteHttpConfig(contact = "ops@example.org"),
        handler: MockRequestHandler,
    ) = politeHttpClient(
        config,
        MockEngine { request ->
            attempts += testScheduler.currentTime to request.url.toString()
            handler(request)
        },
        testScheduler.timeSource,
    )

    private val ok: MockRequestHandler = { respond("ok", HttpStatusCode.OK) }

    private val attemptTimes get() = attempts.map { it.first }

    @Test
    fun `every request carries the User-Agent with the contact and asks for gzip`() = runTest {
        var userAgent: String? = null
        var acceptEncoding: String? = null
        val http = client { request ->
            userAgent = request.headers[HttpHeaders.UserAgent]
            acceptEncoding = request.headers[HttpHeaders.AcceptEncoding]
            respond("ok")
        }

        http.fetchText("https://www.yorck.de/filme")

        assertEquals("cinema-berlin-bot/0.1 (personal, non-commercial showtimes aggregator; contact: ops@example.org)", userAgent)
        assertTrue(acceptEncoding.orEmpty().contains("gzip"), acceptEncoding)
    }

    @Test
    fun `without a contact the User-Agent still identifies the bot`() {
        assertEquals("cinema-berlin-bot/0.1 (personal, non-commercial showtimes aggregator)", PoliteHttpConfig(contact = null).userAgent)
    }

    @Test
    fun `requests to one host start one second apart, to berlin de two seconds`() = runTest {
        val http = client(handler = ok)

        repeat(3) { http.fetchText("https://www.yorck.de/filme") }
        repeat(2) { http.fetchText("https://www.berlin.de/kino/_bin/kinodetail.php/30200") }

        // berlin.de's first request doesn't wait for Yorck's: each host has its own pace.
        assertEquals(listOf(0L, 1_000, 2_000, 2_000, 4_000), attemptTimes)
    }

    @Test
    fun `different hosts are fetched at the same time`() = runTest {
        val http = client(handler = ok)

        val hosts = listOf("www.yorck.de", "www.cinestar.de", "www.uci-kinowelt.de")
        hosts.map { host -> async { http.fetchText("https://$host/") } }.awaitAll()

        assertEquals(listOf(0L, 0, 0), attemptTimes)
    }

    @Test
    fun `server errors are retried with backoff, and each attempt respects the rate limit`() = runTest {
        val statuses = ArrayDeque(listOf(HttpStatusCode.ServiceUnavailable, HttpStatusCode.BadGateway, HttpStatusCode.OK))
        val http = client { respond("body", statuses.removeFirst()) }

        val outcome = http.fetchText("https://www.berlin.de/kino/_bin/kinodetail.php/30200")

        assertEquals("body", assertIs<HttpOutcome.Ok>(outcome).body)
        assertEquals(3, attempts.size)
        // Backoff (1 s, then 2 s, each plus up to 0.5 s jitter), but never closer than berlin.de's 2 s.
        val gaps = attemptTimes.zipWithNext { a, b -> b - a }
        assertTrue(gaps[0] in 2_000..2_500, "first gap $gaps")
        assertTrue(gaps[1] in 2_000..2_500, "second gap $gaps")
    }

    @Test
    fun `a 429 waits as long as Retry-After says`() = runTest {
        val responses = ArrayDeque(listOf(HttpStatusCode.TooManyRequests, HttpStatusCode.OK))
        val http = client { respond("", responses.removeFirst(), headersOf(HttpHeaders.RetryAfter, "7")) }

        assertIs<HttpOutcome.Ok>(http.fetchText("https://www.cinestar.de/api/cinema/3/show/"))

        assertTrue(attemptTimes[1] - attemptTimes[0] >= 7_000, "gap ${attemptTimes[1] - attemptTimes[0]}")
    }

    @Test
    fun `a server that keeps failing is given up after two retries`() = runTest {
        val http = client { respond("", HttpStatusCode.InternalServerError) }

        val outcome = assertIs<HttpOutcome.Failed>(http.fetchText("https://www.yorck.de/filme"))

        assertEquals(HttpStatusCode.InternalServerError, outcome.status)
        assertEquals(3, attempts.size)
    }

    @Test
    fun `client errors are answers, not hiccups, and are not retried`() = runTest {
        val codes = listOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden, HttpStatusCode.NotFound, HttpStatusCode.Gone)
        codes.forEach { code ->
            attempts.clear()
            val http = client { respond("", code) }

            assertEquals(code, assertIs<HttpOutcome.Failed>(http.fetchText("https://www.cinemaxx.de/api/x")).status)
            assertEquals(1, attempts.size, "attempts for $code")
        }
    }

    @Test
    fun `network errors are retried, then reported as a failure`() = runTest {
        val http = client { throw IOException("connection reset") }

        val outcome = assertIs<HttpOutcome.Failed>(http.fetchText("https://www.uci-kinowelt.de/kinoprogramm/x/82/list"))

        assertTrue("connection reset" in outcome.reason, outcome.reason)
        assertEquals(3, attempts.size)
    }

    @Test
    fun `booking hosts and robots-disallowed paths are never requested`() = runTest {
        val http = client(handler = ok)
        val forbidden = listOf(
            "https://webticketing3.cinestar.de/?cinemaId=46776&movieSessionId=1",
            "https://buchung.uci-kinowelt.de/?perf_id=1F602000023ZIQERCX&site_id=82",
            "https://www.cinemaxx.de/buchtickets/zusammenfassung/1107/HO00001711/97876",
            "https://www.berlin.de/kino/_bin/trefferliste.php?kino=30200",
            "https://www.Berlin.de/stadtplan/?ADR_ZIP=10999",
        )

        forbidden.forEach { url ->
            val outcome = assertIs<HttpOutcome.Failed>(http.fetchText(url), url)
            assertTrue("ForbiddenRequestException" in outcome.reason, outcome.reason)
        }
        assertEquals(emptyList(), attempts)
    }

    @Test
    fun `a redirect onto a forbidden URL is not followed`() = runTest {
        val http = client { request ->
            if (request.url.host == "www.uci-kinowelt.de") {
                respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://buchung.uci-kinowelt.de/?perf_id=1"))
            } else {
                respond("booking page")
            }
        }

        val outcome = assertIs<HttpOutcome.Failed>(http.fetchText("https://www.uci-kinowelt.de/kinoprogramm/x/82/list"))

        assertTrue("booking host" in outcome.reason, outcome.reason)
        assertEquals(listOf("https://www.uci-kinowelt.de/kinoprogramm/x/82/list"), attempts.map { it.second })
    }

    @Test
    fun `gzip bodies are decompressed`() = runTest {
        val gzipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write("Grüße aus Kreuzberg".toByteArray()) } }.toByteArray()
        val http = client {
            respond(gzipped, HttpStatusCode.OK, headersOf(HttpHeaders.ContentEncoding to listOf("gzip"), HttpHeaders.ContentType to listOf("text/html; charset=UTF-8")))
        }

        assertEquals("Grüße aus Kreuzberg", assertIs<HttpOutcome.Ok>(http.fetchText("https://www.yorck.de/filme")).body)
    }

    @Test
    fun `a body over the limit is a failure, not an out-of-memory error`() = runTest {
        val http = client { respond("0123456789") }

        assertIs<HttpOutcome.Ok>(http.fetchText("https://www.yorck.de/a", maxBodyBytes = 10))
        val tooLarge = assertIs<HttpOutcome.Failed>(http.fetchText("https://www.yorck.de/b", maxBodyBytes = 9))
        assertTrue("larger than 9 bytes" in tooLarge.reason, tooLarge.reason)
    }
}

class RobotsRulesTest {

    private fun violation(url: String) = RobotsRules.violation(Url(url))

    @Test
    fun `the pages the adapters use are allowed`() {
        listOf(
            "https://www.yorck.de/filme",
            "https://www.cinestar.de/api/cinema/3/show/?appVersion=1.6.0",
            "https://www.uci-kinowelt.de/kinoprogramm/berlin-east-side-gallery/82/list",
            "https://www.cinemaxx.de/api/microservice/showings/cinemas/1107/films?showingDate=2026-11-29",
            "https://www.cinemaxx.de/api/microservice/auth/token",
            "https://www.berlin.de/kino/_bin/kinodetail.php/30200",
            "https://www.berlin.de/kino/_bin/filmdetail.php/317282/",
        ).forEach { assertNull(violation(it), it) }
    }

    @Test
    fun `robots wildcards match anywhere, and rules are path prefixes`() {
        assertEquals("robots.txt of www.berlin.de disallows '/*/(S(*))'", violation("https://www.berlin.de/kino/(S(abc123))/index.php"))
        assertEquals("robots.txt of www.cinemaxx.de disallows '/mein-konto'", violation("https://www.cinemaxx.de/mein-konto/daten"))
        // "/404" is a prefix rule, so it also covers "/4040"; that is what robots.txt means by it.
        assertEquals("robots.txt of www.cinemaxx.de disallows '/404'", violation("https://www.cinemaxx.de/4040"))
        assertNull(violation("https://www.cinemaxx.de/kinoprogramm/berlin-potsdamer-platz"))
    }
}
