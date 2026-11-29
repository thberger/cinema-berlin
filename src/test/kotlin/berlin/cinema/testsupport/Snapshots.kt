package berlin.cinema.testsupport

import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.service.RefreshTrigger
import berlin.cinema.service.Snapshot
import berlin.cinema.service.buildSnapshot
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** A showing for search tests; [start] is Berlin wall-clock time like "2026-11-28T20:15". */
fun showtime(
    cinema: String,
    title: String,
    start: String,
    version: Version = Version.DF,
    genres: Set<String> = emptySet(),
    source: SourceId = checkNotNull(testCatalog[CinemaId(cinema)]) { "unknown cinema $cinema" }.primarySource,
) = Showtime(
    cinemaId = CinemaId(cinema),
    filmTitle = title,
    start = LocalDateTime.parse(start),
    version = version,
    is3D = false,
    genres = genres,
    source = source,
    fetchedAt = FixtureTime.NOW,
)

/**
 * A snapshot of the real catalog in which every cinema's own source is current on every date and
 * lists exactly the [showtimes] that source gives for it. [outcomes] replaces or adds single
 * (source, cinema, date) outcomes, e.g. a stale chain with a berlin.de fallback.
 */
fun snapshotOf(
    showtimes: List<Showtime>,
    dates: List<LocalDate> = listOf(FixtureTime.TODAY, FixtureTime.TOMORROW),
    outcomes: Map<Triple<SourceId, CinemaId, LocalDate>, CinemaOutcome> = emptyMap(),
): Snapshot {
    val results = dates.flatMap { date ->
        SourceId.entries.map { source ->
            val own = testCatalog.cinemas.filter { it.primarySource == source }.associate { cinema ->
                cinema.id to CinemaOutcome.Current(
                    showtimes.filter { it.cinemaId == cinema.id && it.source == source && it.start.date == date },
                )
            }
            val replaced = outcomes.filterKeys { (s, _, d) -> s == source && d == date }.mapKeys { it.key.second }
            fetched(source, date, own + replaced)
        }
    }
    return buildSnapshot(RefreshTrigger.STARTUP, FixtureTime.NOW, FixtureTime.NOW, dates, testCatalog.cinemas, results, previous = null)
}
