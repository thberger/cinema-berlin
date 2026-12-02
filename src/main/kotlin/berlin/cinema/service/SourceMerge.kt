package berlin.cinema.service

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/** All showtimes of one day after deduplication, plus where each cinema's data came from. */
data class DaySchedule(
    val date: LocalDate,
    /** Chronological; for each cinema, the showtimes of exactly one source. */
    val showtimes: List<Showtime>,
    val coverage: Map<CinemaId, CinemaCoverage>,
)

/** Which source a cinema's showtimes come from on one day, and what went wrong with the others. */
data class CinemaCoverage(
    val cinemaId: CinemaId,
    val primarySource: SourceId,
    /** The source whose showtimes are used, or `null` if no source had current data for this cinema. */
    val usedSource: SourceId?,
    /** Sources that were consulted but not used, with the reason. */
    val problems: List<SourceProblem>,
    /** Set if the showtimes are from an earlier load (see [keepingEarlier]): when that was. */
    val keptFrom: Instant? = null,
) {
    val isFallback: Boolean get() = usedSource != null && usedSource != primarySource
    val isMissing: Boolean get() = usedSource == null
}

data class SourceProblem(val source: SourceId, val kind: Kind, val reason: String, val cause: ProblemCause? = null) {
    enum class Kind { NOT_YET_PUBLISHED, STALE, UNREACHABLE, NOT_FETCHED }
}

/**
 * Deduplicates the results of all sources for one [date]: per cinema, exactly one source wins.
 *
 * Precedence: the cinema's chain source (Yorck, CineStar, UCI, CinemaxX) if it is `Current`,
 * otherwise berlin.de if that is `Current`. There is no merging of individual showtimes across
 * sources. Their titles and versions differ too much for reliable matching, and the chain is the
 * better source anyway.
 *
 * `Current` with an empty list still wins. Late in the evening a chain site has dropped every
 * started show, while berlin.de still lists them. The chain's "nothing left today" is the truth.
 *
 * This is a pure function with no I/O, so all the precedence rules can be tested with plain values.
 */
fun mergeSources(date: LocalDate, cinemas: List<Cinema>, results: List<SourceResult>): DaySchedule {
    val bySource: Map<SourceId, SourceResult> = results.filter { it.date == date }.associateBy { it.source }

    val decisions = cinemas.map { cinema -> decide(cinema, bySource) }

    return DaySchedule(
        date = date,
        showtimes = decisions.flatMap { it.showtimes }
            .sortedWith(byStart),
        coverage = decisions.associate { it.coverage.cinemaId to it.coverage },
    )
}

/**
 * Fills this day's gaps from an [earlier] load of the same day: a cinema that no source covers any
 * more keeps what was known about it, marked with the time of that load.
 *
 * Sites stop listing a day before it is over (on 2026-12-02, berlin.de had dropped the day by the
 * evening), and films don't stop playing because of it. Only whole gaps are filled. Where a source has
 * current data, that alone counts, so a cancelled showing never lives on.
 */
fun DaySchedule.keepingEarlier(earlier: DaySchedule, loadedAt: Instant): DaySchedule {
    val kept: Map<CinemaId, CinemaCoverage> = coverage.values.filter { it.isMissing }.mapNotNull { missing ->
        earlier.coverage[missing.cinemaId]?.takeIf { !it.isMissing }
            // The new problems say why nothing newer is there; the time is that of the first load it was kept from.
            ?.let { it.copy(problems = missing.problems, keptFrom = it.keptFrom ?: loadedAt) }
    }.associateBy { it.cinemaId }
    if (kept.isEmpty()) return this
    return copy(
        showtimes = (showtimes + earlier.showtimes.filter { it.cinemaId in kept }).sortedWith(byStart),
        coverage = coverage + kept,
    )
}

private val byStart = compareBy<Showtime> { it.start }.thenBy { it.filmTitle }.thenBy { it.cinemaId.value }

private class Decision(val coverage: CinemaCoverage, val showtimes: List<Showtime>)

private fun decide(cinema: Cinema, bySource: Map<SourceId, SourceResult>): Decision {
    // The chain source first, then berlin.de as the fallback. `distinct()` covers berlin.de-only cinemas.
    val candidates = listOf(cinema.primarySource, SourceId.BERLIN_DE).distinct()
    val problems = mutableListOf<SourceProblem>()

    for (source in candidates) {
        when (val outcome = outcomeFor(cinema.id, source, bySource[source])) {
            is CinemaOutcome.Current -> {
                val coverage = CinemaCoverage(cinema.id, cinema.primarySource, usedSource = source, problems = problems.toList())
                return Decision(coverage, outcome.showtimes)
            }
            is CinemaOutcome.NotYetPublished -> problems += SourceProblem(source, SourceProblem.Kind.NOT_YET_PUBLISHED, outcome.reason)
            is CinemaOutcome.Stale -> problems += SourceProblem(source, SourceProblem.Kind.STALE, outcome.reason, outcome.cause)
            is CinemaOutcome.Unreachable -> problems += SourceProblem(source, SourceProblem.Kind.UNREACHABLE, outcome.reason, outcome.cause)
            null -> problems += SourceProblem(source, SourceProblem.Kind.NOT_FETCHED, "no data from ${source.host} for this date")
        }
    }
    return Decision(CinemaCoverage(cinema.id, cinema.primarySource, usedSource = null, problems = problems.toList()), emptyList())
}

/**
 * Maps a whole-source result to this cinema's outcome. `null` means the source wasn't fetched or
 * didn't report on the cinema.
 * `when` used as an expression must be exhaustive. With a sealed [SourceResult] the compiler
 * checks that, without an `else` branch.
 */
private fun outcomeFor(cinemaId: CinemaId, source: SourceId, result: SourceResult?): CinemaOutcome? =
    when (result) {
        null -> null
        is SourceResult.Unreachable -> CinemaOutcome.Unreachable(result.reason, result.cause)
        is SourceResult.Fetched -> result.cinemas[cinemaId]
    }
