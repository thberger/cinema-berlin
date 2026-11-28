package berlin.cinema.sources.uci

import berlin.cinema.sources.uci.UciTestData.site82
import berlin.cinema.sources.uci.UciTestData.syntheticFilm
import berlin.cinema.sources.uci.UciTestData.syntheticPage
import berlin.cinema.sources.uci.UciTestData.syntheticPerformance
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class UciProgramParserTest {

    private fun film(title: String): UciFilm = site82.performances.map { it.film }.first { it.title == title }

    @Test
    fun `the site 82 fixture is read completely`() {
        assertEquals("82", site82.siteId)
        assertEquals(LocalDate(2026, 11, 28), site82.renderedOn)
        assertEquals(72, site82.performances.map { it.film }.distinct().size)
        assertEquals(453, site82.performances.size)
        assertEquals(emptyList(), site82.warnings)
    }

    @Test
    fun `titles are HTML-unescaped and trimmed`() {
        val titles = site82.performances.map { it.film.title }.toSet()

        assertTrue("Andrew Lloyd Webber's Starlight Express" in titles)
        assertTrue("Tabaluga & Leo - Der Weihnachtsfilm" in titles)
        assertTrue("BTS WORLD TOUR 'ARIRANG' IN JAKARTA: LIVE VIEWING" in titles)
        assertTrue(titles.none { it != it.trim() || "&#" in it || "&amp;" in it })
    }

    @Test
    fun `the film ID comes from the title link, not from the container`() {
        // <div data-schedule-filter-item="536126"> … <a href="/film/die-tribute-von-panem-…/413041/…">
        assertEquals("413041", film("Die Tribute von Panem - Sunrise on the Reaping").id)
        assertTrue(site82.performances.none { it.film.id == "536126" })
        assertTrue(site82.performances.all { it.film.id?.all(Char::isDigit) == true })
    }

    @Test
    fun `genres are split and trimmed, whatever else the info list holds`() {
        // "2. Spielwoche | 159min | Action,      Science-Fiction"
        assertEquals(setOf("Action", "Science-Fiction"), film("Die Tribute von Panem - Sunrise on the Reaping").genres)
        // Genres only, no play week and no runtime.
        assertEquals(setOf("Drama", "Komödie"), film("Lieblingsmenschen").genres)
        // "Neu" label and genre, no runtime.
        assertEquals(setOf("Action"), film("Avengers: Doomsday").genres)
        // Only the "Neu" label.
        assertEquals(emptySet(), film("Cosmic Samson").genres)
        // The order is kept, so the primary genre comes first.
        assertEquals(listOf("Horrorfilm", "Thriller", "Science-Fiction"), film("Resident Evil").genres.toList())
    }

    @Test
    fun `a performance carries its start, markers, perf_id and auditorium`() {
        val performance = site82.performances.first { it.perfId == "1F602000023ZIQERCX" }

        assertEquals("Die Tribute von Panem - Sunrise on the Reaping", performance.film.title)
        assertEquals(LocalDateTime(2026, 11, 29, 16, 45), performance.start)
        assertEquals("screenx|ov|2d|465", performance.markers.raw)
        assertEquals("Kino 04 ScreenX", performance.auditorium)
        assertTrue(site82.performances.all { it.perfId?.length == 18 })
    }

    @Test
    fun `after-midnight shows keep their calendar date`() {
        val midnightPremieres = site82.performances.filter { it.start.hour == 0 && it.start.minute == 1 }

        assertEquals(5, midnightPremieres.size)
        assertTrue(midnightPremieres.all { it.start.date == LocalDate(2026, 12, 16) && it.film.title == "Avengers: Doomsday" })
    }

    @Test
    fun `the site 43 fixture has its own counts and a Turkish OmU code`() {
        val site43 = assertIs<UciPage.Program>(UciProgramParser.parse(UciTestData.site43Html))

        assertEquals("43", site43.siteId)
        assertEquals(4, site43.performances.count { it.start.date == LocalDate(2026, 11, 28) })
        assertEquals(24, site43.performances.count { it.start.date == LocalDate(2026, 11, 29) })
        assertTrue(site43.performances.any { it.markers.raw == "omu|2d|438" })
    }

    @Test
    fun `the Cloudflare challenge page is recognised`() {
        assertEquals(UciPage.BotChallenge, UciProgramParser.parse(UciTestData.challengeHtml))
    }

    @Test
    fun `duplicate performances are dropped by perf_id`() {
        val show = syntheticPerformance("AAA", "20261129", "20:00")
        val html = syntheticPage(listOf(syntheticFilm("Film", "1", listOf(show, show, syntheticPerformance("BBB", "20261129", "22:00")))))

        val page = assertIs<UciPage.Program>(UciProgramParser.parse(html))

        assertEquals(listOf("AAA", "BBB"), page.performances.map { it.perfId })
    }

    @Test
    fun `broken performances and unknown tokens are skipped or tolerated, with warnings`() {
        val html = syntheticPage(
            listOf(
                syntheticFilm(
                    "Film", "1",
                    listOf(
                        syntheticPerformance("AAA", "2026-11-29", "20:00"),
                        syntheticPerformance("BBB", "20261129", "8 Uhr"),
                        syntheticPerformance("CCC", "20261129", "21:00", version = "ov|2d|dolby"),
                    ),
                ),
                syntheticFilm("", "2", listOf(syntheticPerformance("DDD", "20261129", "20:00"))),
            ),
        )

        val page = assertIs<UciPage.Program>(UciProgramParser.parse(html))

        assertEquals(listOf("CCC"), page.performances.map { it.perfId })
        assertEquals(3, page.warnings.size, page.warnings.joinToString())
        assertTrue(page.warnings.any { "2 performances of 'Film'" in it })
        assertTrue(page.warnings.any { "without a title" in it })
        assertTrue(page.warnings.any { "dolby" in it })
    }

    @Test
    fun `a page without the markers is read with nulls, for the coverage rules to reject`() {
        val page = assertIs<UciPage.Program>(UciProgramParser.parse("<html><head><title>Wartung</title></head></html>"))

        assertEquals(null, page.siteId)
        assertEquals(null, page.renderedOn)
        assertEquals(emptyList(), page.performances)
    }
}
