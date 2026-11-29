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

class DailyRefreshTest {

    private val twoPm = LocalTime(14, 0)

    @Test
    fun `the next run is today at 14 00 Berlin time, or tomorrow once that has passed`() {
        // Berlin is UTC+1 in November.
        assertEquals(Instant.parse("2026-11-28T13:00:00Z"), nextDailyRun(Instant.parse("2026-11-28T08:00:00Z"), twoPm))
        assertEquals(Instant.parse("2026-11-29T13:00:00Z"), nextDailyRun(Instant.parse("2026-11-28T13:00:00Z"), twoPm))
        assertEquals(Instant.parse("2026-11-29T13:00:00Z"), nextDailyRun(FixtureTime.NOW, twoPm))
    }

    @Test
    fun `14 00 stays 14 00 across the switch to summer time`() {
        // Summer time starts on 2027-03-28; from then on Berlin is UTC+2.
        assertEquals(Instant.parse("2027-03-28T12:00:00Z"), nextDailyRun(Instant.parse("2027-03-27T14:00:00Z"), twoPm))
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

        backgroundScope.launchDailyRefresh(service, twoPm, clock)
        testScheduler.advanceTimeBy(3.days)

        assertEquals(
            listOf("2026-11-29T13:00:00Z", "2026-11-30T13:00:00Z", "2026-12-01T13:00:00Z").map(Instant::parse),
            starts,
        )
    }
}
