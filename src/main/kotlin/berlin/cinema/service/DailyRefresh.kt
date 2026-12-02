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
 * The first moment strictly after [after] at which the wall clock in [zone] shows [at].
 * The zone rules handle daylight saving time, so "14:00" stays 14:00 local time all year.
 */
fun nextDailyRun(after: Instant, at: LocalTime, zone: TimeZone = BerlinZone): Instant {
    val today = after.toLocalDateTime(zone).date
    val todayAt = today.atTime(at).toInstant(zone)
    return if (todayAt > after) todayAt else today.plus(1, DateTimeUnit.DAY).atTime(at).toInstant(zone)
}

/** The latest moment up to and including [now] at which the wall clock in [zone] showed [at]. */
fun lastDailyRun(now: Instant, at: LocalTime, zone: TimeZone = BerlinZone): Instant {
    val today = now.toLocalDateTime(zone).date
    val todayAt = today.atTime(at).toInstant(zone)
    return if (todayAt <= now) todayAt else today.minus(1, DateTimeUnit.DAY).atTime(at).toInstant(zone)
}

/**
 * Refreshes every day at [at] Berlin time, until this scope is cancelled (on server shutdown).
 *
 * A plain coroutine loop: `delay` suspends without holding a thread, and a refresh never throws
 * (see [RefreshService.refresh]), so one bad day can't end the loop. Each next run is computed from
 * the previous *planned* time, so a clock that wakes up a moment early doesn't run twice.
 *
 * An extension on [CoroutineScope], like the built-in `launch`: the caller decides the lifetime.
 */
fun CoroutineScope.launchDailyRefresh(service: RefreshService, at: LocalTime, clock: Clock): Job =
    launch(CoroutineName("daily-refresh")) {
        var planned = nextDailyRun(clock.now(), at)
        while (isActive) {
            delay(planned - clock.now())
            service.refresh(RefreshTrigger.SCHEDULE)
            planned = nextDailyRun(maxOf(planned, clock.now()), at)
        }
    }
