package berlin.cinema.sources.berlinde

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.domain.Version
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.mockHttpClient
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class BerlinDeAdapterTest {

    private val fsk = catalogCinema("fsk")
    private val zooPalast = catalogCinema("zoo-palast")
    private val templin = berlinDeOnlyCinema("mc-templin", berlinDeId = "31574")
    private val removed = berlinDeOnlyCinema("removed-cinema", berlinDeId = "99999999")

    private val site = FakeBerlinDe()
        .cinema("30200", BerlinDePages.fsk)
        .cinema("30241", BerlinDePages.zooPalast)
        .cinema("31574", BerlinDePages.templinClosedToday)
        .cinema("99999999", BerlinDePages.removed410, HttpStatusCode.Gone)
        .film("317282", BerlinDePages.filmPanem)

    private fun adapter(maxFilmPages: Int = 40) = BerlinDeAdapter(site.client, FixtureTime.clock, maxFilmPagesPerFetch = maxFilmPages)

    private fun SourceResult.outcome(cinemaId: CinemaId): CinemaOutcome = assertIs<SourceResult.Fetched>(this).cinemas.getValue(cinemaId)

    private fun SourceResult.showtimes(cinemaId: CinemaId) = assertIs<CinemaOutcome.Current>(outcome(cinemaId)).showtimes

    @Test
    fun `one result per requested date in the given order, from one request per cinema`() = runTest {
        val results = adapter().fetch(listOf(FixtureTime.TOMORROW, FixtureTime.TODAY), listOf(fsk, zooPalast))

        assertEquals(listOf(FixtureTime.TOMORROW, FixtureTime.TODAY), results.map { it.date })
        assertEquals(listOf(8, 23), listOf(fsk, zooPalast).map { results[0].showtimes(it.id).size })
        assertEquals(listOf(8, 30), listOf(fsk, zooPalast).map { results[1].showtimes(it.id).size })
        val cinemaPageRequests = site.requests - site.filmPageRequests.toSet()
        assertEquals(listOf(BerlinDeUrls.cinemaPage("30200"), BerlinDeUrls.cinemaPage("30241")), cinemaPageRequests)
        assertTrue(site.requests.indexOfLast { it in cinemaPageRequests } < site.requests.indexOfFirst { it in site.filmPageRequests })
    }

    @Test
    fun `showtimes carry the film link, film ID and version, and today's past screenings stay`() = runTest {
        val today = adapter().fetch(listOf(FixtureTime.TODAY), listOf(fsk)).single()

        val first = today.showtimes(fsk.id).first { it.sourceFilmId == "317641" }

        assertEquals(fsk.id, first.cinemaId)
        assertEquals("Parallele Leben", first.filmTitle)
        // 12:30 is long past at 22:40, but filtering by clock time is the query layer's job.
        assertEquals(LocalDateTime(2026, 11, 28, 12, 30), first.start)
        assertEquals(Version.OmU, first.version)
        assertEquals("OmU", first.rawVersion)
        assertEquals(false, first.is3D)
        assertEquals(SourceId.BERLIN_DE, first.source)
        assertEquals(FixtureTime.NOW, first.fetchedAt)
        assertEquals("https://www.berlin.de/kino/_bin/filmdetail.php/317641/", first.bookingUrl)
    }

    @Test
    fun `a cinema with no showings today but later ones is current and empty, closed that day`() = runTest {
        val (today, tomorrow) = adapter().fetch(listOf(FixtureTime.TODAY, FixtureTime.TOMORROW), listOf(templin))

        assertEquals(CinemaOutcome.Current(emptyList()), today.outcome(templin.id))
        assertEquals(3, tomorrow.showtimes(templin.id).size)
    }

    @Test
    fun `HTTP 410 means the cinema was removed, the other cinemas are unaffected`() = runTest {
        val result = adapter().fetch(listOf(FixtureTime.TODAY), listOf(removed, fsk)).single()

        val outcome = assertIs<CinemaOutcome.Unreachable>(result.outcome(removed.id))
        assertTrue(outcome.reason.startsWith("cinema removed"), outcome.reason)
        assertEquals(8, result.showtimes(fsk.id).size)
    }

    @Test
    fun `a 410 is an answer from the site, so the source itself is not unreachable`() = runTest {
        val result = adapter().fetch(listOf(FixtureTime.TODAY), listOf(removed)).single()

        assertIs<CinemaOutcome.Unreachable>(result.outcome(removed.id))
    }

    @Test
    fun `a date after the published horizon is not yet published, and costs no film pages`() = runTest {
        val saturdayAfter = LocalDate(2026, 12, 5)

        val result = adapter().fetch(listOf(saturdayAfter), listOf(fsk, templin)).single()

        listOf(fsk, templin).forEach { cinema ->
            val outcome = assertIs<CinemaOutcome.NotYetPublished>(result.outcome(cinema.id))
            assertTrue("2026-12-02" in outcome.reason, outcome.reason)
        }
        assertEquals(emptyList(), site.filmPageRequests)
    }

    @Test
    fun `a page without the program block is stale`() = runTest {
        site.cinema("30200", BerlinDePages.fsk.editedHtml { select("div.modul-accordion").remove() })

        val result = adapter().fetch(listOf(FixtureTime.TODAY), listOf(fsk)).single()

        assertIs<CinemaOutcome.Stale>(result.outcome(fsk.id))
    }

    @Test
    fun `a program that ends before the date although the horizon covers it is stale`() = runTest {
        val lastDay = LocalDate(2026, 12, 2)
        site.cinema("30200", BerlinDePages.fsk.editedHtml { select("tr:has(td:matchesOwn(^Mi, 02\\.12\\.26$))").remove() })

        val (today, wednesday) = adapter().fetch(listOf(FixtureTime.TODAY, lastDay), listOf(fsk))

        assertEquals(8, today.showtimes(fsk.id).size)
        val stale = assertIs<CinemaOutcome.Stale>(wednesday.outcome(fsk.id))
        assertTrue("2026-12-01" in stale.reason, stale.reason)
    }

    @Test
    fun `a past date is stale, because berlin de drops past days`() = runTest {
        val yesterday = LocalDate(2026, 11, 27)

        val result = adapter().fetch(listOf(yesterday), listOf(fsk)).single()

        assertIs<CinemaOutcome.Stale>(result.outcome(fsk.id))
    }

    @Test
    fun `one failing cinema page is unreachable for that cinema only`() = runTest {
        val result = adapter().fetch(listOf(FixtureTime.TODAY), listOf(catalogCinema("acud"), fsk)).single()

        val outcome = assertIs<CinemaOutcome.Unreachable>(result.outcome(catalogCinema("acud").id))
        assertTrue("HTTP 404" in outcome.reason, outcome.reason)
        assertEquals(8, result.showtimes(fsk.id).size)
    }

    @Test
    fun `if every cinema page fails, berlin de is unreachable for every date`() = runTest {
        var calls = 0
        val client = mockHttpClient {
            calls++
            if (calls == 1) throw IOException("connection reset") else respondError(HttpStatusCode.ServiceUnavailable)
        }

        val results = BerlinDeAdapter(client, FixtureTime.clock).fetch(listOf(FixtureTime.TODAY, FixtureTime.TOMORROW), listOf(fsk, zooPalast))

        assertEquals(listOf(FixtureTime.TODAY, FixtureTime.TOMORROW), results.map { it.date })
        results.forEach { result ->
            val unreachable = assertIs<SourceResult.Unreachable>(result)
            assertEquals(SourceId.BERLIN_DE, unreachable.source)
            assertEquals(FixtureTime.NOW, unreachable.fetchedAt)
        }
        assertEquals(2, calls)
    }

    @Test
    fun `genres from the film page are merged into the showings, a failing film page only costs a warning`() = runTest {
        val result = assertIs<SourceResult.Fetched>(adapter().fetch(listOf(FixtureTime.TODAY), listOf(zooPalast)).single())

        val showtimes = result.showtimes(zooPalast.id)
        val (panem, others) = showtimes.partition { it.sourceFilmId == "317282" }
        assertEquals(6, panem.size)
        assertTrue(panem.all { it.genres == setOf("Action") })
        assertTrue(others.all { it.genres.isEmpty() })

        // One film page per film showing on the requested date, and only those.
        val filmsToday = showtimes.mapNotNull { it.sourceFilmId }.distinct()
        assertEquals(filmsToday.map(BerlinDeUrls::filmPage), site.filmPageRequests)
        assertEquals(filmsToday.size - 1, result.warnings.count { "no genre for film" in it }, result.warnings.toString())
    }

    @Test
    fun `film pages are capped per fetch, and cached genres are not fetched again`() = runTest {
        val adapter = adapter(maxFilmPages = 3)

        val first = assertIs<SourceResult.Fetched>(adapter.fetch(listOf(FixtureTime.TODAY), listOf(zooPalast)).single())
        assertEquals(3, site.filmPageRequests.size)
        assertTrue(first.warnings.any { "limit of 3" in it }, first.warnings.toString())

        site.requests.clear()
        val panemAgain = adapter.fetch(listOf(FixtureTime.TODAY), listOf(zooPalast)).single()
            .showtimes(zooPalast.id).filter { it.sourceFilmId == "317282" }

        assertTrue(panemAgain.all { it.genres == setOf("Action") })
        assertEquals(3, site.filmPageRequests.size)
        assertTrue(BerlinDeUrls.filmPage("317282") !in site.filmPageRequests)
    }

    @Test
    fun `only kinodetail and filmdetail pages are requested`() = runTest {
        adapter().fetch(listOf(FixtureTime.TODAY, FixtureTime.TOMORROW), listOf(fsk, zooPalast, templin, removed))

        assertTrue(site.requests.isNotEmpty())
        assertTrue(
            site.requests.all { it.startsWith("https://www.berlin.de/kino/_bin/kinodetail.php/") || it.startsWith("https://www.berlin.de/kino/_bin/filmdetail.php/") },
            site.requests.toString(),
        )
    }

    @Test
    fun `no dates means no requests, no cinemas means empty results`() = runTest {
        assertEquals(emptyList(), adapter().fetch(emptyList(), listOf(fsk)))

        val result = assertIs<SourceResult.Fetched>(adapter().fetch(listOf(FixtureTime.TODAY), emptyList()).single())
        assertEquals(emptyMap(), result.cinemas)
        assertEquals(emptyList(), site.requests)
    }

    @Test
    fun `cancellation is not swallowed`() = runTest {
        val client = mockHttpClient { throw CancellationException("refresh cancelled") }

        assertFailsWith<CancellationException> { BerlinDeAdapter(client, FixtureTime.clock).fetch(listOf(FixtureTime.TODAY), listOf(fsk)) }
    }
}
