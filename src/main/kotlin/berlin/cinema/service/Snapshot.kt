package berlin.cinema.service

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/** What started a refresh. */
enum class RefreshTrigger { STARTUP, SCHEDULE, ON_DEMAND }

/**
 * Everything one refresh produced. The next refresh replaces it, so a showing a source dropped is gone
 * from the service too. The one exception are cinemas that no source covers any more for a day: they
 * keep what an earlier refresh found (docs/sources.md §9.2, [keepingEarlier]).
 */
data class Snapshot(
    val trigger: RefreshTrigger,
    val startedAt: Instant,
    val finishedAt: Instant,
    /** The merged program per date: today and tomorrow as of [startedAt]. */
    val days: Map<LocalDate, DaySchedule>,
    val sources: Map<SourceId, SourceStatus>,
)

/** How one source did in a refresh. */
data class SourceStatus(
    val source: SourceId,
    val state: State,
    /** When this refresh got the source's answer. */
    val fetchedAt: Instant,
    /**
     * The last refresh in which the source had usable data for at least one cinema. Kept across
     * refreshes, so after a failed fetch it still says when the source last worked.
     */
    val lastSuccessAt: Instant?,
    /** Cinema outcomes, summed over all dates. */
    val outcomes: OutcomeCounts,
    /** Dates and cinemas without usable data, one line per reason. */
    val problems: List<String>,
    /** Non-fatal oddities the adapter noticed (unknown version tokens, skipped entries). */
    val warnings: List<String>,
) {
    /**
     * - [CURRENT]: every cinema on every date is current or honestly not yet published.
     * - [PARTIAL]: usable data, but some cinemas or dates are stale or unreachable.
     * - [STALE]: the source answered, but nothing it said verifiably covers the dates.
     * - [UNREACHABLE]: no usable answer at all.
     */
    enum class State { CURRENT, PARTIAL, STALE, UNREACHABLE }
}

/** A date the whole source failed for counts in [unreachableDates], not per cinema: there is no cinema list then. */
data class OutcomeCounts(
    val current: Int = 0,
    val notYetPublished: Int = 0,
    val stale: Int = 0,
    val unreachable: Int = 0,
    val unreachableDates: Int = 0,
) {
    val usable: Int get() = current + notYetPublished
    val unusable: Int get() = stale + unreachable + unreachableDates
}

/**
 * Builds the snapshot of one refresh: the merged program per date ([mergeSources]) and a status
 * per source. A pure function, so the status rules are tested without any I/O or clock.
 *
 * @param previous the snapshot this one replaces; it supplies each source's [SourceStatus.lastSuccessAt]
 *   and fills the gaps of its days ([keepingEarlier]).
 */
fun buildSnapshot(
    trigger: RefreshTrigger,
    startedAt: Instant,
    finishedAt: Instant,
    dates: List<LocalDate>,
    cinemas: List<Cinema>,
    results: List<SourceResult>,
    previous: Snapshot?,
): Snapshot = Snapshot(
    trigger = trigger,
    startedAt = startedAt,
    finishedAt = finishedAt,
    days = dates.associateWith { date ->
        val day = mergeSources(date, cinemas, results)
        previous?.days?.get(date)?.let { day.keepingEarlier(it, loadedAt = previous.finishedAt) } ?: day
    },
    sources = results.groupBy { it.source }.mapValues { (source, ofSource) ->
        sourceStatus(source, ofSource, lastSuccessBefore = previous?.sources?.get(source)?.lastSuccessAt)
    },
)

internal fun sourceStatus(source: SourceId, results: List<SourceResult>, lastSuccessBefore: Instant?): SourceStatus {
    val counts = results.fold(OutcomeCounts()) { counts, result -> counts + result }
    val state = when {
        counts.usable == 0 && counts.stale > 0 -> SourceStatus.State.STALE
        counts.usable == 0 -> SourceStatus.State.UNREACHABLE
        counts.unusable == 0 -> SourceStatus.State.CURRENT
        else -> SourceStatus.State.PARTIAL
    }
    val fetchedAt = results.maxOf { it.fetchedAt }
    val worked = state == SourceStatus.State.CURRENT || state == SourceStatus.State.PARTIAL
    return SourceStatus(
        source = source,
        state = state,
        fetchedAt = fetchedAt,
        lastSuccessAt = if (worked) fetchedAt else lastSuccessBefore,
        outcomes = counts,
        problems = problemLines(results),
        warnings = results.flatMap { (it as? SourceResult.Fetched)?.warnings.orEmpty() }.distinct().take(MAX_WARNINGS),
    )
}

/** Keeps the status small even if a parser change makes every showing warn. */
private const val MAX_WARNINGS = 100

/**
 * An operator overload: `counts + result` reads like arithmetic. `operator fun plus` is what
 * the `+` sign calls, so the fold above stays a one-liner.
 */
private operator fun OutcomeCounts.plus(result: SourceResult): OutcomeCounts = when (result) {
    is SourceResult.Unreachable -> copy(unreachableDates = unreachableDates + 1)
    is SourceResult.Fetched -> result.cinemas.values.fold(this) { counts, outcome ->
        when (outcome) {
            is CinemaOutcome.Current -> counts.copy(current = counts.current + 1)
            is CinemaOutcome.NotYetPublished -> counts.copy(notYetPublished = counts.notYetPublished + 1)
            is CinemaOutcome.Stale -> counts.copy(stale = counts.stale + 1)
            is CinemaOutcome.Unreachable -> counts.copy(unreachable = counts.unreachable + 1)
        }
    }
}

/**
 * One line per distinct problem, with the dates it applies to, e.g.
 * `2026-11-28, 2026-11-29: kino-xyz stale: page has no 'Filme im …' block`.
 * Not-yet-published days are honest answers, not problems.
 */
private fun problemLines(results: List<SourceResult>): List<String> {
    val problems: List<Pair<LocalDate, String>> = results.flatMap { result ->
        when (result) {
            is SourceResult.Unreachable -> listOf(result.date to "unreachable: ${result.reason}")
            is SourceResult.Fetched -> result.cinemas.mapNotNull { (cinemaId, outcome) ->
                when (outcome) {
                    is CinemaOutcome.Stale -> result.date to "${cinemaId.value} stale: ${outcome.reason}"
                    is CinemaOutcome.Unreachable -> result.date to "${cinemaId.value} unreachable: ${outcome.reason}"
                    is CinemaOutcome.Current, is CinemaOutcome.NotYetPublished -> null
                }
            }
        }
    }
    // groupBy keeps the first-seen order of the keys, so the lines come out in the order of the results.
    return problems.groupBy({ it.second }, { it.first })
        .map { (problem, dates) -> "${dates.distinct().sorted().joinToString()}: $problem" }
}
