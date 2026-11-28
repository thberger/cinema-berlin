package berlin.cinema.sources.uci

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.SourceId
import berlin.cinema.testsupport.Fixtures
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.testCatalog

/** Shared test data for the UCI tests. Raw fixtures are untouched copies of research/samples/uci/. */
internal object UciTestData {

    /** Site 82 list view, rendered 2026-11-28 22:23:57: 8 performances today, 56 tomorrow. */
    val site82Html: String by lazy { Fixtures.text("uci/program-site-82.html") }

    /** Site 43 (Gropius Passagen) list view from the same evening. */
    val site43Html: String by lazy { Fixtures.text("uci/program-site-43.html") }

    /** Cloudflare's 403 challenge page from the booking host. */
    val challengeHtml: String by lazy { Fixtures.text("uci/cloudflare-challenge.html") }

    /** Parsing 1.3 MB takes a moment, so the tests share one parse. */
    val site82: UciPage.Program by lazy { UciProgramParser.parse(site82Html) as UciPage.Program }

    /** UCI Luxe Mercedes Platz, site 82: the only UCI cinema in cinemas.yaml. */
    val mercedesPlatz: Cinema by lazy { checkNotNull(testCatalog[CinemaId("uci-luxe-mercedes-platz")]) }

    /** A UCI cinema that cinemas.yaml doesn't have, e.g. Gropius Passagen (43). */
    fun uciCinema(id: String, siteId: String): Cinema =
        mercedesPlatz.copy(id = CinemaId(id), name = id, externalIds = mapOf(SourceId.UCI to siteId))

    /** The request context for site 82 at the fixture time (2026-11-28 22:40). */
    val request82 = UciRequest(CinemaId("uci-luxe-mercedes-platz"), "82", FixtureTime.NOW)

    /** A minimal program page in UCI's markup, for cases the real fixtures don't contain. */
    fun syntheticPage(films: List<String>, siteId: String = "82", firstDay: String = "20261128"): String = """
        <html><head><title>Programm UCI Kino</title><meta property="uci:cinemaId" content="$siteId"></head><body>
        <input id="fp-datum-0" class="form-check-input" type="checkbox" value="= $firstDay" data-filter-type="date" />
        ${films.joinToString("\n")}
        </body></html>
    """.trimIndent()

    fun syntheticFilm(title: String, filmId: String, performances: List<String>, genres: String = "Drama"): String = """
        <div data-schedule-filter-item="999"><div data-film-container data-film-id="999">
          <h2 class="film-container__description__text__eventtitle"><a href="/film/x/$filmId/berlin-east-side-gallery/82">$title</a></h2>
          <ul class="film-info infolist"><li>$genres</li></ul>
          ${performances.joinToString("\n")}
        </div></div>
    """.trimIndent()

    fun syntheticPerformance(perfId: String, date: String, time: String, version: String = "2d"): String =
        """<a href="https://buchung.uci-kinowelt.de/?perf_id=$perfId&amp;site_id=82" class="badge badge-performance"
           data-date="$date" data-time="$time" data-version="$version"><span>$time</span></a>"""
}
