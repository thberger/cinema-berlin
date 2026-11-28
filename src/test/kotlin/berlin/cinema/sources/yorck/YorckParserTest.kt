package berlin.cinema.sources.yorck

import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.domain.Version
import berlin.cinema.testsupport.Fixtures
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.FixtureTime.TODAY
import berlin.cinema.testsupport.FixtureTime.TOMORROW
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class YorckParserTest {

    private fun parse(
        html: String = YorckFixtures.program,
        dates: List<LocalDate> = listOf(TODAY, TOMORROW),
        knownCinemaIds: Set<String>? = yorckCinemaIds,
    ): List<SourceResult> = YorckParser.parse(html, dates, yorckCinemas, FixtureTime.NOW, knownCinemaIds = knownCinemaIds)

    private fun parsedPage(html: String = YorckFixtures.program): YorckPage =
        when (val parsed = YorckPageParser.parse(html)) {
            is YorckPageParse.Parsed -> parsed.page
            is YorckPageParse.Invalid -> fail("page not parsed: ${parsed.reason}")
        }

    @Test
    fun `tomorrow has the full program of all 14 cinemas`() {
        val tomorrow = parse()[1].fetched()

        val countsPerCinema = tomorrow.cinemas.mapKeys { it.key.value }
            .mapValues { (cinema, _) -> tomorrow.current(cinema).size }
        assertEquals(
            mapOf(
                "delphi-lux" to 30, "kant-kino" to 21, "filmtheater-am-friedrichshain" to 21, "rollberg" to 16,
                "passage" to 14, "blauer-stern" to 9, "yorck" to 8, "babylon-kreuzberg" to 7,
                "capitol-dahlem" to 4, "cinema-paris" to 4, "delphi-filmpalast" to 4, "international" to 4,
                "neues-off" to 3, "odeon" to 3,
            ),
            countsPerCinema,
        )
        assertEquals(148, countsPerCinema.values.sum())
        assertEquals(SourceId.YORCK, tomorrow.source)
        assertEquals(TOMORROW, tomorrow.date)
        assertEquals(FixtureTime.NOW, tomorrow.fetchedAt)
        assertEquals(emptyList(), tomorrow.warnings)
    }

    @Test
    fun `late in the evening today holds only the remaining show, and every other cinema is current and empty`() {
        val today = parse()[0].fetched()

        assertEquals(yorckCinemas.map { it.id }.toSet(), today.cinemas.keys)
        val rollberg = today.current("rollberg").single()
        assertEquals(LocalDateTime(2026, 11, 28, 22, 45), rollberg.start)
        today.cinemas.keys.filter { it.value != "rollberg" }.forEach { assertEquals(emptyList(), today.current(it.value)) }
    }

    @Test
    fun `once the last show of the day has started, today is current and empty for every cinema`() {
        val (today, tomorrow) = parse(html = YorckFixtures.programTodayEmpty).map { it.fetched() }

        yorckCinemas.forEach { assertEquals(emptyList(), today.current(it.id.value), "today at ${it.id}") }
        assertEquals(148, yorckCinemas.sumOf { tomorrow.current(it.id.value).size })
    }

    @Test
    fun `sessions listed only under a special are included, titled after the assigned film`() {
        val (today, tomorrow) = parse().map { it.fetched() }

        // Listed as special "Creepy Crypt " (trailing space) with the assigned film "Black Friday".
        val blackFriday = today.current("rollberg").single()
        assertEquals("Black Friday", blackFriday.filmTitle)
        assertEquals(Version.OV, blackFriday.version)
        assertEquals("OV,Creepy C", blackFriday.rawVersion)
        assertEquals("https://www.yorck.de/specials/creepy-crypt", blackFriday.bookingUrl)
        assertNull(blackFriday.sourceFilmId)
        assertEquals(emptySet(), blackFriday.genres)

        val reading = tomorrow.current("international").single { it.filmTitle == "Literatur LIVE: Weihnachten mit Charles Dickens" }
        assertEquals(LocalDateTime(2026, 11, 29, 11, 0), reading.start)
        assertEquals(Version.DF, reading.version)
        assertEquals("DF,Lesung", reading.rawVersion)

        // "Die Ideen" is also a regular film, but this festival show is listed only under the special.
        val festival = tomorrow.current("delphi-lux").single { it.start == LocalDateTime(2026, 11, 29, 17, 0) && it.filmTitle == "Die Ideen" }
        assertNull(festival.sourceFilmId)
        assertEquals("https://www.yorck.de/specials/21-around-the-world-in-14-films", festival.bookingUrl)
    }

    @Test
    fun `film sessions carry the film's ID, main genre and film page`() {
        val tomorrow = parse()[1].fetched()

        val laBolaNegra = tomorrow.current("cinema-paris").single { it.start == LocalDateTime(2026, 11, 29, 11, 0) }
        assertEquals("La Bola Negra", laBolaNegra.filmTitle)
        assertEquals("HO00006070", laBolaNegra.sourceFilmId)
        assertEquals(setOf("Drama"), laBolaNegra.genres)
        assertEquals("https://www.yorck.de/filme/la-bola-negra", laBolaNegra.bookingUrl)
        assertEquals(Version.OmU, laBolaNegra.version)
        assertEquals(SourceId.YORCK, laBolaNegra.source)
    }

    @Test
    fun `versions and 3D come from the formats tags`() {
        val tomorrow = parse()[1].fetched()
        fun showing(cinema: String, hour: Int, title: String) =
            tomorrow.current(cinema).single { it.start == LocalDateTime(2026, 11, 29, hour, 0) && it.filmTitle == title }

        assertEquals(Version.DF, showing("delphi-lux", 11, "Wild Horse Nine").version) // "DF"
        assertEquals(Version.OmeU, showing("odeon", 13, "La Bola Negra").version) // "OmeU"
        assertEquals(Version.OV, showing("delphi-filmpalast", 11, "Carmen Jones").version) // "OV"
        assertEquals(Version.DF, showing("blauer-stern", 12, "Wie verhext").version) // "DF,KF"

        val threeD = showing("kant-kino", 14, "From Inside Out") // "3D,DF"
        assertEquals(Version.DF, threeD.version)
        assertTrue(threeD.is3D)
        assertEquals("3D,DF", threeD.rawVersion)
    }

    @Test
    fun `sneak previews without a language tag and sessions with two language tags get an unknown version`() {
        val sessions = parsedPage().sessions.associateBy { it.id }

        assertEquals(Version.Unknown("Sneak"), sessions.getValue("1005-9427").format.version)
        assertEquals(Version.Unknown("OmU,DF,SV"), sessions.getValue("1010-50703").format.version)
        assertEquals(Version.Unknown("OmU,OmeU,SV"), sessions.getValue("1008-6944").format.version)
    }

    @Test
    fun `sessions from films and specials are deduplicated by session ID, and the film's context wins`() {
        val page = parsedPage()

        assertEquals(584, page.sessions.size)
        assertEquals(584, page.sessions.map { it.id }.toSet().size)
        assertEquals(18, page.sessions.count { it.film.filmId == null }) // listed only under specials
        // Also listed under the special "Heilige Previewnacht " (trailing space).
        val preview = page.sessions.single { it.id == "1010-50703" }
        assertNotNull(preview.film.filmId)
        assertEquals("Heilige Previewnacht", preview.film.title)
        assertTrue(preview.film.bookingUrl.orEmpty().startsWith("https://www.yorck.de/filme/"))
    }

    @Test
    fun `start times with an offset become Berlin wall-clock times, also in summer`() {
        val sessions = parsedPage().sessions.associateBy { it.id }

        assertEquals(LocalDateTime(2026, 11, 29, 11, 0), sessions.getValue("1009-6225").start) // +01:00
        assertEquals(LocalDateTime(2027, 5, 4, 20, 0), sessions.getValue("1009-6598").start) // +02:00
    }

    @Test
    fun `the regular program ends on Wednesday, so later dates are not yet published for any cinema`() {
        val results = parse(dates = listOf(LocalDate(2026, 12, 2), LocalDate(2026, 12, 3), LocalDate(2027, 3, 15)))
            .map { it.fetched() }

        assertEquals(LocalDate(2026, 12, 2), YorckProgram(parsedPage(), FixtureTime.NOW).coverage.horizon)
        assertEquals(104, yorckCinemas.sumOf { results[0].current(it.id.value).size })
        // Thursday has 5 presale sessions and 15.03. a reading, but neither is a regular program day.
        results.drop(1).forEach { result ->
            assertEquals(yorckCinemas.size, result.cinemas.size)
            result.cinemas.values.forEach { assertIs<CinemaOutcome.NotYetPublished>(it) }
        }
    }

    @Test
    fun `a day before the snapshot is stale, because started shows are gone`() {
        val yesterday = parse(dates = listOf(LocalDate(2026, 11, 27))).single().fetched()

        yesterday.cinemas.values.forEach { assertIs<CinemaOutcome.Stale>(it) }
    }

    @Test
    fun `one result per requested date, in the requested order`() {
        val dates = listOf(TOMORROW, TODAY, LocalDate(2027, 1, 15), TOMORROW)

        assertEquals(dates, parse(dates = dates).map { it.date })
    }

    @Test
    fun `a page without __NEXT_DATA__ is unreachable`() {
        val results = parse(html = "<!DOCTYPE html><html><body><h1>Wartungsarbeiten</h1></body></html>")

        assertEquals(2, results.size)
        results.forEach { assertTrue(assertIs<SourceResult.Unreachable>(it).reason.contains("__NEXT_DATA__")) }
    }

    @Test
    fun `the 404 page has __NEXT_DATA__ but no program, so it is unreachable too`() {
        val result = parse(html = Fixtures.text(YorckFixtures.NOT_FOUND), dates = listOf(TODAY)).single()

        assertTrue(assertIs<SourceResult.Unreachable>(result).reason.contains("no film list"))
    }

    @Test
    fun `broken JSON in __NEXT_DATA__ is unreachable`() {
        val html = """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":</script>"""

        assertIs<SourceResult.Unreachable>(parse(html = html, dates = listOf(TODAY)).single())
    }

    @Test
    fun `titles are HTML-unescaped and trimmed, and specials without an assigned film use their own title`() {
        val html = syntheticProgram(
            films = """[{"sys":{"id":"HO1"},"fields":{"title":"  Batman &amp; Robin ","vistaId":"HO1","slug":"batman-and-robin",""" +
                """"mainLabel":"Action","sessions":[${sessionJson("1003-1", "2026-11-29T20:00:00+01:00", "DF")}]}}]""",
            specials = """[{"sys":{"id":"0003"},"fields":{"title":"Creepy Crypt ","slug":"creepy-crypt",""" +
                """"sessions":[${sessionJson("1004-2", "2026-11-29T22:45:00+01:00", "OV", "Creepy C")}]}}]""",
        )

        val tomorrow = parse(html = html, dates = listOf(TOMORROW)).single().fetched()

        assertEquals("Batman & Robin", tomorrow.current("rollberg").single().filmTitle)
        assertEquals("Creepy Crypt", tomorrow.current("yorck").single().filmTitle)
    }

    @Test
    fun `odd entries are skipped with a warning instead of failing the page`() {
        val html = syntheticProgram(
            films = """[{"sys":{"id":"broken"}},""" +
                """{"sys":{"id":"HO1"},"fields":{"title":"Fine","vistaId":"HO1","slug":"fine","mainLabel":["Drama","Komödie"],""" +
                """"sessions":[${sessionJson("1003-1", "2026-11-29T20:00:00+01:00", "OmU", "Popcorn")}, """ +
                """${sessionJson("1003-2", "morgen um acht", "DF")}, """ +
                """${sessionJson("1099-3", "2026-11-29T21:00:00+01:00", "DF")}, """ +
                """${sessionJson("1004-4", "2026-11-29T21:00:00+01:00", "DF")}]}}]""",
        )

        val tomorrow = parse(html = html, dates = listOf(TOMORROW)).single().fetched()

        val fine = tomorrow.current("rollberg").single()
        assertEquals(setOf("Drama", "Komödie"), fine.genres) // mainLabel given as a list
        assertEquals(Version.OmU, fine.version)
        val warnings = tomorrow.warnings.joinToString("\n")
        assertTrue("malformed film" in warnings, warnings)
        assertTrue("1003-2" in warnings, warnings)
        assertTrue("'Popcorn'" in warnings, warnings)
        assertTrue("unknown Yorck cinema ID 1099" in warnings, warnings)
        // Cinemas that just weren't requested are ignored silently.
        val onlyRollberg = YorckParser.parse(html, listOf(TOMORROW), yorckCinemas.filter { it.id.value == "rollberg" },
            FixtureTime.NOW, knownCinemaIds = yorckCinemaIds).single().fetched()
        assertTrue(onlyRollberg.warnings.none { "1004" in it }, onlyRollberg.warnings.toString())
    }

    @Test
    fun `a cinema without a single session in the snapshot is stale, not empty`() {
        val html = syntheticProgram(
            films = """[{"sys":{"id":"HO1"},"fields":{"title":"Film","vistaId":"HO1","slug":"film","mainLabel":"Drama",""" +
                """"sessions":[${sessionJson("1003-1", "2026-11-29T20:00:00+01:00", "DF")}]}}]""",
        )

        val tomorrow = parse(html = html, dates = listOf(TOMORROW)).single().fetched()

        assertEquals(1, tomorrow.current("rollberg").size)
        assertIs<CinemaOutcome.Stale>(tomorrow.outcome("kant-kino"))
    }
}
