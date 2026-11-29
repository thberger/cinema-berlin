package berlin.cinema.service

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.testsupport.FakeAdapter
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.fakeSources
import berlin.cinema.testsupport.fetched
import berlin.cinema.testsupport.testCatalog
import berlin.cinema.testsupport.unreachable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

class RefresherTest {

    private val dates = listOf(FixtureTime.TODAY, FixtureTime.TOMORROW)
    private val kant = CinemaId("kant-kino")

    private fun cinemasOf(source: SourceId): List<CinemaId> = testCatalog.cinemas.filter { it.primarySource == source }.map { it.id }

    private val allCurrent: (SourceId) -> suspend (List<kotlinx.datetime.LocalDate>, List<Cinema>) -> List<SourceResult> = { source ->
        { dates, cinemas -> dates.map { fetched(source, it, cinemas.associate { c -> c.id to CinemaOutcome.Current(emptyList()) }) } }
    }

    @Test
    fun `every source fetches its own cinemas, all at the same time`() = runTest {
        // Each fake takes 10 s; run one after the other, the whole fetch would take 50 s.
        val slow = { source: SourceId -> FakeAdapter(source) { d, c -> delay(10.seconds); allCurrent(source)(d, c) } }
        val adapters = SourceId.entries.map(slow)
        val sources = fakeSources(*adapters.toTypedArray())

        val results = Refresher(sources, testCatalog).fetch(dates)

        assertEquals(10_000, testScheduler.currentTime)
        adapters.forEach { adapter -> assertEquals(listOf(cinemasOf(adapter.id)), adapter.calls, "calls of ${adapter.id}") }
        assertEquals(SourceId.entries.size * dates.size, results.size)
    }

    @Test
    fun `a chain cinema without current data is also fetched from berlin de, and the results are joined`() = runTest {
        val yorck = FakeAdapter(SourceId.YORCK) { d, cinemas ->
            d.map { date ->
                fetched(SourceId.YORCK, date, cinemas.associate { c ->
                    c.id to if (c.id == kant && date == FixtureTime.TOMORROW) CinemaOutcome.Stale("old snapshot") else CinemaOutcome.Current(emptyList())
                })
            }
        }
        val berlinDe = FakeAdapter(SourceId.BERLIN_DE)

        val results = Refresher(fakeSources(yorck, berlinDe), testCatalog).fetch(dates)

        assertEquals(listOf(cinemasOf(SourceId.BERLIN_DE), listOf(kant)), berlinDe.calls)
        val berlinDeTomorrow = assertIs<SourceResult.Fetched>(results.single { it.source == SourceId.BERLIN_DE && it.date == FixtureTime.TOMORROW })
        assertEquals((cinemasOf(SourceId.BERLIN_DE) + kant).toSet(), berlinDeTomorrow.cinemas.keys)
        // One result per source and date, as mergeSources expects.
        assertEquals(dates.size, results.count { it.source == SourceId.BERLIN_DE })
    }

    @Test
    fun `when a chain is down, all its cinemas that berlin de lists go to berlin de`() = runTest {
        val cineStar = FakeAdapter(SourceId.CINESTAR) { d, _ -> d.map { unreachable(SourceId.CINESTAR, it) } }
        val berlinDe = FakeAdapter(SourceId.BERLIN_DE)

        Refresher(fakeSources(cineStar, berlinDe), testCatalog).fetch(dates)

        val expected = testCatalog.cinemas
            .filter { it.primarySource == SourceId.CINESTAR && it.externalId(SourceId.BERLIN_DE) != null }
            .map { it.id }
        assertEquals(2, expected.size, "Cubix and KulturBrauerei")
        assertEquals(expected, berlinDe.calls[1])
    }

    @Test
    fun `berlin de is not asked twice when it is down itself`() = runTest {
        val cineStar = FakeAdapter(SourceId.CINESTAR) { d, _ -> d.map { unreachable(SourceId.CINESTAR, it) } }
        val berlinDe = FakeAdapter(SourceId.BERLIN_DE) { d, _ -> d.map { unreachable(SourceId.BERLIN_DE, it, "all pages failed") } }

        val results = Refresher(fakeSources(cineStar, berlinDe), testCatalog).fetch(dates)

        assertEquals(1, berlinDe.calls.size)
        assertEquals(dates.size, results.count { it is SourceResult.Unreachable && it.source == SourceId.BERLIN_DE })
    }

    @Test
    fun `joining gives the cinemas of an unreachable part its reason`() {
        val own = testCatalog.cinemas.filter { it.primarySource == SourceId.BERLIN_DE }.take(2)
        val extra = listOf(checkNotNull(testCatalog[kant]))
        val date = FixtureTime.TODAY

        val joined = combine(
            fetched(SourceId.BERLIN_DE, date, own.associate { it.id to CinemaOutcome.Current(emptyList()) }), own,
            unreachable(SourceId.BERLIN_DE, date, "HTTP 502"), extra,
        )

        val cinemas = assertIs<SourceResult.Fetched>(joined).cinemas
        assertEquals(CinemaOutcome.Unreachable("HTTP 502"), cinemas[kant])
        assertEquals(3, cinemas.size)

        val bothDown = combine(unreachable(SourceId.BERLIN_DE, date, "a"), own, unreachable(SourceId.BERLIN_DE, date, "b"), extra)
        assertEquals("a; b", assertIs<SourceResult.Unreachable>(bothDown).reason)
    }
}
