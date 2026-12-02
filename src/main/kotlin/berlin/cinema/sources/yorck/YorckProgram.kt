package berlin.cinema.sources.yorck

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaId
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.SourceResult
import berlin.cinema.domain.toBerlinDateTime
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

/**
 * One parsed snapshot plus its date coverage. Turns it into the adapter's [SourceResult]s.
 *
 * Pure: no HTTP, no clock. The adapter hands in the secondary genres it fetched separately.
 *
 * @param snapshotTime when the page was generated (or, if unknown, fetched); decides the snapshot day.
 */
internal class YorckProgram(private val page: YorckPage, snapshotTime: Instant) {

    val coverage: YorckCoverage = YorckCoverage.from(page.sessions, snapshotTime.toBerlinDateTime().date)

    private val sessionsByDay: Map<LocalDate, List<YorckSession>> = page.sessions.groupBy { it.start.date }

    /** Films that will appear in a `Current` outcome for these dates and cinemas: the candidates for a detail request. */
    fun filmsShown(dates: List<LocalDate>, cinemas: List<Cinema>): List<FilmRef> {
        val vistaIds = cinemas.yorckIds()
        return dates
            .filter { coverage.forDate(it) == DayCoverage.Covered }
            .flatMap { sessionsByDay[it].orEmpty() }
            .filter { it.cinemaVistaId in vistaIds }
            .mapNotNull { it.film.ref() }
            .distinct()
    }

    /**
     * The page's warnings, plus session prefixes that belong to none of our cinemas.
     * [knownCinemaIds] are all Yorck IDs in our master data; null skips that check, because then a
     * cinema that simply wasn't requested can't be told apart from an unknown one.
     */
    fun warnings(cinemas: List<Cinema>, knownCinemaIds: Set<String>?): List<String> {
        val unknownCinemas = knownCinemaIds?.let { known ->
            val expected = known + cinemas.yorckIds()
            coverage.cinemasWithSessions.filterNot { it in expected }.sorted()
                .map { "Sessions for unknown Yorck cinema ID $it ignored" }
        }.orEmpty()
        return page.warnings + unknownCinemas
    }

    /** One result per date, in order. [warnings] concern the whole fetch, so every result carries them. */
    fun results(
        dates: List<LocalDate>,
        cinemas: List<Cinema>,
        fetchedAt: Instant,
        warnings: List<String>,
        secondaryGenres: (filmId: String) -> Set<String> = { emptySet() },
    ): List<SourceResult> = dates.map { date ->
        val dayCoverage = coverage.forDate(date)
        SourceResult.Fetched(
            source = SourceId.YORCK,
            date = date,
            fetchedAt = fetchedAt,
            cinemas = cinemas.associate { cinema ->
                cinema.id to outcome(cinema, date, dayCoverage) { it.toShowtime(cinema.id, fetchedAt, secondaryGenres) }
            },
            warnings = warnings,
        )
    }

    private fun outcome(
        cinema: Cinema,
        date: LocalDate,
        dayCoverage: DayCoverage,
        toShowtime: (YorckSession) -> Showtime,
    ): CinemaOutcome {
        val vistaId = cinema.externalId(SourceId.YORCK)
            ?: return CinemaOutcome.Stale("${cinema.name} has no Yorck cinema ID")
        return when (dayCoverage) {
            is DayCoverage.NotYetPublished -> CinemaOutcome.NotYetPublished(dayCoverage.reason)
            is DayCoverage.NotVerifiable -> CinemaOutcome.Stale(dayCoverage.reason)
            DayCoverage.Covered ->
                if (vistaId in coverage.cinemasWithSessions) {
                    CinemaOutcome.Current(sessionsOf(vistaId, date).map(toShowtime))
                } else {
                    CinemaOutcome.Stale("the Yorck snapshot has no sessions at all for cinema $vistaId", ProblemCause.NO_PROGRAM)
                }
        }
    }

    private fun sessionsOf(vistaId: String, date: LocalDate): List<YorckSession> =
        sessionsByDay[date].orEmpty()
            .filter { it.cinemaVistaId == vistaId }
            .sortedWith(compareBy({ it.start }, { it.film.title }))
}

/** Parsing without HTTP: `/filme` HTML in, one result per date out (main genres only, no detail requests). */
internal object YorckParser {

    fun parse(
        html: String,
        dates: List<LocalDate>,
        cinemas: List<Cinema>,
        fetchedAt: Instant,
        generatedAt: Instant = fetchedAt,
        knownCinemaIds: Set<String>? = null,
    ): List<SourceResult> = when (val parsed = YorckPageParser.parse(html)) {
        is YorckPageParse.Invalid -> dates.map { yorckUnreachable(it, fetchedAt, parsed.reason) }
        is YorckPageParse.Parsed -> {
            val program = YorckProgram(parsed.page, generatedAt)
            program.results(dates, cinemas, fetchedAt, program.warnings(cinemas, knownCinemaIds))
        }
    }
}

internal fun yorckUnreachable(date: LocalDate, fetchedAt: Instant, reason: String): SourceResult =
    SourceResult.Unreachable(SourceId.YORCK, date, fetchedAt, reason)

private fun YorckSession.toShowtime(
    cinemaId: CinemaId,
    fetchedAt: Instant,
    secondaryGenres: (filmId: String) -> Set<String>,
) = Showtime(
    cinemaId = cinemaId,
    filmTitle = film.title,
    start = start,
    version = format.version,
    is3D = format.is3D,
    genres = film.mainGenres + film.filmId?.let(secondaryGenres).orEmpty(),
    source = SourceId.YORCK,
    fetchedAt = fetchedAt,
    sourceFilmId = film.filmId,
    bookingUrl = film.bookingUrl,
    rawVersion = format.raw,
)

/** Only films with a Vista code and a film page can have details. Smart casts make the null checks stick. */
private fun YorckFilm.ref(): FilmRef? =
    if (filmId != null && filmSlug != null) FilmRef(filmId, filmSlug) else null

private fun List<Cinema>.yorckIds(): Set<String> = mapNotNullTo(mutableSetOf()) { it.externalId(SourceId.YORCK) }
