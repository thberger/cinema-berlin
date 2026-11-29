package berlin.cinema.sources.cinestar

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.sources.cinestar.CineStarFixtures.CUBIX
import berlin.cinema.sources.cinestar.CineStarFixtures.HTML_PAGE
import berlin.cinema.sources.cinestar.CineStarFixtures.KULTURBRAUEREI
import berlin.cinema.sources.cinestar.CineStarFixtures.KULTURBRAUEREI_OLD_COPY
import berlin.cinema.sources.cinestar.CineStarFixtures.cubix
import berlin.cinema.sources.cinestar.CineStarFixtures.kulturbrauerei
import berlin.cinema.sources.cinestar.CineStarFixtures.program
import berlin.cinema.sources.cinestar.CineStarFixtures.read
import berlin.cinema.testsupport.FixtureTime.NOW
import berlin.cinema.testsupport.FixtureTime.TODAY
import berlin.cinema.testsupport.FixtureTime.TOMORROW
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.JsonElement
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

class CineStarParserTest {

    @Test
    fun `today and tomorrow have the showtime counts seen at 22 38`() {
        val cubixProgram = read(CUBIX, cubix)
        val kulturbrauereiProgram = read(KULTURBRAUEREI, kulturbrauerei)

        assertEquals(5, cubixProgram.currentOn(TODAY).size)
        assertEquals(36, cubixProgram.currentOn(TOMORROW).size)
        assertEquals(5, kulturbrauereiProgram.currentOn(TODAY).size)
        assertEquals(31, kulturbrauereiProgram.currentOn(TOMORROW).size)
    }

    @Test
    fun `a showtime takes title genres and film ID from the show and gets a built booking link`() {
        val panem = read(CUBIX, cubix).currentOn(TOMORROW).showtime("Die Tribute von Panem - Sunrise on the Reaping", "13:50")

        val expected = Showtime(
            cinemaId = CinemaId("cinestar-cubix"),
            filmTitle = "Die Tribute von Panem - Sunrise on the Reaping",
            start = LocalDateTime(2026, 11, 29, 13, 50),
            version = Version.DF,
            is3D = false,
            genres = setOf("Action"),
            source = SourceId.CINESTAR,
            fetchedAt = NOW,
            sourceFilmId = "29958",
            bookingUrl = "https://webticketing3.cinestar.de/?cinemaId=46776&movieSessionId=262508",
            rawVersion = "LANG_DE",
        )
        assertEquals(expected, panem)
    }

    @Test
    fun `every showing of a result starts on the requested local date`() {
        val showtimes = read(KULTURBRAUEREI, kulturbrauerei).currentOn(TOMORROW)

        assertTrue(showtimes.all { it.start.date == TOMORROW })
        assertTrue(showtimes.all { it.cinemaId == CinemaId("kulturbrauerei") })
        assertEquals(showtimes.sortedBy { it.start }, showtimes, "sorted by start")
    }

    @Test
    fun `genres list all genres, and an event's subtitle is its type, not a genre`() {
        val showtimes = read(CUBIX, cubix).currentOn(TOMORROW)

        assertEquals(setOf("Fantasy", "Trickfilm"), showtimes.showtime("Wie verhext", "19:40").genres)
        // Event with subtitle "Preview": the genres come from `genres` only.
        assertEquals(setOf("Abenteuer", "Trickfilm"), showtimes.showtime("Happy Family Preview: Asterix im Königreich Nubien", "14:30").genres)
        // Event with `"genres": null`.
        assertEquals(emptySet(), showtimes.showtime("Saint Nicholas and the Lost Letter", "12:00").genres)
    }

    @Test
    fun `events without a film ID fall back to the prefixed show ID and the ticketing link`() {
        val saintNicholas = read(CUBIX, cubix).currentOn(TOMORROW).showtime("Saint Nicholas and the Lost Letter", "12:00")

        assertEquals("show:229902", saintNicholas.sourceFilmId)
        assertEquals("https://webticketing3.cinestar.de/?cinemaId=46776&movieSessionId=262284", saintNicholas.bookingUrl)
    }

    @Test
    fun `movie shows with object attributes and event shows with array attributes both parse`() {
        // "Wie verhext" is a movie whose show-level attributes are an object, Royal Ballet an event with an array.
        val showtimes = read(CUBIX, cubix).currentOn(TOMORROW)

        assertEquals(8, showtimes.count { it.filmTitle == "Wie verhext" })
        assertEquals(Version.OmU, showtimes.showtime("The Royal Ballet 2026/27: Der Nussknacker", "16:30").version)
    }

    @Test
    fun `the horizon is the last day of the weekly program, so the following Thursday is not yet published`() {
        val program = program(CUBIX, cubix)

        assertEquals(LocalDate(2026, 12, 2), program.horizon)
        assertEquals(28, program.currentOn(LocalDate(2026, 12, 2)).size)
        // On 03.12. only one presale film and events are listed; that is not a published program.
        assertIs<CinemaOutcome.NotYetPublished>(program.outcomeFor(LocalDate(2026, 12, 3)))
        assertIs<CinemaOutcome.NotYetPublished>(read(KULTURBRAUEREI, kulturbrauerei).outcomeFor(LocalDate(2026, 12, 3)))
    }

    @Test
    fun `a single special screening of a running film doesn't stretch the horizon`() {
        // Four released films on 29. and 30.11.; one of them also has a special screening on Fri 04.12.
        val films = (1..4).joinToString(",") { n ->
            val special = if (n == 1) """,{"id":${n}9,"cinema":3,"datetime":"2026-12-04 20:00 CET","attributes":["LANG_DE"]}""" else ""
            """{"_type":"movie","id":$n,"movie":$n,"cinema":3,"title":"Film $n","startDate":"2026-11-01 00:00 CET","showtimes":[
                {"id":${n}1,"cinema":3,"datetime":"2026-11-29 20:00 CET","attributes":["LANG_DE"]},
                {"id":${n}2,"cinema":3,"datetime":"2026-11-30 20:00 CET","attributes":["LANG_DE"]}$special]}"""
        }
        val program = assertIs<CineStarResponse.Program>(CineStarParser.read("[$films]", cubix, NOW))

        assertEquals(LocalDate(2026, 11, 30), program.horizon)
        assertIs<CinemaOutcome.NotYetPublished>(program.outcomeFor(LocalDate(2026, 12, 1)))
        assertIs<CinemaOutcome.NotYetPublished>(program.outcomeFor(LocalDate(2026, 12, 4)))
    }

    @Test
    fun `late in the evening before an unpublished week, today is current and tomorrow is not`() {
        // 22:40: two films still to come today, and tomorrow only an event. No program run starts by tomorrow.
        val body = """
            [{"_type":"movie","id":1,"movie":1,"cinema":3,"title":"Film 1","startDate":"2026-11-01 00:00 CET",
              "showtimes":[{"id":11,"cinema":3,"datetime":"2026-11-28 23:00 CET","attributes":["LANG_DE"]}]},
             {"_type":"movie","id":2,"movie":2,"cinema":3,"title":"Film 2","startDate":"2026-11-01 00:00 CET",
              "showtimes":[{"id":21,"cinema":3,"datetime":"2026-11-28 23:10 CET","attributes":["LANG_DE"]}]},
             {"_type":"event","id":3,"cinema":3,"title":"Live aus der MET","startDate":"2026-11-29 00:00 CET",
              "showtimes":[{"id":31,"cinema":3,"datetime":"2026-11-29 19:00 CET","attributes":["LANG_DE"]}]}]
        """.trimIndent()
        val program = assertIs<CineStarResponse.Program>(CineStarParser.read(body, cubix, NOW))

        assertEquals(null, program.horizon)
        assertEquals(2, program.currentOn(TODAY).size)
        assertIs<CinemaOutcome.NotYetPublished>(program.outcomeFor(TOMORROW))
    }

    @Test
    fun `a showtime without a cinema field is kept, with a warning`() {
        val withoutField = CineStarFixtures.text(CUBIX).withoutCinemaOnFirstShowtime()

        val program = assertIs<CineStarResponse.Program>(CineStarParser.read(withoutField, cubix, NOW))

        assertEquals(program(CUBIX, cubix).showings, program.showings)
        assertTrue(program.warnings.any { "1 showtimes without a cinema field" in it }, program.warnings.toString())
    }

    @Test
    fun `a date before the fetch date is stale because started shows are gone`() {
        assertIs<CinemaOutcome.Stale>(read(CUBIX, cubix).outcomeFor(LocalDate(2026, 11, 27)))
    }

    @Test
    fun `showtimes for another cinema make the response stale`() {
        val response = read(KULTURBRAUEREI, cubix)

        assertEquals(CineStarResponse.WrongCinema(expectedId = "3", foundIds = setOf("9")), response)
        assertIs<CinemaOutcome.Stale>(response.outcomeFor(TOMORROW))
    }

    @Test
    fun `an HTML page instead of JSON makes the cinema unreachable`() {
        val response = read(HTML_PAGE, cubix)

        assertIs<CineStarResponse.Failed>(response)
        assertIs<CinemaOutcome.Unreachable>(response.outcomeFor(TODAY))
    }

    @Test
    fun `a response without regular film showtimes is stale`() {
        val response = CineStarParser.read("[]", cubix, NOW)

        assertIs<CinemaOutcome.Stale>(response.outcomeFor(TOMORROW))
    }

    @Test
    fun `presale showtimes the site hides are dropped, greyed-out ones are kept`() {
        val beforePresale = program(CUBIX, cubix).showings.map { it.showtime.filmTitle }
        // Ice Age's presale starts on 30.11. at 12:00 (`hide_showtimes`); afterwards its 69 showtimes appear.
        val afterPresale = program(CUBIX, cubix, fetchedAt = Instant.parse("2026-11-30T11:00:00Z")).showings.map { it.showtime.filmTitle }

        assertEquals(0, beforePresale.count { it == "Ice Age: Am Siedepunkt" })
        assertEquals(69, afterPresale.count { it == "Ice Age: Am Siedepunkt" })
        // Jumanji's presale hasn't started either, but its schedule has no hide type: shown greyed out, so kept.
        assertEquals(3, program(KULTURBRAUEREI, kulturbrauerei).showings.count { it.showtime.filmTitle == "Jumanji: Open World" })
    }

    @Test
    fun `shows without showtimes are skipped and sneaks keep their placeholder title`() {
        val titles = program(CUBIX, cubix).showings.map { it.showtime.filmTitle }.toSet()

        assertTrue(titles.none { "Ramayana" in it })
        assertTrue("CineSneak OV: The original surprise preview" in titles)
    }

    @Test
    fun `the older CDN copy still parses and is only flagged once a show started more than 30 min ago`() {
        val atFetch = program(KULTURBRAUEREI_OLD_COPY, kulturbrauerei)
        val later = program(KULTURBRAUEREI_OLD_COPY, kulturbrauerei, fetchedAt = Instant.parse("2026-11-28T22:00:00Z"))

        assertEquals(6, atFetch.currentOn(TODAY).size)
        assertEquals("22:20", atFetch.currentOn(TODAY).first().start.time.toString())
        assertEquals(31, atFetch.currentOn(TOMORROW).size)
        assertEquals(emptyList(), atFetch.warnings)
        assertTrue(later.warnings.single().contains("old CDN copy"), later.warnings.toString())
        assertEquals(emptyList(), program(KULTURBRAUEREI, kulturbrauerei, fetchedAt = Instant.parse("2026-11-28T22:00:00Z")).warnings)
    }

    @Test
    fun `duplicate sessions are merged and malformed entries are skipped with a warning`() {
        val body = """
            [
              {"_type":"movie","id":1,"cinema":3,"title":"Film &amp; Freunde ","startDate":"2026-11-01 00:00 CET",
               "attributes":{"0":"LANG_DE"},"detailLink":"/kino-berlin-cubix-am-alexanderplatz/film/film",
               "showtimes":[
                 {"id":10,"cinema":3,"datetime":"2026-11-29 20:00 CET","systemId":"500","system":"vista","attributes":["LANG_DE","SomethingNew"]},
                 {"id":11,"cinema":3,"datetime":"2026-11-29 20:00 CET","systemId":"500","system":"vista","attributes":["LANG_DE"]},
                 {"id":12,"cinema":3,"datetime":"tomorrow at eight","systemId":"501","attributes":["LANG_DE"]}
               ]},
              {"_type":"movie","id":2,"cinema":3,"title":{"unexpected":"object"},"showtimes":[]}
            ]
        """.trimIndent()

        val program = assertIs<CineStarResponse.Program>(CineStarParser.read(body, cubix, NOW))

        // One film is too few for a program day, so the parsed showings are checked, not the outcome.
        val showtime = program.showings.single().showtime
        assertEquals("Film & Freunde", showtime.filmTitle)
        assertEquals(Version.DF, showtime.version)
        assertEquals(listOf("Skipped 1 malformed shows", "Skipped 1 showtimes without a readable title or datetime"), program.warnings)
    }

    @Test
    fun `without a known ticketing cinema the booking link is the film page`() {
        val body = """
            [{"_type":"movie","id":1,"cinema":3,"title":"Film","startDate":"2026-11-01 00:00 CET",
              "detailLink":"/kino-berlin-cubix-am-alexanderplatz/film/film",
              "showtimes":[{"id":10,"cinema":3,"datetime":"2026-11-29 20:00 CET","attributes":["LANG_DE"]}]}]
        """.trimIndent()

        val showtime = assertIs<CineStarResponse.Program>(CineStarParser.read(body, cubix, NOW)).showings.single().showtime

        assertEquals("https://www.cinestar.de/kino-berlin-cubix-am-alexanderplatz/film/film", showtime.bookingUrl)
        assertEquals("show:1", showtime.sourceFilmId)
    }

    @Test
    fun `show attributes are read as codes in both shapes`() {
        val element = { json: String -> cineStarJson.parseToJsonElement(json) }

        assertEquals(listOf("2D", "LANG_DE"), element("""["2D","LANG_DE"]""").attributeCodes())
        assertEquals(listOf("2D", "LANG_DE"), element("""{"0":"2D","2":"LANG_DE"}""").attributeCodes())
        assertEquals(emptyList(), element("null").attributeCodes())
        val missing: JsonElement? = null
        assertEquals(emptyList(), missing.attributeCodes())
    }
}
