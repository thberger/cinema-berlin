package berlin.cinema.domain

import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/**
 * Outcome of fetching one source for one date. Adapters return this instead of throwing.
 *
 * Two levels, because sources fail at two granularities: a whole site can be down
 * ([Unreachable]), or a site answers but individual cinemas are stale or missing
 * ([Fetched] with a [CinemaOutcome] per cinema). Partial success is the normal case.
 */
sealed interface SourceResult {
    val source: SourceId
    val date: LocalDate
    val fetchedAt: Instant

    /** The source answered. [cinemas] contains an outcome for every cinema that was requested. */
    data class Fetched(
        override val source: SourceId,
        override val date: LocalDate,
        override val fetchedAt: Instant,
        val cinemas: Map<CinemaId, CinemaOutcome>,
        /** Non-fatal oddities worth logging, e.g. an unknown version token or a session for an unknown cinema. */
        val warnings: List<String> = emptyList(),
    ) : SourceResult

    /** Nothing usable: network error, HTTP error, bot challenge, or a response that couldn't be parsed. */
    data class Unreachable(
        override val source: SourceId,
        override val date: LocalDate,
        override val fetchedAt: Instant,
        val reason: String,
        val cause: ProblemCause? = null,
    ) : SourceResult
}

/**
 * The causes a person can make something of, as a fixed list next to the free text of the reason, so
 * that clients can phrase them in their own language. `null` where none of them fits.
 */
enum class ProblemCause {
    /** The source's list starts after the requested day: it has dropped the day already. */
    DAY_DROPPED,

    /** The source covers the requested day in general, but this cinema's list ends before it. */
    ENDS_EARLIER,

    /** The source knows the cinema, but lists no program for it. */
    NO_PROGRAM,

    /** The source no longer has a page for the cinema. */
    PAGE_REMOVED,

    /** The source wants to know whether a human is asking. It is never worked around. */
    BOT_CHECK,
}

/** What a source says about one cinema on the requested date. */
sealed interface CinemaOutcome {

    /**
     * The response verifiably covers the requested date for this cinema.
     * The list may be empty: closed that day, or late in the evening when chain sites have already
     * dropped every started show. Empty does not mean stale.
     */
    data class Current(val showtimes: List<Showtime>) : CinemaOutcome

    /** The date is beyond what the source has published so far (typically Thursday, before the new film week is out). */
    data class NotYetPublished(val reason: String) : CinemaOutcome

    /** The source has data, but it doesn't verifiably cover the requested date for this cinema. Never served as current. */
    data class Stale(val reason: String, val cause: ProblemCause? = null) : CinemaOutcome

    /** This cinema's request failed while others from the same source succeeded (e.g. one berlin.de page). */
    data class Unreachable(val reason: String, val cause: ProblemCause? = null) : CinemaOutcome
}
