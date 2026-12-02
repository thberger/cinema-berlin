package berlin.cinema.sources.berlinde

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.domain.toBerlinDateTime
import berlin.cinema.sources.HttpOutcome
import berlin.cinema.sources.SourceAdapter
import berlin.cinema.sources.fetchText
import io.ktor.client.HttpClient
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateRange
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * berlin.de/kino: the fallback source for every cinema without its own chain source, and for chain
 * cinemas whose chain source fails (docs/research/berlin-de.md).
 *
 * berlin.de has one static HTML page per cinema with every listed day, from today (including the
 * screenings that have already started) to the end of the film week. So the adapter requests one
 * page per cinema, whatever the number of dates, strictly one after another, and then the film page
 * of every film it has no genre for yet (at most `maxFilmPagesPerFetch` per fetch, see [FilmGenreCache]).
 *
 * **Staleness rules** (berlin-de.md §4), per cinema and requested date `D`, in this order:
 * 1. HTTP 410 → [CinemaOutcome.Unreachable] "cinema removed"; any other HTTP or network error, or a
 *    page that can't be parsed → [CinemaOutcome.Unreachable] with the reason.
 * 2. `D` after the last day in berlin.de's database (the search form's date list on every page,
 *    the global horizon) → [CinemaOutcome.NotYetPublished].
 * 3. `D` before the first day of that list → [CinemaOutcome.Stale]: berlin.de drops past days.
 * 4. No "Filme im …" block, or a block without readable showtimes → [CinemaOutcome.Stale].
 * 5. Showings on `D` → [CinemaOutcome.Current] with them.
 * 6. None on `D`, but on a later day → `Current(emptyList())`: the cinema is closed that day.
 * 7. Otherwise (the last listed day is before `D`, although the horizon covers `D`) → [CinemaOutcome.Stale].
 *
 * If every cinema page failed with something other than HTTP 410, berlin.de itself is down and every
 * date gets a [SourceResult.Unreachable]. A 410 is a real answer from the site, so it doesn't count.
 *
 * The warnings concern the whole fetch, so each date's result carries all of them.
 *
 * @param maxFilmPagesPerFetch the most film pages (genres) to request in one fetch; films over the
 *   limit have no genres this time and are fetched in a later run. 150 covers a whole cold start
 *   (about 130 films today and tomorrow) in one refresh, which costs about 4 extra minutes at 2 s per
 *   page. With one refresh a day, a lower limit would leave films without genres, and so outside the
 *   horror filter, for days after every restart. Warm refreshes only fetch the few new films.
 */
class BerlinDeAdapter(
    private val http: HttpClient,
    private val clock: Clock = Clock.System,
    maxFilmPagesPerFetch: Int = 150,
) : SourceAdapter {

    override val id: SourceId = SourceId.BERLIN_DE

    /** Lives as long as the adapter, so genres are fetched once per film, not once per refresh. */
    private val genres = FilmGenreCache(http, maxFilmPagesPerFetch)

    override suspend fun fetch(dates: List<LocalDate>, cinemas: List<Cinema>): List<SourceResult> {
        if (dates.isEmpty()) return emptyList()
        val fetchedAt = clock.now()
        val today = fetchedAt.toBerlinDateTime().date

        // `map` is an inline function, so the suspending call runs once per cinema, one after another.
        val pages = cinemas.distinctBy { it.id }.map { cinema -> cinema to fetchCinemaPage(cinema, today) }

        val failures = pages.mapNotNull { (_, page) -> (page as? PageResult.Failed)?.reason }
        if (failures.isNotEmpty() && failures.size == pages.size) {
            val reason = "all ${pages.size} berlin.de cinema pages failed, e.g. ${failures.first()}"
            return dates.map { date -> SourceResult.Unreachable(id, date, fetchedAt, reason) }
        }

        val parsedPages = pages.mapNotNull { (cinema, page) -> (page as? PageResult.Parsed)?.let { cinema to it.page } }
        // Every page carries the same date list; take the newest in case a CDN copy is a little older.
        val publishedDays = parsedPages.mapNotNull { (_, page) -> page.publishedDays }.maxByOrNull { it.endInclusive }
        val warnings = mutableListOf<String>()
        parsedPages.forEach { (cinema, page) -> page.warnings.mapTo(warnings) { "${cinema.id}: $it" } }
        if (parsedPages.isNotEmpty() && publishedDays == null) warnings += "no page had the search form's date list; horizon unknown"

        val outcomesByDate: Map<LocalDate, Map<CinemaId, CinemaOutcome>> = dates.distinct().associateWith { date ->
            pages.associate { (cinema, page) ->
                cinema.id to page.outcomeOn(date, publishedDays) { it.toShowtime(cinema.id, fetchedAt) }
            }
        }

        val genresByFilmId = genres.genresFor(filmIdsShowing(outcomesByDate.values), warn = warnings::add)

        return dates.map { date ->
            val outcomes = outcomesByDate.getValue(date).mapValues { (_, outcome) -> outcome.withGenres(genresByFilmId) }
            SourceResult.Fetched(id, date, fetchedAt, outcomes, warnings.toList())
        }
    }

    private suspend fun fetchCinemaPage(cinema: Cinema, today: LocalDate): PageResult {
        val externalId = cinema.externalId(SourceId.BERLIN_DE)
            ?: return PageResult.Failed("${cinema.id} has no berlin.de ID")
        val url = BerlinDeUrls.cinemaPage(externalId)
        return when (val response = http.fetchText(url)) {
            is HttpOutcome.Failed ->
                if (response.isGone()) PageResult.Removed("cinema removed from berlin.de (HTTP 410 for $url)")
                else PageResult.Failed(response.reason)
            // Parsing doesn't suspend, so runCatching can't swallow a coroutine cancellation here.
            is HttpOutcome.Ok -> runCatching { CinemaPageParser.parse(response.body, today) }.fold(
                onSuccess = { PageResult.Parsed(it) },
                onFailure = { PageResult.Failed("unreadable page $url: ${it.message}") },
            )
        }
    }
}

/** What came back for one cinema page. */
private sealed interface PageResult {
    data class Parsed(val page: CinemaPage) : PageResult

    /** HTTP 410: berlin.de doesn't know the cinema ID (any more). The site itself answered. */
    data class Removed(val reason: String) : PageResult

    /** Network or HTTP error, or an unparseable page. */
    data class Failed(val reason: String) : PageResult
}

private fun PageResult.outcomeOn(
    date: LocalDate,
    publishedDays: LocalDateRange?,
    toShowtime: (Screening) -> Showtime,
): CinemaOutcome = when (this) {
    is PageResult.Parsed -> page.outcomeOn(date, publishedDays, toShowtime)
    is PageResult.Removed -> CinemaOutcome.Unreachable(reason, ProblemCause.PAGE_REMOVED)
    is PageResult.Failed -> CinemaOutcome.Unreachable(reason)
}

/**
 * Rules 2 to 7 of the [BerlinDeAdapter] staleness rules for one parsed page.
 * [publishedDays] is the global horizon; if it is unknown, rules 2 and 3 are skipped.
 */
internal fun CinemaPage.outcomeOn(
    date: LocalDate,
    publishedDays: LocalDateRange?,
    toShowtime: (Screening) -> Showtime,
): CinemaOutcome {
    val listedDays = screenings.map { it.start.date }.toSet()
    return when {
        publishedDays != null && date > publishedDays.endInclusive ->
            CinemaOutcome.NotYetPublished("berlin.de has published days up to ${publishedDays.endInclusive}")
        publishedDays != null && date < publishedDays.start ->
            CinemaOutcome.Stale("berlin.de lists no past days; its first day is ${publishedDays.start}", ProblemCause.DAY_DROPPED)
        !hasProgramBlock -> CinemaOutcome.Stale("page has no 'Filme im …' block", ProblemCause.NO_PROGRAM)
        screenings.isEmpty() -> CinemaOutcome.Stale("page lists no showtimes", ProblemCause.NO_PROGRAM)
        date in listedDays -> CinemaOutcome.Current(screenings.filter { it.start.date == date }.map(toShowtime))
        listedDays.any { it > date } -> CinemaOutcome.Current(emptyList())
        else -> CinemaOutcome.Stale("last listed day is ${listedDays.max()}, before $date", ProblemCause.ENDS_EARLIER)
    }
}

/** berlin.de answers HTTP 410 Gone for a cinema ID it no longer knows. */
private fun HttpOutcome.Failed.isGone(): Boolean = status == HttpStatusCode.Gone

private fun Screening.toShowtime(cinemaId: CinemaId, fetchedAt: Instant) = Showtime(
    cinemaId = cinemaId,
    filmTitle = title.display,
    start = start,
    version = version,
    is3D = title.is3D,
    genres = emptySet(), // filled in by withGenres once the film pages are fetched
    source = SourceId.BERLIN_DE,
    fetchedAt = fetchedAt,
    sourceFilmId = filmId,
    bookingUrl = BerlinDeUrls.filmPage(filmId),
    rawVersion = rawVersion,
)

/** The film IDs of every showing in a `Current` outcome, in order of appearance. */
private fun filmIdsShowing(outcomes: Collection<Map<CinemaId, CinemaOutcome>>): List<String> =
    outcomes.flatMap { it.values }
        .filterIsInstance<CinemaOutcome.Current>()
        .flatMap { it.showtimes }
        .mapNotNull { it.sourceFilmId }
        .distinct()

private fun CinemaOutcome.withGenres(genresByFilmId: Map<String, Set<String>>): CinemaOutcome = when (this) {
    is CinemaOutcome.Current -> CinemaOutcome.Current(
        showtimes.map { showtime -> showtime.copy(genres = showtime.sourceFilmId?.let(genresByFilmId::get).orEmpty()) },
    )
    else -> this
}
