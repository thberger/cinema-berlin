package berlin.cinema.service

import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.SourceResult
import berlin.cinema.domain.toBerlinDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** The answer to an on-demand refresh request. */
sealed interface RefreshRequest {
    /** A refresh has started in the background. */
    data object Started : RefreshRequest

    /** A refresh is running already; its result will be the new snapshot. */
    data object AlreadyRunning : RefreshRequest

    /** The last refresh is too recent; the next one may start at [allowedAt]. */
    data class CoolingDown(val allowedAt: Instant) : RefreshRequest
}

/**
 * Owns the current [Snapshot] and decides when a refresh may run (docs/sources.md §9.1): at startup,
 * at fixed times of the day ([launchPlannedRefreshes]) and on demand ([requestRefresh]). At most one refresh
 * runs at a time.
 *
 * The snapshot lives in a [StateFlow]: `snapshot.value` is always the latest one, readable from any
 * thread without locks, and later consumers (the web UI, MCP) can also observe changes.
 *
 * @param fetchAll fetches every source for the given dates, normally [Refresher.fetch]. A function
 *   type instead of the class keeps the tests free of fake adapters where they don't need them.
 * @param scope where on-demand refreshes run; it outlives the request that asked for one.
 * @param cooldown an on-demand request within this time after the last refresh started is ignored,
 *   because the API has no auth and each refresh costs the sources ~40 requests.
 * @param store where the snapshot survives a restart; null keeps it in memory only.
 */
class RefreshService(
    private val fetchAll: suspend (List<LocalDate>) -> List<SourceResult>,
    private val catalog: CinemaCatalog,
    private val clock: Clock,
    private val scope: CoroutineScope,
    private val cooldown: Duration = 15.minutes,
    private val store: SnapshotStore? = null,
) {
    private val log = LoggerFactory.getLogger(RefreshService::class.java)

    private val current = MutableStateFlow<Snapshot?>(null)

    /** The latest snapshot; null until the first refresh has finished. */
    val snapshot: StateFlow<Snapshot?> = current.asStateFlow()

    /** Held for the whole of a refresh. `tryLock` is how a second refresh notices and steps aside. */
    private val running = Mutex()

    /** Written under the lock, read without it by [requestRefresh]; `@Volatile` makes the write visible to every thread. */
    @Volatile
    private var lastStartedAt: Instant? = null

    val isRefreshing: Boolean get() = running.isLocked

    /**
     * Takes over the snapshot saved before a restart, if there is one. Called once, before anything
     * refreshes. Returns true if it is as good as what a service without the restart would have, so no
     * startup refresh is needed: it dates from the last planned run or later, and a source delivered.
     *
     * Not refreshing then spares the sites about 230 requests per restart.
     */
    fun restore(lastPlannedRun: Instant): Boolean {
        val saved = store?.load() ?: return false
        current.value = saved
        lastStartedAt = saved.startedAt
        val isCurrent = saved.startedAt >= lastPlannedRun &&
            saved.sources.values.any { it.state == SourceStatus.State.CURRENT || it.state == SourceStatus.State.PARTIAL }
        log.info("Restored the showtimes fetched at {}: {}", saved.finishedAt, if (isCurrent) "still current" else "outdated, refreshing")
        return isCurrent
    }

    /**
     * Refreshes now and returns the new snapshot, or returns null at once if a refresh is already
     * running (its snapshot is just as fresh). For the startup and the daily run.
     */
    suspend fun refresh(trigger: RefreshTrigger): Snapshot? {
        if (!running.tryLock()) {
            log.info("Refresh ({}) skipped: another refresh is running", trigger)
            return null
        }
        // try/finally, not withLock: the lock is already taken by tryLock above.
        try {
            return runRefresh(trigger)
        } finally {
            running.unlock()
        }
    }

    /**
     * An on-demand refresh, e.g. from `POST /api/refresh`: starts one in the background unless one
     * is running or the last one started less than [cooldown] ago. Without any snapshot yet (the
     * startup refresh failed) there is no cooldown: an empty cache always counts as on demand.
     */
    fun requestRefresh(): RefreshRequest {
        if (running.isLocked) return RefreshRequest.AlreadyRunning
        val last = lastStartedAt
        if (current.value != null && last != null && clock.now() < last + cooldown) {
            return RefreshRequest.CoolingDown(last + cooldown)
        }
        // Another request may have won the race since the check above.
        if (!running.tryLock()) return RefreshRequest.AlreadyRunning
        // A Mutex has no owner by default, so the launched coroutine may unlock what this function locked.
        scope.launch {
            try {
                runRefresh(RefreshTrigger.ON_DEMAND)
            } finally {
                running.unlock()
            }
        }
        return RefreshRequest.Started
    }

    /** Only called while [running] is held. Never throws, except for cancellation. */
    private suspend fun runRefresh(trigger: RefreshTrigger): Snapshot? {
        val startedAt = clock.now()
        lastStartedAt = startedAt
        val today = startedAt.toBerlinDateTime().date
        val dates = listOf(today, today.plus(1, DateTimeUnit.DAY))
        log.info("Refresh ({}) started for {}", trigger, dates.joinToString())
        return try {
            val results = fetchAll(dates)
            val snapshot = buildSnapshot(trigger, startedAt, clock.now(), dates, catalog.cinemas, results, previous = current.value)
            current.value = snapshot
            store?.save(snapshot)
            logSummary(snapshot)
            snapshot
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Adapters never throw, so this is a bug. Keep the old snapshot rather than none.
            log.error("Refresh ({}) failed; keeping the previous snapshot", trigger, e)
            null
        }
    }

    private fun logSummary(snapshot: Snapshot) {
        val seconds = (snapshot.finishedAt - snapshot.startedAt).inWholeSeconds
        val shows = snapshot.days.entries.joinToString { (date, day) -> "$date: ${day.showtimes.size}" }
        log.info("Refresh ({}) finished in {} s, showtimes {}", snapshot.trigger, seconds, shows)
        snapshot.days.values.forEach { day ->
            val missing = day.coverage.values.filter { it.isMissing }.map { it.cinemaId.value }
            val fallback = day.coverage.values.filter { it.isFallback }.map { it.cinemaId.value }
            if (missing.isNotEmpty()) log.warn("{}: no current data for {}", day.date, missing.joinToString())
            val kept = day.coverage.values.filter { it.keptFrom != null }.map { it.cinemaId.value }
            if (kept.isNotEmpty()) log.info("{}: kept from an earlier load: {}", day.date, kept.joinToString())
            if (fallback.isNotEmpty()) log.info("{}: from berlin.de instead of the chain: {}", day.date, fallback.joinToString())
        }
        snapshot.sources.values.forEach { status ->
            val o = status.outcomes
            log.info(
                "{}: {} (current {}, not yet published {}, stale {}, unreachable {}, failed dates {})",
                status.source, status.state, o.current, o.notYetPublished, o.stale, o.unreachable, o.unreachableDates,
            )
            status.problems.forEach { log.warn("{}: {}", status.source, it) }
            status.warnings.take(LOGGED_WARNINGS).forEach { log.info("{} warning: {}", status.source, it) }
            if (status.warnings.size > LOGGED_WARNINGS) log.info("{}: {} more warnings", status.source, status.warnings.size - LOGGED_WARNINGS)
        }
    }

    private companion object {
        const val LOGGED_WARNINGS = 20
    }
}
