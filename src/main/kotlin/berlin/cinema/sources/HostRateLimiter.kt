package berlin.cinema.sources

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Spaces out the requests to each host: two requests to the same host start at least
 * [intervalFor] apart. Requests to different hosts don't wait for each other.
 *
 * Each host gets its own [Mutex], and a caller holds it while it waits. So callers for one host
 * queue up in order (a coroutine `Mutex` is fair), and a waiting caller suspends instead of
 * blocking a thread.
 *
 * @param timeSource monotonic time, so a wall-clock jump can't shorten a pause. Tests pass the
 *   virtual time of `kotlinx-coroutines-test`, in which `delay` takes no real time.
 */
internal class HostRateLimiter(
    private val intervalFor: (host: String) -> Duration,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
) {
    private class Slot {
        val mutex = Mutex()

        /** Only read and written while [mutex] is held, which also makes the writes visible across threads. */
        var lastStart: ComparableTimeMark? = null
    }

    private val slots = ConcurrentHashMap<String, Slot>()

    /** Suspends until a request to [host] may start, and records that it starts now. */
    suspend fun awaitTurn(host: String) {
        val key = host.lowercase()
        val slot = slots.computeIfAbsent(key) { Slot() }
        slot.mutex.withLock {
            val wait = slot.lastStart?.let { intervalFor(key) - it.elapsedNow() } ?: Duration.ZERO
            if (wait.isPositive()) delay(wait)
            slot.lastStart = timeSource.markNow()
        }
    }
}
