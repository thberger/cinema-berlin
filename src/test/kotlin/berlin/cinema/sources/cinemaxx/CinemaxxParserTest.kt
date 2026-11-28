package berlin.cinema.sources.cinemaxx

import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.testsupport.FixtureTime
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CinemaxxParserTest {

    private fun parse(json: String, date: LocalDate, today: LocalDate = FixtureTime.TODAY): DayListing =
        CinemaxxParser.parse(json, date, today, potsdamerPlatz, FixtureTime.NOW)

    private fun covered(json: String, date: LocalDate): DayListing.Covered = assertIs<DayListing.Covered>(parse(json, date))

    private fun DayListing.Covered.session(id: String): Showtime =
        sessions.single { it.sessionId == id }.showtime

    @Test
    fun `tomorrow fixture covers the 29th with 32 films and 84 sessions`() {
        val listing = covered(CinemaxxFixtures.tomorrow, FixtureTime.TOMORROW)

        assertEquals(84, listing.sessions.size)
        assertEquals(32, listing.sessions.mapNotNull { it.showtime.sourceFilmId }.distinct().size)
        assertTrue(listing.sessions.all { it.showtime.start.date == FixtureTime.TOMORROW })
        assertEquals(emptyList(), listing.warnings)
    }

    @Test
    fun `a session is mapped field by field`() {
        val showtime = covered(CinemaxxFixtures.tomorrow, FixtureTime.TOMORROW).session("97924")

        val expected = Showtime(
            cinemaId = potsdamerPlatz.id,
            filmTitle = "Die Tribute von Panem – Sunrise on the Reaping",
            start = LocalDateTime(2026, 11, 29, 12, 30),
            version = Version.DF,
            is3D = false,
            genres = setOf("Adventure", "Action", "Fantasy"),
            source = SourceId.CINEMAXX,
            fetchedAt = FixtureTime.NOW,
            sourceFilmId = "HO00001675",
            bookingUrl = "https://www.cinemaxx.de/buchtickets/zusammenfassung/1107/HO00001675/97924",
            rawVersion = "german",
        )
        assertEquals(expected, showtime)
    }

    @Test
    fun `versions of the tomorrow fixture`() {
        val listing = covered(CinemaxxFixtures.tomorrow, FixtureTime.TOMORROW)
        // sessionId to (version, is3D, rawVersion)
        val cases = mapOf(
            "97924" to Triple(Version.DF, false, "german"),
            "97993" to Triple(Version.OV, false, "english"),
            "98127" to Triple(Version.OV, false, "english,atmos,hdr,größte-leinwand,epic"),
            "98075" to Triple(Version.OmeU, false, "englische-untertitel,telugu"),
            "97876" to Triple(Version.OmU, false, "german,om-u"),
            "97793" to Triple(Version.DF, true, "3d,german"),
            "98104" to Triple(Version.OV, false, "english"),
        )

        cases.forEach { (id, expected) ->
            val showtime = listing.session(id)
            assertEquals(expected, Triple(showtime.version, showtime.is3D, showtime.rawVersion), "session $id")
        }
        val counts = listing.sessions.groupingBy { it.showtime.version }.eachCount()
        assertEquals(mapOf(Version.DF to 58, Version.OV to 13, Version.OmeU to 12, Version.OmU to 1), counts)
        assertEquals(3, listing.sessions.count { it.showtime.is3D })
    }

    @Test
    fun `today late in the evening keeps every listed session, also ones that have started`() {
        val listing = covered(CinemaxxFixtures.todayLateEvening, FixtureTime.TODAY)

        assertEquals(11, listing.sessions.size)
        // FixtureTime.NOW is 22:40, this one started at 22:30: filtering by clock time is not the adapter's job.
        assertEquals(LocalDateTime(2026, 11, 28, 22, 30), listing.session("97797").start)
        assertEquals(setOf("Drama", "Adventure", "Horror", "Action"), listing.session("98055").genres)
    }

    @Test
    fun `an empty result is NotYetPublished for a future date`() {
        assertIs<DayListing.NotYetPublished>(parse(CinemaxxFixtures.notPublished, LocalDate(2026, 12, 3)))
    }

    @Test
    fun `an empty result for today is covered and empty`() {
        val listing = covered(CinemaxxFixtures.notPublished, FixtureTime.TODAY)

        assertEquals(emptyList(), listing.sessions)
    }

    @Test
    fun `showing groups for another date are Stale`() {
        assertIs<DayListing.Stale>(parse(CinemaxxFixtures.tomorrow, LocalDate(2026, 11, 30)))
        // The all-dates response has groups for 40 dates, so it doesn't verifiably cover any single one.
        assertIs<DayListing.Stale>(parse(CinemaxxFixtures.allDates, LocalDate(2026, 12, 15)))
    }

    @Test
    fun `an API error envelope or unreadable JSON fails`() {
        val error = """{"result":null,"responseCode":500,"errorMessage":"Internal error"}"""
        val errorWithData = """{"result":[],"responseCode":0,"errorMessage":"Cinema offline"}"""

        assertIs<DayListing.Failed>(parse(error, FixtureTime.TOMORROW))
        assertIs<DayListing.Failed>(parse(errorWithData, FixtureTime.TOMORROW))
        assertIs<DayListing.Failed>(parse("<html>Just a moment...</html>", FixtureTime.TOMORROW))
        assertIs<DayListing.Failed>(parse("""{"responseCode":0}""", FixtureTime.TOMORROW))
    }

    @Test
    fun `after-midnight sessions take their day from showTimeWithTimeZone, not from their group`() {
        val sessions = CinemaxxParser.decode(CinemaxxFixtures.allDates).sessions(potsdamerPlatz, FixtureTime.NOW).sessions
        // These four sit in the group dated 2026-12-15 (and have isMidnightSession=false).
        val afterMidnight = listOf("86914", "86933", "86893", "98229")
            .map { id -> sessions.single { it.sessionId == id }.showtime }

        assertTrue(afterMidnight.all { it.filmTitle == "Avengers: Doomsday" })
        assertEquals(
            listOf(LocalDateTime(2026, 12, 16, 0, 1), LocalDateTime(2026, 12, 16, 0, 5), LocalDateTime(2026, 12, 16, 0, 10), LocalDateTime(2026, 12, 16, 0, 15)),
            afterMidnight.map { it.start },
        )
        assertEquals(430, sessions.size)
    }

    @Test
    fun `after-midnight sessions of the next day are part of a covered listing`() {
        val listing = covered(CinemaxxFixtures.allDates.onlyGroupsOn(LocalDate(2026, 12, 15)), LocalDate(2026, 12, 15))

        assertEquals(8, listing.sessions.size)
        assertEquals(4, listing.sessions.count { it.showtime.start.date == LocalDate(2026, 12, 16) })
    }

    @Test
    fun `titles are trimmed, unescaped and lose a version suffix`() {
        val cases = mapOf(
            "Die Tribute von Panem – Sunrise on the Reaping " to "Die Tribute von Panem – Sunrise on the Reaping",
            " RBO Kino Saison 2026-27: Carmen" to "RBO Kino Saison 2026-27: Carmen",
            "Unsere gr&ouml;&szlig;te Leinwand &amp; mehr" to "Unsere größte Leinwand & mehr",
            "Dune 1 & 2 (Englisch)" to "Dune 1 & 2",
            "20 Jahre Liebe braucht keine Ferien (Best of Cinema)" to "20 Jahre Liebe braucht keine Ferien (Best of Cinema)",
        )

        cases.forEach { (raw, expected) -> assertEquals(expected, cleanTitle(raw), "title '$raw'") }
    }

    @Test
    fun `titles from the fixtures are clean`() {
        val titles = CinemaxxParser.decode(CinemaxxFixtures.allDates).sessions(potsdamerPlatz, FixtureTime.NOW)
            .sessions.map { it.showtime.filmTitle }.toSet()

        assertTrue(titles.none { it != it.trim() })
        assertTrue("RBO Kino Saison 2026-27: Carmen" in titles)
        assertTrue("Dune 1 & 2" in titles)
    }

    @Test
    fun `sneak previews keep their placeholder titles`() {
        val sessions = CinemaxxParser.decode(CinemaxxFixtures.allDates).sessions(potsdamerPlatz, FixtureTime.NOW).sessions
        val sneak = sessions.single { it.sessionId == "97747" }.showtime
        val sneakOv = sessions.single { it.sessionId == "97890" }.showtime

        assertEquals("Sneak" to Version.DF, sneak.filmTitle to sneak.version)
        assertEquals("Sneak OV" to Version.OV, sneakOv.filmTitle to sneakOv.version)
        assertEquals(emptySet(), sneak.genres)
    }

    @Test
    fun `explicit nulls, unknown keys and unknown versions are tolerated`() {
        val json = """
            {"result":[{"filmId":"HO1","filmTitle":"Test Film ","genres":null,"brandNewField":{"x":1},
              "showingGroups":[{"date":"2026-11-29T00:00:00","sessions":[
                {"sessionId":"1","bookingUrl":null,"showTimeWithTimeZone":"2026-11-29T20:00:00+01:00",
                 "attributes":[{"value":"german","attributeType":"Language"},{"value":"english","attributeType":"Language"}]},
                {"sessionId":"2","showTimeWithTimeZone":"not a time","attributes":null}]}]}],
             "responseCode":0,"errorMessage":null}
        """.trimIndent()

        val listing = covered(json, FixtureTime.TOMORROW)
        val showtime = listing.session("1")

        assertEquals(Version.Unknown("german,english"), showtime.version)
        assertEquals(emptySet(), showtime.genres)
        assertEquals(null, showtime.bookingUrl)
        assertEquals(1, listing.sessions.size, "the session without a readable start is skipped")
        assertEquals(2, listing.warnings.size, "one for the unknown version, one for the skipped session")
    }

    @Test
    fun `a session outside the requested day and the next is dropped with a warning`() {
        val json = """
            {"result":[{"filmId":"HO1","filmTitle":"Test","showingGroups":[{"date":"2026-11-29T00:00:00","sessions":[
              {"sessionId":"1","showTimeWithTimeZone":"2026-11-29T20:00:00+01:00","attributes":[{"value":"german","attributeType":"Language"}]},
              {"sessionId":"2","showTimeWithTimeZone":"2026-12-02T20:00:00+01:00","attributes":[{"value":"german","attributeType":"Language"}]}]}]}],
             "responseCode":0,"errorMessage":null}
        """.trimIndent()

        val listing = covered(json, FixtureTime.TOMORROW)

        assertEquals(listOf("1"), listing.sessions.map { it.sessionId })
        assertEquals(1, listing.warnings.size)
    }
}
