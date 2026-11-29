package berlin.cinema.sources.uci

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.sources.uci.UciTestData.request82
import berlin.cinema.sources.uci.UciTestData.site82
import berlin.cinema.testsupport.FixtureTime
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

class UciCoverageTest {

    private fun current(date: LocalDate, request: UciRequest = request82): CinemaOutcome.Current =
        assertIs<CinemaOutcome.Current>(site82.outcomeOn(date, request))

    @Test
    fun `today holds the 8 remaining performances, including one that has started`() {
        val today = current(FixtureTime.TODAY).showtimes

        assertEquals(8, today.size)
        assertTrue(today.all { it.start.date == FixtureTime.TODAY })
        // 22:30 has begun at 22:40, but filtering by clock time is the query layer's job.
        val digger = today.single { it.start == LocalDateTime(2026, 11, 28, 22, 30) }
        assertEquals("Digger", digger.filmTitle)
        assertEquals(Version.OmU, digger.version)
    }

    @Test
    fun `tomorrow is complete with 56 performances`() {
        val tomorrow = current(FixtureTime.TOMORROW).showtimes

        assertEquals(56, tomorrow.size)
        assertTrue(tomorrow.all { it.start.date == FixtureTime.TOMORROW })
        assertEquals(56, tomorrow.map { it.bookingUrl }.distinct().size)
    }

    @Test
    fun `a showtime is fully mapped`() {
        val panem = current(FixtureTime.TOMORROW).showtimes.single { it.bookingUrl?.contains("1F602000023ZIQERCX") == true }

        assertEquals(CinemaId("uci-luxe-mercedes-platz"), panem.cinemaId)
        assertEquals("Die Tribute von Panem - Sunrise on the Reaping", panem.filmTitle)
        assertEquals(LocalDateTime(2026, 11, 29, 16, 45), panem.start)
        assertEquals(Version.OV, panem.version)
        assertEquals(false, panem.is3D)
        assertEquals(setOf("Action", "Science-Fiction"), panem.genres)
        assertEquals(SourceId.UCI, panem.source)
        assertEquals(FixtureTime.NOW, panem.fetchedAt)
        assertEquals("413041", panem.sourceFilmId)
        assertEquals("https://buchung.uci-kinowelt.de/?perf_id=1F602000023ZIQERCX&site_id=82", panem.bookingUrl)
        assertEquals("screenx|ov|2d|465", panem.rawVersion)
    }

    @Test
    fun `versions on the fixture follow the language token`() {
        val tomorrow = current(FixtureTime.TOMORROW).showtimes
        // The premiere lies after the published week, so its showtimes are read straight from the page.
        val avengersPremiere = site82.performances.map { it.toShowtime(request82) }.filter { it.filmTitle == "Avengers: Doomsday" }

        assertEquals(Version.OV, tomorrow.single { it.filmTitle == "Die Odyssee" }.version)
        assertEquals(Version.OmU, tomorrow.single { it.filmTitle == "You Can See Everything" }.version)
        assertEquals(Version.OmeU, tomorrow.single { it.filmTitle.startsWith("OM Chapter 1") }.version)
        assertEquals(Version.OV, tomorrow.single { it.filmTitle == "Andrew Lloyd Webber's Starlight Express" }.version)
        assertEquals(Version.Unknown("2d|619"), tomorrow.single { it.filmTitle == "Ramayana: Rise Of A Legend" }.version)

        val threeD = avengersPremiere.filter { it.rawVersion == "3d|465" }
        assertTrue(threeD.isNotEmpty())
        assertTrue(threeD.all { it.version == Version.DF && it.is3D })
        val screenXov = avengersPremiere.filter { it.rawVersion == "screenx|ov|2d|706|465" }
        assertTrue(screenXov.isNotEmpty())
        assertTrue(screenXov.all { it.version == Version.OV && !it.is3D })
    }

    @Test
    fun `Thursday 2026-12-03 is not yet published`() {
        assertIs<CinemaOutcome.NotYetPublished>(site82.outcomeOn(LocalDate(2026, 12, 3), request82))
    }

    @Test
    fun `the published week runs to Wednesday 2026-12-02`() {
        assertEquals(42, current(LocalDate(2026, 12, 2)).showtimes.size)
    }

    @Test
    fun `presale days after the published week are not yet published, even with many sessions`() {
        // Fri 04.12.: two Dune re-runs. Wed 16.12.: 20 sessions, but only of Avengers' and Dune 3's premieres.
        listOf(LocalDate(2026, 12, 4) to "2 films", LocalDate(2026, 12, 16) to "2 films").forEach { (date, films) ->
            val reason = assertIs<CinemaOutcome.NotYetPublished>(site82.outcomeOn(date, request82)).reason
            assertTrue("$films on $date" in reason, reason)
        }
    }

    @Test
    fun `an empty today is still current`() {
        val tomorrowsFilms = (1..4).map { n ->
            UciTestData.syntheticFilm("Film $n", "$n", listOf(UciTestData.syntheticPerformance("AAA$n", "20261129", "20:00")))
        }
        val page = assertIs<UciPage.Program>(UciProgramParser.parse(UciTestData.syntheticPage(tomorrowsFilms)))

        assertEquals(CinemaOutcome.Current(emptyList()), page.outcomeOn(FixtureTime.TODAY, request82))
        assertEquals(4, assertIs<CinemaOutcome.Current>(page.outcomeOn(FixtureTime.TOMORROW, request82)).showtimes.size)
    }

    @Test
    fun `a past date is stale`() {
        assertIs<CinemaOutcome.Stale>(site82.outcomeOn(LocalDate(2026, 11, 27), request82))
    }

    @Test
    fun `a page about another cinema is stale for every date`() {
        val site43 = assertIs<UciPage.Program>(UciProgramParser.parse(UciTestData.site43Html))

        listOf(FixtureTime.TODAY, FixtureTime.TOMORROW).forEach { date ->
            val outcome = assertIs<CinemaOutcome.Stale>(site43.outcomeOn(date, request82))
            assertTrue("site 43" in outcome.reason, outcome.reason)
        }
    }

    @Test
    fun `a page that was not rendered today is stale, even for dates it lists`() {
        // The next morning, a cached copy of the 28.11 page would still list 29.11 and 30.11.
        val nextMorning = request82.copy(fetchedAt = Instant.parse("2026-11-29T09:00:00Z"))

        listOf(FixtureTime.TOMORROW, LocalDate(2026, 11, 30)).forEach { date ->
            val outcome = assertIs<CinemaOutcome.Stale>(site82.outcomeOn(date, nextMorning))
            assertTrue("not rendered today" in outcome.reason, outcome.reason)
        }
    }

    @Test
    fun `just after midnight the CDN's copy from the evening before is still current`() {
        // 00:10 in Berlin on the 29th; the cached page was rendered on the 28th and lists all of the 29th.
        val justAfterMidnight = request82.copy(fetchedAt = Instant.parse("2026-11-28T23:10:00Z"))

        assertEquals(56, assertIs<CinemaOutcome.Current>(site82.outcomeOn(FixtureTime.TOMORROW, justAfterMidnight)).showtimes.size)
        assertIs<CinemaOutcome.Current>(site82.outcomeOn(LocalDate(2026, 11, 30), justAfterMidnight))
    }

    @Test
    fun `half an hour after midnight yesterday's page is stale`() {
        val laterThatNight = request82.copy(fetchedAt = Instant.parse("2026-11-28T23:31:00Z"))

        assertIs<CinemaOutcome.Stale>(site82.outcomeOn(FixtureTime.TOMORROW, laterThatNight))
    }

    @Test
    fun `today is the Berlin date of the fetch, not the UTC date`() {
        // 23:30 UTC on the 28th is already 00:30 on the 29th in Berlin.
        assertEquals(LocalDate(2026, 11, 29), request82.copy(fetchedAt = Instant.parse("2026-11-28T23:30:00Z")).today)
    }
}
