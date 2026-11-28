package berlin.cinema.sources.berlinde

import berlin.cinema.domain.Chain
import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.SourceId
import berlin.cinema.testsupport.Fixtures
import berlin.cinema.testsupport.mockHttpClient
import berlin.cinema.testsupport.testCatalog
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import kotlin.test.assertNotNull

/** Raw berlin.de pages saved on 2026-11-28 ~22:38 (horizon 02.12.2026), renamed by scenario. */
internal object BerlinDePages {
    val fsk = page("cinema-fsk-omu-multi-time-cells.html")
    val zooPalast = page("cinema-zoo-palast-rows-per-version-3d.html")
    val babylonKreuzberg = page("cinema-babylon-kreuzberg-dfmenglu.html")
    val babylonMitte = page("cinema-babylon-mitte-year-in-title.html")
    val cubix = page("cinema-cubix-chain-ticket-link.html")
    val templinClosedToday = page("cinema-templin-closed-today.html")
    val removed410 = page("cinema-removed-410.html")

    val filmPanem = page("film-panem-genre-action.html")
    val filmGoldrausch = page("film-goldrausch-genre-stummfilm.html")
    val filmFestivalWithoutGenre = page("film-festival-event-no-genre.html")

    private fun page(name: String) = Fixtures.text("berlinde/$name")
}

/** A copy of this page with [edit] applied, for synthetic scenarios built from real markup. */
internal fun String.editedHtml(edit: Document.() -> Unit): String = Jsoup.parse(this).apply(edit).outerHtml()

internal fun catalogCinema(id: String): Cinema = assertNotNull(testCatalog[CinemaId(id)], "cinema $id in cinemas.yaml")

/** For fixtures of cinemas that aren't in cinemas.yaml (MC Templin, the removed ID). */
internal fun berlinDeOnlyCinema(id: String, berlinDeId: String) = Cinema(
    id = CinemaId(id),
    name = id,
    district = "Test",
    ortsteil = "Test",
    insideRing = false,
    chain = Chain.INDEPENDENT,
    address = "Test",
    externalIds = mapOf(SourceId.BERLIN_DE to berlinDeId),
)

/**
 * A fake www.berlin.de on Ktor's MockEngine: serves the registered pages, answers 404 for anything
 * else, and records every requested URL in order.
 */
internal class FakeBerlinDe {
    private val responses = mutableMapOf<String, Pair<HttpStatusCode, String>>()

    val requests = mutableListOf<String>()

    val filmPageRequests: List<String> get() = requests.filter { "/filmdetail.php/" in it }

    fun cinema(berlinDeId: String, html: String, status: HttpStatusCode = HttpStatusCode.OK) = apply {
        responses[BerlinDeUrls.cinemaPage(berlinDeId)] = status to html
    }

    fun film(filmId: String, html: String) = apply {
        responses[BerlinDeUrls.filmPage(filmId)] = HttpStatusCode.OK to html
    }

    val client: HttpClient = mockHttpClient { request ->
        val url = request.url.toString()
        requests += url
        val (status, body) = responses[url] ?: (HttpStatusCode.NotFound to "Not found")
        respond(body, status, headersOf(HttpHeaders.ContentType, "text/html; charset=utf-8"))
    }
}
