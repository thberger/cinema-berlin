package berlin.cinema.service

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.domain.VersionKind
import berlin.cinema.service.SourceProblem.Kind
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.showtime
import berlin.cinema.testsupport.snapshotOf
import berlin.cinema.testsupport.testCatalog
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Instant

class ShowtimeSearchTest {

    /** Saturday 2026-11-28, 19:00 in Berlin. */
    private val evening = Instant.parse("2026-11-28T18:00:00Z")
    private val today = FixtureTime.TODAY
    private val tomorrow = FixtureTime.TOMORROW
    private val kant = CinemaId("kant-kino")

    private val program = listOf(
        showtime("kant-kino", "Wicked: Teil 2", "2026-11-28T19:05", genres = setOf("Musical")),
        showtime("kant-kino", "Wicked: Teil 2", "2026-11-28T19:30", genres = setOf("Musical")),
        showtime("fsk", "Sentimental Value", "2026-11-28T20:00", Version.OmU, setOf("Drama")),
        showtime("kant-kino", "Bring Her Back", "2026-11-28T20:15", Version.OV, setOf("Horror")),
        showtime("cosima", "Sentimental Value", "2026-11-28T20:30", Version.OmU, setOf("Drama")),
        showtime("yorck", "Sneak Preview", "2026-11-28T20:45", Version.Unknown("Sneak")),
        showtime("fsk", "Bring Her Back", "2026-11-28T21:00", Version.OmU, setOf("Thriller")),
        showtime("kant-kino", "Late Show", "2026-11-29T00:30"),
    )

    private val search = ShowtimeSearch(testCatalog, GenreRules.NONE)

    private fun SearchResult.rows() = showtimes.map { "${it.showtime.start.time} ${it.showtime.filmTitle} @ ${it.cinema.id}" }

    @Test
    fun `the typical question - inside the ring, 15 minutes from now until 22 30, no horror`() {
        val result = search.search(snapshotOf(program), ShowtimeQuery(area = Area.InsideRing, until = LocalTime(22, 30)), evening)

        assertEquals(
            listOf("19:30 Wicked: Teil 2 @ kant-kino", "20:00 Sentimental Value @ fsk", "20:45 Sneak Preview @ yorck"),
            result.rows(),
        )
        assertEquals(listOf(ExcludedTitle("Bring Her Back", GenreReason.SourceGenre("horror", "Horror", setOf(SourceId.YORCK)), showings = 2)), result.excludedTitles)
        assertEquals(listOf(UnclearTitle("Sneak Preview", listOf(GenreReason.NoGenreKnown), showings = 1)), result.unclearTitles)
        assertEquals(listOf(GenreReason.NoGenreKnown), result.showtimes.last().genreDoubts)
        assertEquals(emptyList(), result.gaps)
        assertEquals(emptyList(), result.missingDates)
    }

    @Test
    fun `districts, versions and the film search narrow the result`() {
        val snapshot = snapshotOf(program)
        val kreuzbergOmU = ShowtimeQuery(area = Area.districts(listOf("Kreuzberg"), testCatalog), versions = setOf(VersionKind.OMU, VersionKind.OV))

        assertEquals(listOf("20:00 Sentimental Value @ fsk"), search.search(snapshot, kreuzbergOmU, evening).rows())

        val typo = ShowtimeQuery(film = "sentimantal valu")
        assertEquals(
            listOf("20:00 Sentimental Value @ fsk", "20:30 Sentimental Value @ cosima"),
            search.search(snapshot, typo, evening).rows(),
        )
    }

    @Test
    fun `without excluded genres every film is in, with the genres of all sources`() {
        val result = search.search(snapshotOf(program), ShowtimeQuery(film = "bring her", excludeGenres = emptySet()), evening)

        assertEquals(listOf("20:15 Bring Her Back @ kant-kino", "21:00 Bring Her Back @ fsk"), result.rows())
        assertEquals(setOf("Horror", "Thriller"), result.showtimes.last().genres)
        assertEquals(emptyList(), result.excludedTitles)
    }

    @Test
    fun `a window past midnight takes the late showings from the next day`() {
        val query = ShowtimeQuery(from = LocalTime(22, 0), until = LocalTime(1, 0), minLead = Duration.ZERO)

        val result = search.search(snapshotOf(program), query, evening)

        assertEquals(listOf("00:30 Late Show @ kant-kino"), result.rows())
        assertEquals(tomorrow, result.showtimes.single().showtime.start.date)
    }

    @Test
    fun `a cinema in the area without current data is a gap, a berlin de fallback is marked`() {
        val staleKant = snapshotOf(program, outcomes = mapOf(Triple(SourceId.YORCK, kant, today) to CinemaOutcome.Stale("old snapshot")))

        val gaps = search.search(staleKant, ShowtimeQuery(area = Area.InsideRing), evening).gaps
        assertEquals(listOf(kant), gaps.map { it.cinema.id })
        assertEquals(listOf(Kind.STALE, Kind.NOT_FETCHED), gaps.single().problems.map { it.kind })
        assertEquals(emptyList(), search.search(staleKant, ShowtimeQuery(area = Area.districts(listOf("Kreuzberg"), testCatalog)), evening).gaps)

        val fromBerlinDe = showtime("kant-kino", "Wicked: Teil 2", "2026-11-28T19:30", source = SourceId.BERLIN_DE)
        val fallback = snapshotOf(
            program,
            outcomes = mapOf(
                Triple(SourceId.YORCK, kant, today) to CinemaOutcome.Stale("old snapshot"),
                Triple(SourceId.BERLIN_DE, kant, today) to CinemaOutcome.Current(listOf(fromBerlinDe)),
            ),
        )
        val found = search.search(fallback, ShowtimeQuery(film = "wicked"), evening).showtimes.single()
        assertTrue(found.isFallback)
        assertEquals(SourceId.BERLIN_DE, found.showtime.source)
    }

    @Test
    fun `days the snapshot doesn't hold are reported, not silently empty`() {
        val snapshot = snapshotOf(program)

        val pastTomorrow = ShowtimeQuery(date = tomorrow, from = LocalTime(23, 0), until = LocalTime(1, 0))
        assertEquals(listOf(LocalDate(2026, 11, 30)), search.search(snapshot, pastTomorrow, evening).missingDates)

        val nextWeek = search.search(snapshot, ShowtimeQuery(date = LocalDate(2026, 12, 5)), evening)
        assertEquals(listOf(LocalDate(2026, 12, 5)), nextWeek.missingDates)
        assertEquals(emptyList(), nextWeek.showtimes)
    }

    @Test
    fun `the result says when its data was fetched`() {
        assertEquals(FixtureTime.NOW, search.search(snapshotOf(program), ShowtimeQuery(), evening).dataAsOf)
    }
}
