package berlin.cinema.sources.cinemaxx

import berlin.cinema.domain.BerlinZone
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.testsupport.FixedClock
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.Fixtures
import berlin.cinema.testsupport.mockHttpClient
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * A fake www.cinemaxx.de on Ktor's MockEngine. The token endpoint hands out numbered fake tokens
 * (`fake-access-1`, `fake-access-2`, ...); the films endpoint answers 401 unless the request
 * carries both cookies of a token that [accepts] allows, plus the two `…ExpirationTime` cookies,
 * like the real proxy since 2026-11-29. The Cloudflare cookies it sets are not required.
 */
private class FakeCinemaxx(
    /** Films JSON by `showingDate`. A date that isn't in the map gets an HTTP 500. */
    private val filmsByDate: Map<LocalDate, String>,
    private val accepts: (tokenNumber: Int) -> Boolean = { true },
    private val tokenStatus: HttpStatusCode = HttpStatusCode.OK,
    private val setsCookies: Boolean = true,
) {
    val tokenRequests = mutableListOf<HttpRequestData>()
    val filmRequests = mutableListOf<HttpRequestData>()

    val client = mockHttpClient { request ->
        when (request.url.encodedPath) {
            TOKEN_PATH -> issueToken(request)
            FILMS_PATH -> serveFilms(request)
            else -> respond("", HttpStatusCode.NotFound)
        }
    }

    private fun MockRequestHandleScope.issueToken(request: HttpRequestData): HttpResponseData {
        tokenRequests += request
        if (tokenStatus != HttpStatusCode.OK) return respond("", tokenStatus)
        val number = tokenRequests.size
        val cookies = if (setsCookies) {
            listOf(
                "microservicesToken=fake-access-$number; path=/; HttpOnly; Secure; SameSite=None;",
                "microservicesRefreshToken=fake-refresh-$number; path=/; HttpOnly; Secure; SameSite=None;",
                "accessTokenExpirationTime=2026-11-29T09%3A40%3A00Z; path=/; Secure; SameSite=None;",
                "refreshTokenExpirationTime=2026-12-05T21%3A40%3A00Z; path=/; Secure; SameSite=None;",
                "__cf_bm=fake-bot-management; HttpOnly; SameSite=None; Secure; Path=/; Domain=cinemaxx.de",
                "__cflb=fake-load-balancer; HttpOnly; SameSite=None; Secure; Path=/",
            )
        } else {
            emptyList()
        }
        return respond(Fixtures.text("cinemaxx/auth-token.json"), HttpStatusCode.OK, headersOf(HttpHeaders.SetCookie to cookies, JSON_CONTENT_TYPE))
    }

    private fun MockRequestHandleScope.serveFilms(request: HttpRequestData): HttpResponseData {
        filmRequests += request
        val token = request.headers[HttpHeaders.Cookie]?.let(::tokenNumber)
        if (token == null || !accepts(token)) return respond("", HttpStatusCode.Unauthorized)
        val date = request.url.parameters["showingDate"]?.let(LocalDate::parse)
        val body = filmsByDate[date] ?: return respond("Internal Server Error", HttpStatusCode.InternalServerError)
        return respond(body, HttpStatusCode.OK, headersOf(JSON_CONTENT_TYPE))
    }

    /** The token number if the Cookie header has the matching access *and* refresh token, and both expiry cookies. */
    private fun tokenNumber(cookieHeader: String): Int? {
        if ("accessTokenExpirationTime=" !in cookieHeader || "refreshTokenExpirationTime=" !in cookieHeader) return null
        val number = Regex("""microservicesToken=fake-access-(\d+)""").find(cookieHeader)?.groupValues?.get(1)
        return number?.takeIf { "microservicesRefreshToken=fake-refresh-$it" in cookieHeader }?.toInt()
    }

    companion object {
        const val TOKEN_PATH = "/api/microservice/auth/token"
        const val FILMS_PATH = "/api/microservice/showings/cinemas/1107/films"
        val JSON_CONTENT_TYPE = HttpHeaders.ContentType to listOf("application/json; charset=utf-8")
    }
}

/** A clock the test can move forward. */
private class SteppingClock(var current: Instant) : Clock {
    override fun now(): Instant = current
    fun advance(by: Duration) {
        current += by
    }
}

class CinemaxxAdapterTest {

    private val today = FixtureTime.TODAY
    private val tomorrow = FixtureTime.TOMORROW
    private val dec15 = LocalDate(2026, 12, 15)
    private val dec16 = LocalDate(2026, 12, 16)

    private fun fetch(fake: FakeCinemaxx, dates: List<LocalDate>, clock: Clock = FixtureTime.clock): List<SourceResult> =
        runBlocking { CinemaxxAdapter(fake.client, clock).fetch(dates, listOf(potsdamerPlatz)) }

    private fun SourceResult.outcome(): CinemaOutcome =
        assertIs<SourceResult.Fetched>(this, "result for $date").cinemas.getValue(potsdamerPlatz.id)

    private fun SourceResult.current(): CinemaOutcome.Current = assertIs<CinemaOutcome.Current>(outcome(), "outcome for $date")

    private fun fixtureServer(accepts: (Int) -> Boolean = { true }) = FakeCinemaxx(
        filmsByDate = mapOf(today to CinemaxxFixtures.todayLateEvening, tomorrow to CinemaxxFixtures.tomorrow),
        accepts = accepts,
    )

    @Test
    fun `fetches today and tomorrow with one guest token, one result per date in order`() {
        val fake = fixtureServer()

        val results = fetch(fake, listOf(today, tomorrow))

        assertEquals(listOf(today, tomorrow), results.map { it.date })
        assertTrue(results.all { it.source == SourceId.CINEMAXX && it.fetchedAt == FixtureTime.NOW })
        assertEquals(11, results[0].current().showtimes.size)
        assertEquals(84, results[1].current().showtimes.size)
        assertEquals(1, fake.tokenRequests.size)
        assertEquals(2, fake.filmRequests.size)
    }

    @Test
    fun `showtimes come sorted by start, without filtering by clock time`() {
        val showtimes = fetch(fixtureServer(), listOf(today)).single().current().showtimes

        assertEquals(showtimes.sortedBy { it.start }, showtimes)
        // 22:30 is before FixtureTime.NOW (22:40) and still included.
        assertEquals(LocalDateTime(2026, 11, 28, 22, 30), showtimes.first().start)
    }

    // The request mechanics tests ask for today: at 22:40 that needs no lead-in request for the day before.

    @Test
    fun `requests carry the token cookies, the Accept header and the documented query`() {
        val fake = fixtureServer()

        fetch(fake, listOf(today))

        val tokenRequest = fake.tokenRequests.single()
        assertEquals(HttpMethod.Post, tokenRequest.method)
        assertEquals("www.cinemaxx.de", tokenRequest.url.host)

        val filmsRequest = fake.filmRequests.single()
        assertEquals(HttpMethod.Get, filmsRequest.method)
        assertEquals("https://www.cinemaxx.de", "${filmsRequest.url.protocol.name}://${filmsRequest.url.host}")
        assertEquals(
            mapOf("showingDate" to "2026-11-28", "minEmbargoLevel" to "3", "includesSession" to "true", "includeSessionAttributes" to "true"),
            filmsRequest.url.parameters.names().associateWith { filmsRequest.url.parameters[it] },
        )
        assertEquals("application/json", filmsRequest.headers[HttpHeaders.Accept])
        // Every cookie of the token response goes back, except Cloudflare's own.
        assertEquals(
            "microservicesToken=fake-access-1; microservicesRefreshToken=fake-refresh-1; " +
                "accessTokenExpirationTime=2026-11-29T09%3A40%3A00Z; refreshTokenExpirationTime=2026-12-05T21%3A40%3A00Z",
            filmsRequest.headers[HttpHeaders.Cookie],
        )
    }

    @Test
    fun `a 401 gets a fresh token once and retries once`() {
        // Token 1 is "expired": only token 2 is accepted.
        val fake = fixtureServer(accepts = { it >= 2 })

        val result = fetch(fake, listOf(today)).single()

        assertEquals(11, result.current().showtimes.size)
        assertEquals(2, fake.tokenRequests.size)
        assertEquals(
            listOf("fake-access-1", "fake-access-2"),
            fake.filmRequests.map { it.headers[HttpHeaders.Cookie].orEmpty().substringAfter("microservicesToken=").substringBefore(";") },
        )
    }

    @Test
    fun `a second 401 is not retried again and makes the date unreachable`() {
        val fake = fixtureServer(accepts = { false })

        val result = fetch(fake, listOf(today)).single()

        assertIs<SourceResult.Unreachable>(result)
        assertEquals(2, fake.tokenRequests.size)
        assertEquals(2, fake.filmRequests.size)
    }

    @Test
    fun `the token is reused for 11 hours, then renewed`() {
        val fake = fixtureServer()
        val clock = SteppingClock(FixtureTime.NOW)
        val adapter = CinemaxxAdapter(fake.client, clock)

        runBlocking {
            adapter.fetch(listOf(tomorrow), listOf(potsdamerPlatz))
            clock.advance(10.hours)
            adapter.fetch(listOf(tomorrow), listOf(potsdamerPlatz))
            assertEquals(1, fake.tokenRequests.size, "still within the reuse window")

            clock.advance(1.hours + 1.minutes)
            adapter.fetch(listOf(tomorrow), listOf(potsdamerPlatz))
        }

        assertEquals(2, fake.tokenRequests.size)
        assertTrue(fake.filmRequests.last().headers[HttpHeaders.Cookie].orEmpty().contains("fake-access-2"))
    }

    @Test
    fun `a failing token endpoint makes every date unreachable, without any films request`() {
        val fake = FakeCinemaxx(filmsByDate = emptyMap(), tokenStatus = HttpStatusCode.ServiceUnavailable)

        val results = fetch(fake, listOf(today, tomorrow))

        assertEquals(listOf(today, tomorrow), results.map { it.date })
        results.forEach { assertTrue(assertIs<SourceResult.Unreachable>(it).reason.contains("guest token")) }
        assertEquals(1, fake.tokenRequests.size)
        assertEquals(0, fake.filmRequests.size)
    }

    @Test
    fun `a token response without the cookies is unreachable`() {
        val fake = FakeCinemaxx(filmsByDate = emptyMap(), setsCookies = false)

        val result = fetch(fake, listOf(tomorrow)).single()

        assertTrue(assertIs<SourceResult.Unreachable>(result).reason.contains("microservicesToken"))
        assertEquals(0, fake.filmRequests.size)
    }

    @Test
    fun `an unpublished future date is NotYetPublished`() {
        val date = LocalDate(2026, 12, 3)
        val fake = FakeCinemaxx(filmsByDate = mapOf(date to CinemaxxFixtures.notPublished))

        assertIs<CinemaOutcome.NotYetPublished>(fetch(fake, listOf(date)).single().outcome())
    }

    @Test
    fun `an empty today is Current and empty, not stale`() {
        val fake = FakeCinemaxx(filmsByDate = mapOf(today to CinemaxxFixtures.notPublished))

        assertEquals(emptyList(), fetch(fake, listOf(today)).single().current().showtimes)
    }

    @Test
    fun `a response whose groups are for another date is Stale`() {
        val date = LocalDate(2026, 11, 30)
        // The 29th's program served for the 30th, e.g. by a confused cache.
        val fake = FakeCinemaxx(filmsByDate = mapOf(date to CinemaxxFixtures.tomorrow))

        assertIs<CinemaOutcome.Stale>(fetch(fake, listOf(date)).single().outcome())
    }

    /** The all-dates fixture cut into per-date responses for 15. and 16.12., the only days with after-midnight sessions. */
    private fun premiereServer() = FakeCinemaxx(
        filmsByDate = listOf(dec15, dec16).associateWith { CinemaxxFixtures.allDates.onlyGroupsOn(it) },
    )

    private fun berlinClock(isoLocal: String): Clock = FixedClock(LocalDateTime.parse(isoLocal).toInstant(BerlinZone))

    private fun FakeCinemaxx.requestedDates(): List<String?> = filmRequests.map { it.url.parameters["showingDate"] }

    @Test
    fun `during the night today's after-midnight sessions come from yesterday's response`() {
        val fake = premiereServer()

        val showtimes = fetch(fake, listOf(dec16), clock = berlinClock("2026-12-16T00:30")).single().current().showtimes

        assertEquals(listOf("2026-12-15", "2026-12-16"), fake.requestedDates())
        assertEquals(24, showtimes.size)
        assertEquals(
            listOf("00:01", "00:05", "00:10", "00:15"),
            showtimes.take(4).map { it.start.time.toString() },
            "the 20 sessions of the 16th's own response plus the 4 after-midnight ones from the 15th",
        )
    }

    @Test
    fun `after 6 in the morning yesterday's response is not requested`() {
        val fake = premiereServer()

        fetch(fake, listOf(dec16), clock = berlinClock("2026-12-16T06:00"))

        assertEquals(listOf("2026-12-16"), fake.requestedDates())
    }

    @Test
    fun `a future first date also gets the day before requested, for its after-midnight sessions`() {
        val fake = fixtureServer()

        val result = fetch(fake, listOf(tomorrow)).single()

        assertEquals(listOf("2026-11-28", "2026-11-29"), fake.requestedDates())
        assertEquals(84, result.current().showtimes.size)
        assertEquals(1, fake.tokenRequests.size)
    }

    @Test
    fun `a failed lead-in request only adds a warning to the first date`() {
        val fake = FakeCinemaxx(filmsByDate = mapOf(tomorrow to CinemaxxFixtures.tomorrow))

        val result = assertIs<SourceResult.Fetched>(fetch(fake, listOf(tomorrow)).single())

        assertEquals(84, result.current().showtimes.size)
        assertEquals(1, result.warnings.count { "after-midnight shows" in it }, result.warnings.toString())
    }

    @Test
    fun `after-midnight sessions of a date that was not requested are dropped`() {
        val showtimes = fetch(premiereServer(), listOf(dec15), clock = berlinClock("2026-12-15T20:00")).single().current().showtimes

        assertEquals(4, showtimes.size)
        assertTrue(showtimes.all { it.start.date == dec15 && it.filmTitle == "Dune: Part Three" })
    }

    @Test
    fun `a future date with only presales and premieres is not yet published, however many sessions it has`() {
        // Seen from 28.11.: the 16th lists 20 sessions, but of two films (Avengers' and Dune 3's premieres).
        val outcome = fetch(premiereServer(), listOf(dec16)).single().outcome()

        val reason = assertIs<CinemaOutcome.NotYetPublished>(outcome).reason
        assertTrue("2 films on 2026-12-16" in reason, reason)
    }

    @Test
    fun `a past date is stale, because its started shows are gone`() {
        val outcome = fetch(premiereServer(), listOf(dec15), clock = berlinClock("2026-12-16T10:00")).single().outcome()

        assertIs<CinemaOutcome.Stale>(outcome)
    }

    @Test
    fun `two fetches rejected with the same token renew it only once`() = runBlocking<Unit> {
        val fake = fixtureServer(accepts = { it >= 2 })
        val tokens = GuestTokens(fake.client, FixtureTime.clock, 11.hours)
        val rejected = assertIs<TokenResult.Ok>(tokens.current()).token

        // The second call stands for a fetch that got its 401 while the first one was renewing.
        val renewed = tokens.renew(rejected)
        val renewedAgain = tokens.renew(rejected)

        assertEquals(renewed, renewedAgain)
        assertEquals(2, fake.tokenRequests.size)
        // A 401 for the renewed token does get yet another one.
        tokens.renew(assertIs<TokenResult.Ok>(renewed).token)
        assertEquals(3, fake.tokenRequests.size)
    }

    @Test
    fun `sessions are deduplicated by sessionId`() {
        val fake = FakeCinemaxx(filmsByDate = mapOf(tomorrow to CinemaxxFixtures.tomorrow.withEveryFilmTwice()))

        assertEquals(84, fetch(fake, listOf(tomorrow)).single().current().showtimes.size)
    }

    @Test
    fun `an HTTP error for one date leaves the other date intact`() {
        val fake = FakeCinemaxx(filmsByDate = mapOf(tomorrow to CinemaxxFixtures.tomorrow))

        val (todayResult, tomorrowResult) = fetch(fake, listOf(today, tomorrow))

        assertTrue(assertIs<SourceResult.Unreachable>(todayResult).reason.contains("HTTP 500"))
        assertEquals(84, tomorrowResult.current().showtimes.size)
        assertEquals(1, fake.tokenRequests.size, "a 500 is not a token problem")
    }

    @Test
    fun `an API error envelope or a non-JSON page is unreachable`() {
        val fake = FakeCinemaxx(
            filmsByDate = mapOf(
                today to """{"result":null,"responseCode":401,"errorMessage":"Unauthorized"}""",
                tomorrow to "<!DOCTYPE html><title>Just a moment...</title>",
            ),
        )

        val results = fetch(fake, listOf(today, tomorrow))

        results.forEach { assertIs<SourceResult.Unreachable>(it) }
    }

    @Test
    fun `a date requested twice is fetched once and answered twice`() {
        val fake = fixtureServer()

        val results = fetch(fake, listOf(today, today))

        assertEquals(listOf(today, today), results.map { it.date })
        assertEquals(1, fake.filmRequests.size)
    }

    @Test
    fun `no cinemas means no requests`() {
        val fake = fixtureServer()

        val results = runBlocking { CinemaxxAdapter(fake.client, FixtureTime.clock).fetch(listOf(tomorrow), emptyList()) }

        assertEquals(emptyMap(), assertIs<SourceResult.Fetched>(results.single()).cinemas)
        assertEquals(0, fake.tokenRequests.size)
    }

    @Test
    fun `cancellation is not swallowed`() {
        val client = mockHttpClient { throw CancellationException("refresh cancelled") }

        assertFailsWith<CancellationException> {
            runBlocking { CinemaxxAdapter(client, FixtureTime.clock).fetch(listOf(tomorrow), listOf(potsdamerPlatz)) }
        }
    }
}
