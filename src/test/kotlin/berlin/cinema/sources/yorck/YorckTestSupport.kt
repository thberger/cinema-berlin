package berlin.cinema.sources.yorck

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.testsupport.Fixtures
import berlin.cinema.testsupport.testCatalog
import io.ktor.http.Headers
import kotlin.test.assertIs

/** Raw `/filme` and film detail responses captured on 2026-11-28 (see docs/research/yorck.md §8). */
internal object YorckFixtures {
    /** `filme.html`, generated ~22:35: one session left today (Rollberg 22:45), tomorrow complete. */
    const val PROGRAM = "yorck/program-today-one-session.html"

    /** `filme_3.html`, generated ~22:54: the 22:45 show is gone, so no session today at all. */
    const val PROGRAM_TODAY_EMPTY = "yorck/program-today-empty.html"

    const val DETAIL_LA_BOLA_NEGRA = "yorck/film-detail-la-bola-negra.json"
    const val DETAIL_PANEM = "yorck/film-detail-die-tribute-von-panem.json"

    /** What yorck.de answers for an unknown `/_next/data/<buildId>/…` URL: a 404 page with empty pageProps. */
    const val NOT_FOUND = "yorck/not-found-404.html"

    // The program pages are 3 MB each; read them once per test run.
    val program: String by lazy { Fixtures.text(PROGRAM) }
    val programTodayEmpty: String by lazy { Fixtures.text(PROGRAM_TODAY_EMPTY) }

    /**
     * The response headers saved next to a fixture (`<name>.headers.txt`, raw HTTP/2 header lines).
     * Only the ones the adapter reads are kept; `content-encoding: gzip` would be a lie for the unzipped body.
     */
    fun headersOf(fixture: String): Headers {
        val kept = setOf("date", "age", "x-vercel-cache", "content-type")
        val headersFile = fixture.substringBeforeLast('.') + ".headers.txt"
        return Headers.build {
            Fixtures.text(headersFile).lineSequence()
                .drop(1) // status line
                .map { it.split(":", limit = 2) }
                .filter { it.size == 2 && it[0].trim().lowercase() in kept }
                .forEach { (name, value) -> append(name.trim(), value.trim()) }
        }
    }
}

/** All 14 Yorck cinemas from the real cinemas.yaml. */
internal val yorckCinemas: List<Cinema> by lazy { testCatalog.listedBy(SourceId.YORCK) }

internal val yorckCinemaIds: Set<String> by lazy { yorckCinemas.mapNotNull { it.externalId(SourceId.YORCK) }.toSet() }

internal fun SourceResult.fetched(): SourceResult.Fetched = assertIs<SourceResult.Fetched>(this)

internal fun SourceResult.Fetched.outcome(cinemaId: String): CinemaOutcome? = cinemas[CinemaId(cinemaId)]

/** The showtimes of one cinema, failing the test unless its outcome is `Current`. */
internal fun SourceResult.Fetched.current(cinemaId: String): List<Showtime> =
    assertIs<CinemaOutcome.Current>(outcome(cinemaId), "outcome of $cinemaId").showtimes

/** A minimal `/filme` page around the given `films` and `specials` JSON arrays. */
internal fun syntheticProgram(films: String, specials: String = "[]", buildId: String = "testBuild"): String =
    """<!DOCTYPE html><html><body><div id="__next"></div>""" +
        """<script id="__NEXT_DATA__" type="application/json">""" +
        """{"props":{"pageProps":{"films":$films,"specials":$specials}},"page":"/filme","buildId":"$buildId"}""" +
        """</script></body></html>"""

/** One session as Yorck writes it in `fields.sessions[]`. */
internal fun sessionJson(id: String, startTime: String, vararg formats: String): String =
    """{"sys":{"id":"$id"},"fields":{"startTime":"$startTime","formats":[${formats.joinToString(",") { "\"$it\"" }}],""" +
        """"cinema":{"fields":{"name":"Irrelevant ","accessibility":"x"}}}}"""
