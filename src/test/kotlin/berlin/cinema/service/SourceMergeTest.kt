package berlin.cinema.service

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.domain.Version
import berlin.cinema.service.SourceProblem.Kind
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.testCatalog
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourceMergeTest {

    // ---------------------------------------------------------------- keeping earlier data

    private val fskId = CinemaId("fsk")
    private val afternoonAt = kotlin.time.Instant.parse("2026-11-28T13:00:00Z")
    private val film = berlin.cinema.testsupport.showtime("fsk", "Sentimental Value", "2026-11-28T21:00")

    private fun dayOf(outcome: CinemaOutcome) = mergeSources(
        FixtureTime.TODAY, testCatalog.cinemas,
        listOf(berlin.cinema.testsupport.fetched(SourceId.BERLIN_DE, FixtureTime.TODAY, mapOf(fskId to outcome))),
    )

    @Test
    fun `a cinema keeps its earlier showtimes when no source covers the day any more`() {
        val evening = dayOf(CinemaOutcome.Stale("first day is tomorrow", berlin.cinema.domain.ProblemCause.DAY_DROPPED))

        val day = evening.keepingEarlier(dayOf(CinemaOutcome.Current(listOf(film))), afternoonAt)

        assertEquals(listOf(film), day.showtimes)
        val coverage = day.coverage.getValue(fskId)
        assertEquals(afternoonAt, coverage.keptFrom)
        assertEquals(false, coverage.isMissing)
        assertEquals("first day is tomorrow", coverage.problems.single().reason, "why there is nothing newer")
    }

    @Test
    fun `kept once more, it still says when it was really loaded`() {
        val gap = dayOf(CinemaOutcome.Stale("gone"))
        val keptOnce = gap.keepingEarlier(dayOf(CinemaOutcome.Current(listOf(film))), afternoonAt)

        val keptTwice = gap.keepingEarlier(keptOnce, afternoonAt + kotlin.time.Duration.parse("4h"))

        assertEquals(afternoonAt, keptTwice.coverage.getValue(fskId).keptFrom)
        assertEquals(listOf(film), keptTwice.showtimes)
    }

    @Test
    fun `current data always wins, even if it is empty, and a gap stays a gap without earlier data`() {
        val earlier = dayOf(CinemaOutcome.Current(listOf(film)))

        val cancelled = dayOf(CinemaOutcome.Current(emptyList()))
        assertEquals(cancelled, cancelled.keepingEarlier(earlier, afternoonAt))

        val gap = dayOf(CinemaOutcome.Stale("gone"))
        assertEquals(gap, gap.keepingEarlier(gap, afternoonAt))
    }


    private val date = FixtureTime.TOMORROW
    private val kant = CinemaId("kant-kino")   // Yorck cinema → primary source YORCK
    private val fsk = CinemaId("fsk")          // independent → berlin.de only
    private val cinemas = listOf(kant, fsk).map { checkNotNull(testCatalog[it]) }

    private fun show(cinema: CinemaId, source: SourceId, time: String, title: String = "Film") = Showtime(
        cinemaId = cinema,
        filmTitle = title,
        start = LocalDateTime.parse("${date}T$time"),
        version = Version.OmU,
        is3D = false,
        genres = emptySet(),
        source = source,
        fetchedAt = FixtureTime.NOW,
    )

    private fun fetched(source: SourceId, vararg outcomes: Pair<CinemaId, CinemaOutcome>) =
        SourceResult.Fetched(source, date, FixtureTime.NOW, outcomes.toMap())

    @Test
    fun `the chain source wins over berlin de when it is current`() {
        val yorck = fetched(SourceId.YORCK, kant to CinemaOutcome.Current(listOf(show(kant, SourceId.YORCK, "20:00"))))
        val berlinDe = fetched(
            SourceId.BERLIN_DE,
            kant to CinemaOutcome.Current(listOf(show(kant, SourceId.BERLIN_DE, "20:00"))),
            fsk to CinemaOutcome.Current(listOf(show(fsk, SourceId.BERLIN_DE, "18:00"))),
        )

        val day = mergeSources(date, cinemas, listOf(yorck, berlinDe))

        assertEquals(listOf(SourceId.BERLIN_DE to fsk, SourceId.YORCK to kant), day.showtimes.map { it.source to it.cinemaId })
        assertEquals(SourceId.YORCK, day.coverage.getValue(kant).usedSource)
        assertFalse(day.coverage.getValue(kant).isFallback)
        assertEquals(SourceId.BERLIN_DE, day.coverage.getValue(fsk).usedSource)
    }

    @Test
    fun `a stale chain source falls back to berlin de and says why`() {
        val yorck = fetched(SourceId.YORCK, kant to CinemaOutcome.Stale("snapshot is 3 days old"))
        val berlinDe = fetched(SourceId.BERLIN_DE, kant to CinemaOutcome.Current(listOf(show(kant, SourceId.BERLIN_DE, "21:00"))))

        val coverage = mergeSources(date, cinemas, listOf(yorck, berlinDe)).coverage.getValue(kant)

        assertEquals(SourceId.BERLIN_DE, coverage.usedSource)
        assertTrue(coverage.isFallback)
        assertEquals(listOf(SourceProblem(SourceId.YORCK, Kind.STALE, "snapshot is 3 days old")), coverage.problems)
    }

    @Test
    fun `an empty current chain result still wins - late in the evening that is the truth`() {
        val yorck = fetched(SourceId.YORCK, kant to CinemaOutcome.Current(emptyList()))
        val berlinDe = fetched(SourceId.BERLIN_DE, kant to CinemaOutcome.Current(listOf(show(kant, SourceId.BERLIN_DE, "15:00"))))

        val day = mergeSources(date, cinemas, listOf(yorck, berlinDe))

        assertTrue(day.showtimes.none { it.cinemaId == kant })
        assertEquals(SourceId.YORCK, day.coverage.getValue(kant).usedSource)
    }

    @Test
    fun `without any current source the cinema is reported missing with every reason`() {
        val yorck = SourceResult.Unreachable(SourceId.YORCK, date, FixtureTime.NOW, "HTTP 503")

        val day = mergeSources(date, cinemas, listOf(yorck))
        val coverage = day.coverage.getValue(kant)

        assertTrue(coverage.isMissing)
        assertEquals(listOf(Kind.UNREACHABLE, Kind.NOT_FETCHED), coverage.problems.map { it.kind })
        assertEquals(listOf(Kind.NOT_FETCHED), day.coverage.getValue(fsk).problems.map { it.kind })
        assertTrue(day.showtimes.isEmpty())
    }

    @Test
    fun `not yet published on both sources is kept apart from stale`() {
        val yorck = fetched(SourceId.YORCK, kant to CinemaOutcome.NotYetPublished("program ends 2026-12-02"))
        val berlinDe = fetched(SourceId.BERLIN_DE, kant to CinemaOutcome.NotYetPublished("horizon 02.12.2026"))

        val coverage = mergeSources(date, cinemas, listOf(yorck, berlinDe)).coverage.getValue(kant)

        assertEquals(listOf(Kind.NOT_YET_PUBLISHED, Kind.NOT_YET_PUBLISHED), coverage.problems.map { it.kind })
    }

    @Test
    fun `showtimes are chronological across cinemas and results for other dates are ignored`() {
        val yorck = fetched(SourceId.YORCK, kant to CinemaOutcome.Current(listOf(show(kant, SourceId.YORCK, "22:00"), show(kant, SourceId.YORCK, "14:00"))))
        val berlinDe = fetched(SourceId.BERLIN_DE, fsk to CinemaOutcome.Current(listOf(show(fsk, SourceId.BERLIN_DE, "17:30"))))
        val otherDay = SourceResult.Fetched(SourceId.BERLIN_DE, FixtureTime.TODAY, FixtureTime.NOW, emptyMap())

        val day = mergeSources(date, cinemas, listOf(otherDay, yorck, berlinDe))

        assertEquals(listOf("14:00", "17:30", "22:00"), day.showtimes.map { it.start.time.toString() })
    }
}
