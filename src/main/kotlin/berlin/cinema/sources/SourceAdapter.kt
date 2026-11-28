package berlin.cinema.sources

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import kotlinx.datetime.LocalDate

/**
 * One adapter per source site.
 *
 * It takes several dates at once, unlike a `fetch(date)` per date: most sources deliver their whole
 * program in one response, so fetching today and tomorrow separately would double the requests.
 *
 * Contract:
 * - Returns exactly one [SourceResult] per entry in [dates], in the same order.
 * - Never throws (except `CancellationException`): every failure becomes a result.
 * - In a [SourceResult.Fetched], every cinema in [cinemas] has an outcome.
 * - `Current` only if the response verifiably covers that date (date validation). Otherwise the
 *   outcome is `NotYetPublished` or `Stale`.
 * - Does not filter by clock time; that is the query layer's job.
 * - Fetches only pages that robots.txt allows. Booking links are built, never requested.
 */
interface SourceAdapter {
    val id: SourceId

    /** @param cinemas the cinemas to fetch; all of them have an external ID for [id]. */
    suspend fun fetch(dates: List<LocalDate>, cinemas: List<Cinema>): List<SourceResult>
}
