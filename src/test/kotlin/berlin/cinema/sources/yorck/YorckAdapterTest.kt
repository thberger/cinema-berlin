package berlin.cinema.sources.yorck

import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.testsupport.FixedClock
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.FixtureTime.TODAY
import berlin.cinema.testsupport.FixtureTime.TOMORROW
import berlin.cinema.testsupport.Fixtures
import berlin.cinema.testsupport.mockHttpClient
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.engine.mock.respond
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class YorckAdapterTest {

    /**
     * Plays yorck.de: `/filme` from a fixture, the two saved film details (only under the page's
     * own buildId, like the real site), and the 404 page for everything else.
     */
    private class FakeYorck(
        programHtml: String = YorckFixtures.program,
        programHeaders: Headers = YorckFixtures.headersOf(YorckFixtures.PROGRAM),
        buildId: String = "tLhuJk0ecveHLYCMOk7FY",
        programStatus: HttpStatusCode = HttpStatusCode.OK,
    ) {
        val requests = ConcurrentLinkedQueue<String>()

        val detailRequests: List<String> get() = requests.filter { "/_next/data/" in it }

        private val details = mapOf(
            "la-bola-negra" to YorckFixtures.DETAIL_LA_BOLA_NEGRA,
            "die-tribute-von-panem-sunrise-on-the-reaping" to YorckFixtures.DETAIL_PANEM,
        )
        private val json = headersOf(HttpHeaders.ContentType, "application/json")
        private val html = headersOf(HttpHeaders.ContentType, "text/html; charset=utf-8")

        val client = mockHttpClient { request ->
            val url = request.url.toString()
            requests += url
            val detail = details.entries.firstOrNull { (slug, _) -> url == "https://www.yorck.de/_next/data/$buildId/de/filme/$slug.json" }
            when {
                url == "https://www.yorck.de/filme" -> respond(programHtml, programStatus, programHeaders)
                detail != null -> respond(Fixtures.text(detail.value), HttpStatusCode.OK, json)
                else -> respond(Fixtures.text(YorckFixtures.NOT_FOUND), HttpStatusCode.NotFound, html)
            }
        }
    }

    private fun adapter(fake: FakeYorck, maxDetailRequests: Int = 60, clock: FixedClock = FixedClock(FixtureTime.NOW)) =
        YorckAdapter(fake.client, clock, maxDetailRequestsPerFetch = maxDetailRequests, catalog = testCatalog)

    private fun YorckAdapter.fetchBlocking(vararg dates: LocalDate = arrayOf(TODAY, TOMORROW)) =
        runBlocking { fetch(dates.toList(), yorckCinemas) }

    @Test
    fun `one request returns today and tomorrow, with secondary genres merged from the film details`() {
        val fake = FakeYorck()

        val adapter = adapter(fake)
        val (today, tomorrow) = adapter.fetchBlocking().map { it.fetched() }

        assertEquals(SourceId.YORCK, adapter.id)
        assertEquals(TODAY, today.date)
        assertEquals("Black Friday", today.current("rollberg").single().filmTitle)
        assertEquals(148, yorckCinemas.sumOf { tomorrow.current(it.id.value).size })

        val laBolaNegra = tomorrow.current("cinema-paris").first { it.filmTitle == "La Bola Negra" }
        assertEquals(setOf("Drama", "Kriegsfilm"), laBolaNegra.genres)
        val panem = tomorrow.current("rollberg").first { it.sourceFilmId == "HO00006030" }
        assertEquals(setOf("Science Fiction", "Action", "Abenteuer"), panem.genres)
        // A film whose detail request failed keeps its main genre.
        assertEquals(setOf("Komödie"), tomorrow.current("kant-kino").first { it.filmTitle == "Lieblingsmenschen" }.genres)

        assertEquals(1, fake.requests.count { it == "https://www.yorck.de/filme" })
        // 46 films play on these two days; specials-only sessions have no film page.
        assertEquals(46, fake.detailRequests.size)
        assertTrue(fake.detailRequests.all { it.startsWith("https://www.yorck.de/_next/data/tLhuJk0ecveHLYCMOk7FY/de/filme/") })
        assertTrue(tomorrow.warnings.any { "No secondary genres for 44 of 46 films" in it }, tomorrow.warnings.toString())
    }

    @Test
    fun `film details are cached across fetches, failed ones are retried`() {
        val fake = FakeYorck()
        val adapter = adapter(fake)

        adapter.fetchBlocking()
        fake.requests.clear()
        val tomorrow = adapter.fetchBlocking()[1].fetched()

        assertEquals(44, fake.detailRequests.size)
        assertTrue(fake.detailRequests.none { "la-bola-negra" in it || "panem" in it })
        assertEquals(setOf("Drama", "Kriegsfilm"), tomorrow.current("cinema-paris").first { it.filmTitle == "La Bola Negra" }.genres)
    }

    @Test
    fun `new detail requests per fetch are capped`() {
        val fake = FakeYorck()

        val tomorrow = adapter(fake, maxDetailRequests = 1).fetchBlocking()[1].fetched()

        assertEquals(2, fake.requests.size)
        assertTrue(tomorrow.warnings.any { "cap of 1 reached: 45 films" in it }, tomorrow.warnings.toString())
    }

    @Test
    fun `details are only requested for films in current outcomes`() {
        val fake = FakeYorck()

        adapter(fake).fetchBlocking(LocalDate(2026, 12, 10))

        assertEquals(listOf("https://www.yorck.de/filme"), fake.requests.toList())
    }

    @Test
    fun `the buildId for detail requests is read from the page, never hard-coded`() {
        val fake = FakeYorck(
            programHtml = YorckFixtures.programTodayEmpty,
            programHeaders = YorckFixtures.headersOf(YorckFixtures.PROGRAM_TODAY_EMPTY),
            buildId = "IIpu6HB7DcYZ24aEvUn8e",
        )

        val (today, tomorrow) = adapter(fake).fetchBlocking().map { it.fetched() }

        yorckCinemas.forEach { assertEquals(emptyList(), today.current(it.id.value)) }
        assertTrue(fake.detailRequests.all { "/_next/data/IIpu6HB7DcYZ24aEvUn8e/" in it })
        assertEquals(setOf("Drama", "Kriegsfilm"), tomorrow.current("cinema-paris").first { it.filmTitle == "La Bola Negra" }.genres)
    }

    @Test
    fun `an HTTP error makes every date unreachable`() {
        val fake = FakeYorck(programHtml = "Internal Server Error", programStatus = HttpStatusCode.InternalServerError)

        val results = adapter(fake).fetchBlocking()

        assertEquals(listOf(TODAY, TOMORROW), results.map { it.date })
        results.forEach { assertTrue("500" in assertIs<SourceResult.Unreachable>(it).reason) }
        assertTrue(fake.detailRequests.isEmpty())
    }

    @Test
    fun `a page without __NEXT_DATA__ makes every date unreachable`() {
        val fake = FakeYorck(programHtml = "<html><body>Bitte warten …</body></html>")

        adapter(fake).fetchBlocking().forEach { assertIs<SourceResult.Unreachable>(it) }
    }

    @Test
    fun `an old snapshot is still used, with a warning`() {
        val fake = FakeYorck()
        val threeHoursLater = FixedClock(FixtureTime.NOW + 3.hours)

        val tomorrow = adapter(fake, clock = threeHoursLater).fetchBlocking()[1].fetched()

        assertEquals(148, yorckCinemas.sumOf { tomorrow.current(it.id.value).size })
        assertTrue(tomorrow.warnings.any { "snapshot is 185 min old" in it }, tomorrow.warnings.toString())
    }

    @Test
    fun `the snapshot time is the Date header minus Age`() {
        assertEquals(
            Instant.parse("2026-11-28T21:34:56Z"),
            YorckFixtures.headersOf(YorckFixtures.PROGRAM).snapshotGeneratedAt(),
        )
        assertEquals(null, Headers.Empty.snapshotGeneratedAt())
    }

    @Test
    fun `cancellation is passed on, not turned into a result`() {
        val client = mockHttpClient { throw CancellationException("refresh cancelled") }

        assertFailsWith<CancellationException> {
            runBlocking { YorckAdapter(client, FixtureTime.clock).fetch(listOf(TODAY), yorckCinemas) }
        }
    }
}
