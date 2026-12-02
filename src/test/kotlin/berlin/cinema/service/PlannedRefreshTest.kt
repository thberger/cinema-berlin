package berlin.cinema.service

import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.testCatalog
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class PlannedRefreshTest {

    private val twoPm = listOf(LocalTime(14, 0))

    @Test
    fun `the next run is today at 14 00 Berlin time, or tomorrow once that has passed`() {
        // Berlin is UTC+1 in November.
        assertEquals(Instant.parse("2026-11-28T13:00:00Z"), nextPlannedRun(Instant.parse("2026-11-28T08:00:00Z"), twoPm))
        assertEquals(Instant.parse("2026-11-29T13:00:00Z"), nextPlannedRun(Instant.parse("2026-11-28T13:00:00Z"), twoPm))
        assertEquals(Instant.parse("2026-11-29T13:00:00Z"), nextPlannedRun(FixtureTime.NOW, twoPm))
    }

    @Test
    fun `with several times a day, the next and the last one are the nearest`() {
        val times = listOf(6, 10, 14, 18, 22).map { LocalTime(it, 0) }
        fun at(utc: String) = Instant.parse("2026-11-28T${utc}:00Z") // Berlin is UTC+1

        assertEquals(at("17:00"), nextPlannedRun(at("13:00"), times))
        assertEquals(at("13:00"), lastPlannedRun(at("13:00"), times))
        // At night: the next is 06:00 tomorrow, the last was 22:00.
        assertEquals(Instant.parse("2026-11-29T05:00:00Z"), nextPlannedRun(at("22:30"), times))
        assertEquals(at("21:00"), lastPlannedRun(at("22:30"), times))
        assertEquals(Instant.parse("2026-11-27T21:00:00Z"), lastPlannedRun(at("03:00"), times))
    }

    @Test
    fun `14 00 stays 14 00 across the switch to summer time`() {
        // Summer time starts on 2027-03-28; from then on Berlin is UTC+2.
        assertEquals(Instant.parse("2027-03-28T12:00:00Z"), nextPlannedRun(Instant.parse("2027-03-27T14:00:00Z"), twoPm))
    }

    @Test
    fun `the loop refreshes once a day at 14 00`() = runTest {
        val clock = VirtualClock(testScheduler, FixtureTime.NOW)
        val starts = mutableListOf<Instant>()
        val service = RefreshService(
            fetchAll = { starts += clock.now(); emptyList() },
            catalog = testCatalog,
            clock = clock,
            scope = backgroundScope,
            cooldown = 15.minutes,
        )

        backgroundScope.launchPlannedRefreshes(service, twoPm, clock)
        testScheduler.advanceTimeBy(3.days)

        assertEquals(
            listOf("2026-11-29T13:00:00Z", "2026-11-30T13:00:00Z", "2026-12-01T13:00:00Z").map(Instant::parse),
            starts,
        )
    }
}
