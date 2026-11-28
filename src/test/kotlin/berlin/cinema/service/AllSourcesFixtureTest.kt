package berlin.cinema.service

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.SourceId
import berlin.cinema.sources.SourceAdapter
import berlin.cinema.sources.berlinde.BerlinDeAdapter
import berlin.cinema.sources.cinemaxx.CinemaxxAdapter
import berlin.cinema.sources.cinestar.CineStarAdapter
import berlin.cinema.sources.uci.UciAdapter
import berlin.cinema.sources.yorck.YorckAdapter
import berlin.cinema.testsupport.Fixtures
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.mockHttpClient
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * All five adapters against their saved responses at once, merged by [mergeSources].
 * Each adapter has its own detailed tests. This one checks that they fit together: our cinema IDs,
 * one result per date, and chain-first precedence across the whole catalog.
 */
class AllSourcesFixtureTest {

    /** A fake internet: every URL we have a saved response for, and 404 for everything else. */
    private val fakeWeb = mockHttpClient { request -> answer(request) }

    private fun MockRequestHandleScope.answer(request: HttpRequestData): HttpResponseData {
        val url = request.url
        val path = url.encodedPath
        if (url.host == "www.cinemaxx.de" && path == "/api/microservice/auth/token") {
            val cookies = listOf("microservicesToken=fake-access; path=/; HttpOnly", "microservicesRefreshToken=fake-refresh; path=/; HttpOnly")
            return respond(Fixtures.text("cinemaxx/auth-token.json"), HttpStatusCode.OK, headersOf(HttpHeaders.SetCookie to cookies))
        }
        val fixture: String? = when (url.host) {
            "www.yorck.de" -> when {
                path == "/filme" -> "yorck/program-today-one-session.html"
                path.endsWith("/de/filme/la-bola-negra.json") -> "yorck/film-detail-la-bola-negra.json"
                path.endsWith("/de/filme/die-tribute-von-panem-sunrise-on-the-reaping.json") -> "yorck/film-detail-die-tribute-von-panem.json"
                else -> null
            }
            "www.cinestar.de" -> mapOf(
                "/api/cinema/3/show/" to "cinestar/cubix-saturday-evening.json",
                "/api/cinema/9/show/" to "cinestar/kulturbrauerei-saturday-evening.json",
            )[path]
            "www.uci-kinowelt.de" -> "uci/program-site-82.html".takeIf { path == "/kinoprogramm/berlin-east-side-gallery/82/list" }
            "www.cinemaxx.de" -> mapOf(
                "2026-11-28" to "cinemaxx/today-late-evening-2026-11-28.json",
                "2026-11-29" to "cinemaxx/tomorrow-2026-11-29.json",
            )[url.parameters["showingDate"]]
            "www.berlin.de" -> mapOf(
                "/kino/_bin/kinodetail.php/30200" to "berlinde/cinema-fsk-omu-multi-time-cells.html",
                "/kino/_bin/kinodetail.php/30241" to "berlinde/cinema-zoo-palast-rows-per-version-3d.html",
                "/kino/_bin/kinodetail.php/30161" to "berlinde/cinema-babylon-mitte-year-in-title.html",
                "/kino/_bin/filmdetail.php/317282/" to "berlinde/film-panem-genre-action.html",
            )[path]
            else -> null
        }
        return fixture?.let { respond(Fixtures.text(it), HttpStatusCode.OK) } ?: respond("not found", HttpStatusCode.NotFound)
    }

    private val adapters: List<SourceAdapter> = listOf(
        YorckAdapter(fakeWeb, FixtureTime.clock, catalog = testCatalog),
        CineStarAdapter(fakeWeb, FixtureTime.clock),
        UciAdapter(fakeWeb, FixtureTime.clock),
        CinemaxxAdapter(fakeWeb, FixtureTime.clock),
        BerlinDeAdapter(fakeWeb, FixtureTime.clock),
    )

    /** Chain adapters get their chain's cinemas; berlin.de gets only the cinemas without a chain source. */
    private suspend fun fetchAll() = adapters.flatMap { adapter ->
        val cinemas = testCatalog.listedBy(adapter.id).filter { adapter.id != SourceId.BERLIN_DE || it.primarySource == SourceId.BERLIN_DE }
        adapter.fetch(listOf(FixtureTime.TODAY, FixtureTime.TOMORROW), cinemas)
    }

    @Test
    fun `every adapter returns one result per date`() = runTest {
        val results = fetchAll()

        assertEquals(SourceId.entries.flatMap { listOf(it to FixtureTime.TODAY, it to FixtureTime.TOMORROW) }.toSet(), results.map { it.source to it.date }.toSet())
        assertEquals(10, results.size)
    }

    @Test
    fun `tomorrow every chain cinema is served by its chain and berlin de fills in the rest`() = runTest {
        val day = mergeSources(FixtureTime.TOMORROW, testCatalog.cinemas, fetchAll())

        assertEquals(48, day.coverage.size)
        val chainCinemas = testCatalog.cinemas.filter { it.primarySource != SourceId.BERLIN_DE }
        chainCinemas.forEach { assertEquals(it.primarySource, day.coverage.getValue(it.id).usedSource, "coverage of ${it.id}") }

        val withSavedPage = listOf("fsk", "zoo-palast", "babylon-mitte").map(::CinemaId)
        withSavedPage.forEach { assertEquals(SourceId.BERLIN_DE, day.coverage.getValue(it).usedSource, "coverage of $it") }

        // berlin.de-only cinemas without a saved page got a 404: missing, and the report says why.
        val missing = day.coverage.values.filter { it.isMissing }
        assertEquals(48 - chainCinemas.size - withSavedPage.size, missing.size)
        assertTrue(missing.all { coverage -> coverage.problems.single().kind == SourceProblem.Kind.UNREACHABLE })
    }

    @Test
    fun `the merged day is chronological, all on that date, one source per cinema`() = runTest {
        val day = mergeSources(FixtureTime.TOMORROW, testCatalog.cinemas, fetchAll())

        assertEquals(day.showtimes.sortedBy { it.start }.map { it.start }, day.showtimes.map { it.start })
        assertTrue(day.showtimes.all { it.start.date == FixtureTime.TOMORROW })
        assertTrue(day.showtimes.groupBy { it.cinemaId }.values.all { shows -> shows.map { it.source }.distinct().size == 1 })

        // Chain sessions tomorrow, per research: Yorck 148, CineStar 36 + 31, UCI 56, CinemaxX 84.
        val perSource = day.showtimes.groupingBy { it.source }.eachCount()
        assertEquals(mapOf(SourceId.YORCK to 148, SourceId.CINESTAR to 67, SourceId.UCI to 56, SourceId.CINEMAXX to 84), perSource - SourceId.BERLIN_DE)
        assertTrue(perSource.getValue(SourceId.BERLIN_DE) > 0)
    }
}
