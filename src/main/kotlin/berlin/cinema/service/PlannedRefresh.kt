package berlin.cinema.service

import berlin.cinema.domain.BerlinZone
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The first planned time strictly after [after], with [times] read as wall-clock times in [zone].
 * The zone rules handle daylight saving time, so "14:00" stays 14:00 local time all year.
 */
fun nextPlannedRun(after: Instant, times: List<LocalTime>, zone: TimeZone = BerlinZone): Instant =
    runsAround(after, times, zone).first { it > after }

/** The latest planned time up to and including [now]. */
fun lastPlannedRun(now: Instant, times: List<LocalTime>, zone: TimeZone = BerlinZone): Instant =
    runsAround(now, times, zone).last { it <= now }

/** Every planned time of yesterday, today and tomorrow, in order: one of them is always before and one after. */
private fun runsAround(moment: Instant, times: List<LocalTime>, zone: TimeZone): List<Instant> {
    val today = moment.toLocalDateTime(zone).date
    return (-1..1).flatMap { offset -> times.map { today.plus(offset, DateTimeUnit.DAY).atTime(it).toInstant(zone) } }.sorted()
}

/**
 * Refreshes at every one of [times], day after day, until this scope is cancelled (on server shutdown).
 *
 * A plain coroutine loop: `delay` suspends without holding a thread, and a refresh never throws
 * (see [RefreshService.refresh]), so one bad run can't end the loop. Each next run is computed from
 * the previous *planned* time, so a clock that wakes up a moment early doesn't run twice.
 *
 * An extension on [CoroutineScope], like the built-in `launch`: the caller decides the lifetime.
 */
fun CoroutineScope.launchPlannedRefreshes(service: RefreshService, times: List<LocalTime>, clock: Clock): Job =
    launch(CoroutineName("planned-refresh")) {
        var planned = nextPlannedRun(clock.now(), times)
        while (isActive) {
            delay(planned - clock.now())
            service.refresh(RefreshTrigger.SCHEDULE)
            planned = nextPlannedRun(maxOf(planned, clock.now()), times)
        }
    }
