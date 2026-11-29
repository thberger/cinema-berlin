package berlin.cinema.service

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.fetched
import berlin.cinema.testsupport.testCatalog
import berlin.cinema.testsupport.unreachable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A wall clock that moves with the test's virtual time, starting at [origin]. */
class VirtualClock(private val scheduler: TestCoroutineScheduler, private val origin: Instant) : Clock {
    override fun now(): Instant = origin + scheduler.currentTime.milliseconds
}

class RefreshServiceTest {

    private val kant = CinemaId("kant-kino")

    /** What `fetchAll` was asked for, call by call. */
    private val fetches = mutableListOf<List<LocalDate>>()

    /** The answer of the next fetch: a Yorck result per date, or an exception. Each fetch takes a minute. */
    private var nextAnswer: (List<LocalDate>) -> List<SourceResult> = { dates ->
        dates.map { fetched(SourceId.YORCK, it, mapOf(kant to CinemaOutcome.Current(emptyList()))) }
    }

    private fun TestScope.service(start: Instant = FixtureTime.NOW) = RefreshService(
        fetchAll = { dates ->
            fetches += dates
            delay(1.minutes)
            nextAnswer(dates)
        },
        catalog = testCatalog,
        clock = VirtualClock(testScheduler, start),
        scope = backgroundScope,
    )

    /**
     * `advanceUntilIdle()` would not do here: it ignores `backgroundScope` by design, so that endless
     * background loops can't hang a test. Moving virtual time past the one-minute fetch does it.
     */
    private fun TestScope.finishBackgroundRefresh() = testScheduler.advanceTimeBy(2.minutes)

    @Test
    fun `a refresh fetches today and tomorrow in Berlin and publishes the snapshot`() = runTest {
        // 23:30 UTC on the 28th is already the 29th in Berlin.
        val service = service(start = Instant.parse("2026-11-28T23:30:00Z"))

        val snapshot = assertNotNull(service.refresh(RefreshTrigger.STARTUP))

        assertEquals(listOf(listOf(LocalDate(2026, 11, 29), LocalDate(2026, 11, 30))), fetches)
        assertSame(snapshot, service.snapshot.value)
        assertEquals(RefreshTrigger.STARTUP, snapshot.trigger)
        assertEquals(1.minutes, snapshot.finishedAt - snapshot.startedAt)
    }

    @Test
    fun `an on-demand request refreshes in the background, then the cooldown applies`() = runTest {
        val service = service()

        assertEquals(RefreshRequest.Started, service.requestRefresh())
        finishBackgroundRefresh()
        assertNotNull(service.snapshot.value)

        val cooling = assertIs<RefreshRequest.CoolingDown>(service.requestRefresh())
        assertEquals(FixtureTime.NOW + 15.minutes, cooling.allowedAt)

        testScheduler.advanceTimeBy(14.minutes)
        assertEquals(RefreshRequest.Started, service.requestRefresh())
        runCurrent() // let the launched refresh take its first step
        assertEquals(2, fetches.size)
    }

    @Test
    fun `while a refresh runs, requests and scheduled runs step aside`() = runTest {
        val service = service()

        assertEquals(RefreshRequest.Started, service.requestRefresh())
        runCurrent() // the background refresh starts and waits inside fetchAll

        assertEquals(RefreshRequest.AlreadyRunning, service.requestRefresh())
        assertNull(service.refresh(RefreshTrigger.SCHEDULE))
        finishBackgroundRefresh()
        assertEquals(1, fetches.size)
    }

    @Test
    fun `a failing refresh keeps the previous snapshot`() = runTest {
        val service = service()
        val first = assertNotNull(service.refresh(RefreshTrigger.STARTUP))

        nextAnswer = { error("bug in a parser") }
        assertNull(service.refresh(RefreshTrigger.SCHEDULE))

        assertSame(first, service.snapshot.value)
    }

    @Test
    fun `without any snapshot there is no cooldown, an empty cache always counts as on demand`() = runTest {
        nextAnswer = { error("bug in a parser") }
        val service = service()
        service.refresh(RefreshTrigger.STARTUP)

        assertEquals(RefreshRequest.Started, service.requestRefresh())
    }

    @Test
    fun `the last success of a source survives a refresh in which it failed`() = runTest {
        val service = service()
        val first = assertNotNull(service.refresh(RefreshTrigger.STARTUP))

        testScheduler.advanceTimeBy(1.seconds)
        nextAnswer = { dates -> dates.map { unreachable(SourceId.YORCK, it) } }
        val second = assertNotNull(service.refresh(RefreshTrigger.SCHEDULE))

        val yorck = second.sources.getValue(SourceId.YORCK)
        assertEquals(SourceStatus.State.UNREACHABLE, yorck.state)
        assertEquals(first.sources.getValue(SourceId.YORCK).fetchedAt, yorck.lastSuccessAt)
    }
}
