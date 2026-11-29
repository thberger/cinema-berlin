package berlin.cinema.service

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.service.SourceStatus.State
import berlin.cinema.testsupport.FixtureTime
import berlin.cinema.testsupport.fetched
import berlin.cinema.testsupport.testCatalog
import berlin.cinema.testsupport.unreachable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class SnapshotTest {

    private val today = FixtureTime.TODAY
    private val tomorrow = FixtureTime.TOMORROW
    private val kant = CinemaId("kant-kino")
    private val delphi = CinemaId("delphi-lux")
    private val yesterday: Instant = FixtureTime.NOW - 1.days

    private fun status(vararg results: berlin.cinema.domain.SourceResult) =
        sourceStatus(SourceId.YORCK, results.toList(), lastSuccessBefore = yesterday)

    @Test
    fun `current and not yet published are both fine`() {
        val status = status(
            fetched(SourceId.YORCK, today, mapOf(kant to CinemaOutcome.Current(emptyList()))),
            fetched(SourceId.YORCK, tomorrow, mapOf(kant to CinemaOutcome.NotYetPublished("Thursday"))),
        )

        assertEquals(State.CURRENT, status.state)
        assertEquals(FixtureTime.NOW, status.lastSuccessAt)
        assertEquals(OutcomeCounts(current = 1, notYetPublished = 1), status.outcomes)
        assertEquals(emptyList(), status.problems)
    }

    @Test
    fun `some stale cinemas make it partial, with one line per problem and its dates`() {
        val status = status(
            fetched(SourceId.YORCK, today, mapOf(kant to CinemaOutcome.Current(emptyList()), delphi to CinemaOutcome.Stale("no sessions"))),
            fetched(SourceId.YORCK, tomorrow, mapOf(kant to CinemaOutcome.Current(emptyList()), delphi to CinemaOutcome.Stale("no sessions"))),
        )

        assertEquals(State.PARTIAL, status.state)
        assertEquals(FixtureTime.NOW, status.lastSuccessAt)
        assertEquals(listOf("2026-11-28, 2026-11-29: delphi-lux stale: no sessions"), status.problems)
    }

    @Test
    fun `nothing usable is stale, and the last success stays the earlier one`() {
        val status = status(
            fetched(SourceId.YORCK, today, mapOf(kant to CinemaOutcome.Stale("old"))),
            fetched(SourceId.YORCK, tomorrow, mapOf(kant to CinemaOutcome.Unreachable("HTTP 500"))),
        )

        assertEquals(State.STALE, status.state)
        assertEquals(yesterday, status.lastSuccessAt)
    }

    @Test
    fun `a source down on every date is unreachable`() {
        val status = status(unreachable(SourceId.YORCK, today), unreachable(SourceId.YORCK, tomorrow))

        assertEquals(State.UNREACHABLE, status.state)
        assertEquals(OutcomeCounts(unreachableDates = 2), status.outcomes)
        assertEquals(listOf("2026-11-28, 2026-11-29: unreachable: HTTP 503"), status.problems)
        assertEquals(yesterday, status.lastSuccessAt)
    }

    @Test
    fun `a snapshot has the merged program per date and a status per source`() {
        val results = listOf(today, tomorrow).flatMap { date ->
            listOf(
                fetched(SourceId.YORCK, date, mapOf(kant to CinemaOutcome.Current(emptyList()))),
                unreachable(SourceId.BERLIN_DE, date),
            )
        }

        val snapshot = buildSnapshot(RefreshTrigger.STARTUP, FixtureTime.NOW, FixtureTime.NOW, listOf(today, tomorrow), testCatalog.cinemas, results, previous = null)

        assertEquals(setOf(today, tomorrow), snapshot.days.keys)
        assertEquals(SourceId.YORCK, snapshot.days.getValue(tomorrow).coverage.getValue(kant).usedSource)
        assertEquals(mapOf(SourceId.YORCK to State.CURRENT, SourceId.BERLIN_DE to State.UNREACHABLE), snapshot.sources.mapValues { it.value.state })
        assertEquals(null, snapshot.sources.getValue(SourceId.BERLIN_DE).lastSuccessAt)
    }
}
