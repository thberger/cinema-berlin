package berlin.cinema.service

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.kind
import kotlinx.datetime.LocalDate
import kotlin.time.Clock
import kotlin.time.Instant

/** One showing in a search result, with what the UI and MCP show next to it. */
data class FoundShowtime(
    val showtime: Showtime,
    val cinema: Cinema,
    /** The genres of this title from every source (see [TitleGenres]), not only from the one that listed this showing. */
    val genres: Set<String>,
    /** The cinema's chain source had no current data, so this comes from berlin.de. */
    val isFallback: Boolean,
    /** Set if this is from an earlier load, because no source covers the cinema for that day any more. */
    val keptFrom: Instant?,
    /** Why the genre filter isn't sure about this film; empty if it is. */
    val genreDoubts: List<GenreReason>,
)

/** A film left out by the genre filter, with how many showings in the window it would have had. */
data class ExcludedTitle(val title: String, val reason: GenreReason, val showings: Int)

/** A film that is in the result although it might belong to an excluded genre. */
data class UnclearTitle(val title: String, val reasons: List<GenreReason>, val showings: Int)

/** A cinema in the searched area without current data on a day the window touches. */
data class CoverageGap(val cinema: Cinema, val date: LocalDate, val problems: List<SourceProblem>)

/** A cinema in the searched area whose showtimes for a day are from an earlier load. */
data class KeptCinema(val cinema: Cinema, val date: LocalDate, val loadedAt: Instant)

/**
 * Everything a search found, and everything it could not see. A result never pretends to be
 * complete: [gaps] and [missingDates] say which cinemas and days are not covered.
 */
data class SearchResult(
    val window: TimeWindow,
    /** Chronological, then by title and cinema. */
    val showtimes: List<FoundShowtime>,
    val excludedTitles: List<ExcludedTitle>,
    val unclearTitles: List<UnclearTitle>,
    val gaps: List<CoverageGap>,
    val kept: List<KeptCinema>,
    /** Days the window touches that the snapshot doesn't hold, e.g. the day after tomorrow. */
    val missingDates: List<LocalDate>,
    /** When the data was fetched: the end of the refresh that built the snapshot. */
    val dataAsOf: Instant,
)

/**
 * Runs a [ShowtimeQuery] against a [Snapshot].
 *
 * Plain constructor injection: the catalog and the genre rules are fixed at startup and the clock
 * is replaceable in tests. [search] takes the snapshot as an argument instead of reading it from
 * the [RefreshService] itself, so it stays a pure function of its inputs and the caller decides
 * what "no data yet" looks like.
 */
class ShowtimeSearch(
    private val catalog: CinemaCatalog,
    private val genreRules: GenreRules,
    private val clock: Clock = Clock.System,
) {
    fun search(snapshot: Snapshot, query: ShowtimeQuery, now: Instant = clock.now()): SearchResult {
        val window = query.window(now)
        val cinemas: Map<CinemaId, Cinema> = catalog.cinemas.filter { it in query.area }.associateBy { it.id }
        val days: List<DaySchedule> = window.dates.mapNotNull { snapshot.days[it] }

        // Sequences are lazy: each showing passes through all the filters before the next one starts,
        // without building an intermediate list after every step.
        val inWindow: List<Pair<DaySchedule, Showtime>> = days.asSequence()
            .flatMap { day -> day.showtimes.asSequence().map { day to it } }
            .filter { (_, showtime) -> showtime.start in window && showtime.cinemaId in cinemas }
            .filter { (_, showtime) -> query.film == null || FilmText.matchesFilm(showtime.filmTitle, query.film) }
            .filter { (_, showtime) -> query.versions.isEmpty() || showtime.version.kind in query.versions }
            .toList()

        val titleGenres = TitleGenres.of(snapshot.days.values.asSequence().flatMap { it.showtimes })
        val filter = GenreFilter(query.excludeGenres, genreRules, titleGenres)
        // One verdict per title, not per showing: a film with 20 showings is decided once.
        val verdicts: Map<String, GenreVerdict> = inWindow
            .map { (_, showtime) -> showtime.filmTitle }
            .distinct()
            .associateWith(filter::verdictFor)

        val (excluded, kept) = inWindow.partition { (_, showtime) -> verdicts.getValue(showtime.filmTitle) is GenreVerdict.Exclude }

        return SearchResult(
            window = window,
            showtimes = kept
                .map { (day, showtime) ->
                    FoundShowtime(
                        showtime = showtime,
                        cinema = cinemas.getValue(showtime.cinemaId),
                        genres = titleGenres.of(showtime.filmTitle).keys,
                        isFallback = day.coverage[showtime.cinemaId]?.isFallback == true,
                        keptFrom = day.coverage[showtime.cinemaId]?.keptFrom,
                        genreDoubts = (verdicts.getValue(showtime.filmTitle) as? GenreVerdict.Unclear)?.reasons.orEmpty(),
                    )
                }
                .sortedWith(compareBy<FoundShowtime> { it.showtime.start }.thenBy { it.showtime.filmTitle }.thenBy { it.cinema.name }),
            excludedTitles = excluded.groupByTitle().map { (title, showings) ->
                ExcludedTitle(title, (verdicts.getValue(title) as GenreVerdict.Exclude).reason, showings.size)
            },
            unclearTitles = kept.groupByTitle().mapNotNull { (title, showings) ->
                (verdicts.getValue(title) as? GenreVerdict.Unclear)?.let { UnclearTitle(title, it.reasons, showings.size) }
            },
            gaps = days.flatMap { day ->
                cinemas.values.mapNotNull { cinema ->
                    day.coverage[cinema.id]?.takeIf { it.isMissing }?.let { CoverageGap(cinema, day.date, it.problems) }
                }
            },
            kept = days.flatMap { day ->
                cinemas.values.mapNotNull { cinema -> day.coverage[cinema.id]?.keptFrom?.let { KeptCinema(cinema, day.date, it) } }
            },
            missingDates = window.dates.filterNot { it in snapshot.days },
            dataAsOf = snapshot.finishedAt,
        )
    }

    /** Showings per display title, in title order. Different spellings of a title stay separate entries. */
    private fun List<Pair<DaySchedule, Showtime>>.groupByTitle(): List<Pair<String, List<Showtime>>> =
        map { it.second }.groupBy { it.filmTitle }.toList().sortedBy { (title, _) -> title.lowercase() }
}
