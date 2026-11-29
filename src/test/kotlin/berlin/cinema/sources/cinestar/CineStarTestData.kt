package berlin.cinema.sources.cinestar

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.Showtime
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.Fixtures
import berlin.cinema.testsupport.testCatalog
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.time.Instant

/** Fixtures and helpers shared by the CineStar tests. All fixtures are raw API responses from Sat 2026-11-28, ~22:40. */
internal object CineStarFixtures {
    /** `/api/cinema/3/show/?appVersion=1.6.0`, Cubix. */
    const val CUBIX = "cubix-saturday-evening.json"

    /** `/api/cinema/9/show/?appVersion=1.6.0`, KulturBrauerei. */
    const val KULTURBRAUEREI = "kulturbrauerei-saturday-evening.json"

    /** KulturBrauerei without `appVersion`: an ~18 min older CDN copy that still lists the started 22:20 show. */
    const val KULTURBRAUEREI_OLD_COPY = "kulturbrauerei-old-cdn-copy.json"

    /** The Cubix cinema HTML page, standing in for an HTML error page or bot challenge. */
    const val HTML_PAGE = "html-instead-of-json.html"

    val cubix: Cinema get() = cinema("cinestar-cubix")
    val kulturbrauerei: Cinema get() = cinema("kulturbrauerei")

    fun text(fixture: String): String = Fixtures.text("cinestar/$fixture")

    fun read(fixture: String, cinema: Cinema, fetchedAt: Instant = FixtureTime.NOW): CineStarResponse =
        CineStarParser.read(text(fixture), cinema, fetchedAt)

    fun program(fixture: String, cinema: Cinema, fetchedAt: Instant = FixtureTime.NOW): CineStarResponse.Program =
        assertIs<CineStarResponse.Program>(read(fixture, cinema, fetchedAt))

    private fun cinema(id: String): Cinema = assertNotNull(testCatalog[CinemaId(id)], "cinema $id in cinemas.yaml")
}

/** The showtimes of a `Current` outcome; fails the test for any other outcome. */
internal fun CineStarResponse.currentOn(date: LocalDate): List<Showtime> =
    assertIs<CinemaOutcome.Current>(outcomeFor(date), "outcome for $date").showtimes

/** The single showtime of [title] starting at [time] ("13:50"). */
internal fun List<Showtime>.showtime(title: String, time: String): Showtime =
    single { it.filmTitle == title && it.start.time.toString() == time }

/** This response with the `cinema` field removed from the first showtime of the first show that has one. */
internal fun String.withoutCinemaOnFirstShowtime(): String {
    val shows = cineStarJson.parseToJsonElement(this).jsonArray.toMutableList()
    val index = shows.indexOfFirst { it.jsonObject["showtimes"]?.jsonArray?.isNotEmpty() == true }
    val show = shows[index].jsonObject
    val showtimes = show.getValue("showtimes").jsonArray
    val first = JsonObject(showtimes.first().jsonObject - "cinema")
    shows[index] = JsonObject(show + ("showtimes" to JsonArray(listOf(first) + showtimes.drop(1))))
    return JsonArray(shows).toString()
}
