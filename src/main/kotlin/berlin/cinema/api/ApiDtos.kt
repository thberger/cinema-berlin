package berlin.cinema.api

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaCatalog
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.kind
import berlin.cinema.service.Area
import berlin.cinema.service.CoverageGap
import berlin.cinema.service.FoundShowtime
import berlin.cinema.service.GenreReason
import berlin.cinema.service.SearchResult
import berlin.cinema.service.ShowtimeQuery
import berlin.cinema.service.Snapshot
import berlin.cinema.service.SourceStatus
import kotlinx.serialization.Serializable

/*
 * The JSON shapes of the REST API. They are separate from the domain classes on purpose: the
 * domain can change (a new field, a renamed type) without changing what clients see, and the domain
 * stays free of serialization annotations.
 *
 * Conventions: camelCase fields; Berlin wall-clock times as ISO local date-times ("2026-11-29T19:30",
 * no offset, because that is what a program shows); points in time as ISO instants in UTC
 * ("2026-11-29T13:17:42Z"); enum-like values in lower snake case ("inside_ring", "berlin_de").
 */

@Serializable
data class ErrorResponse(val error: String, val parameter: String? = null)

/** `GET /api/showtimes`: the result plus everything the web UI shows around it. */
@Serializable
data class ShowtimesResponse(
    /** The query as it was applied, with the window resolved to concrete times. */
    val query: QueryDto,
    /** When the data was fetched. */
    val dataAsOf: String,
    /** A refresh is running; its data will replace this. */
    val refreshing: Boolean,
    /** Whether whoever asks may start a refresh (`POST /api/refresh`). */
    val canRefresh: Boolean,
    val showtimes: List<ShowtimeDto>,
    /** Films left out by the genre filter. */
    val excludedTitles: List<ExcludedTitleDto>,
    /** Films in [showtimes] that might belong to an excluded genre. */
    val unclearTitles: List<UnclearTitleDto>,
    /** Cinemas in the area without current data on a day the window touches. */
    val gaps: List<GapDto>,
    /** Cinemas whose showtimes for a day are from an earlier load, because no source lists that day any more. */
    val kept: List<KeptDto>,
    /** Days the window touches that the service doesn't hold (it holds today and tomorrow). */
    val missingDates: List<String>,
    /** The state of every source, for the footer; details in `GET /api/sources/status`. */
    val sources: List<SourceSummaryDto>,
)

@Serializable
data class QueryDto(
    val date: String,
    /** The earliest start: `from`, but never earlier than now plus the lead time. */
    val from: String,
    val until: String,
    val lead: Long,
    /** "all", "inside_ring", or the district names, comma-separated. */
    val area: String,
    val film: String?,
    /** Empty: every version. */
    val versions: List<String>,
    /** Empty: no genre filter. */
    val excludeGenres: List<String>,
)

@Serializable
data class ShowtimeDto(
    val start: String,
    val film: String,
    val cinema: CinemaRefDto,
    /** The kind: DF, OmU, OmeU, OV, DFmeU, Dub or Unknown. */
    val version: String,
    /** For display, e.g. "Dub (Ukrainisch)"; "?" for Unknown. */
    val versionLabel: String,
    val is3D: Boolean,
    /** All genres any source gives for this film. */
    val genres: List<String>,
    /** Why the genre filter isn't sure about this film; empty if it is. */
    val genreDoubts: List<ReasonDto>,
    val source: String,
    /** True if this comes from berlin.de because the cinema's own chain site had no current data. */
    val fallback: Boolean,
    /** Set if this is from an earlier load: when that was. */
    val keptFrom: String?,
    /** The source's page for the film or booking. A link only; the service never fetches it. */
    val bookingUrl: String?,
    /** The version markers exactly as the source sent them. */
    val rawVersion: String?,
)

@Serializable
data class CinemaRefDto(val id: String, val name: String, val district: String, val ortsteil: String, val insideRing: Boolean)

@Serializable
data class ExcludedTitleDto(val title: String, val reason: ReasonDto, val showings: Int)

@Serializable
data class UnclearTitleDto(val title: String, val reasons: List<ReasonDto>, val showings: Int)

/**
 * Why the genre filter excluded or doubts a film. Clients phrase it by [code]; [message] is the
 * same in English. Codes: `source_genre` (with [term], [genre], [sources]), `always_excluded`
 * ([term]), `no_genre`, `title_mentions` ([term]), `only_berlin_de_genre` ([genre]).
 */
@Serializable
data class ReasonDto(
    val code: String,
    val message: String,
    val term: String? = null,
    val genre: String? = null,
    val sources: List<String> = emptyList(),
)

@Serializable
data class GapDto(val cinema: CinemaRefDto, val date: String, val problems: List<ProblemDto>)

@Serializable
data class KeptDto(val cinema: CinemaRefDto, val date: String, val loadedAt: String)

/** [kind] is one of not_yet_published, stale, unreachable, not_fetched. */
@Serializable
data class ProblemDto(
    val source: String,
    val kind: String,
    /** In English, for people who look into it. Clients phrase the problem by [cause] and [kind]. */
    val reason: String,
    /** day_dropped, ends_earlier, no_program, page_removed, bot_check, or null. */
    val cause: String? = null,
)

@Serializable
data class SourceSummaryDto(val id: String, val name: String, val state: String, val lastSuccessAt: String?)

/** `GET /api/cinemas`: the master data, and the districts for the area filter. */
@Serializable
data class CinemasResponse(val cinemas: List<CinemaDto>, val districts: List<DistrictDto>)

@Serializable
data class CinemaDto(
    val id: String,
    val name: String,
    val address: String,
    /** Bezirk. */
    val district: String,
    val ortsteil: String,
    val insideRing: Boolean,
    /** yorck, cinestar, uci, cinemaxx, cineplex or independent. */
    val chain: String,
    /** Where the showtimes come from first; berlin.de is the fallback for every cinema. */
    val source: String,
)

/** A Bezirk with its Ortsteile that have cinemas. Both work as `area` values. */
@Serializable
data class DistrictDto(val name: String, val ortsteile: List<String>, val cinemas: Int)

/** `GET /api/sources/status`. */
@Serializable
data class SourcesStatusResponse(
    val refreshing: Boolean,
    /** Null until the first refresh after the start has finished. */
    val lastRefresh: RefreshDto?,
    val nextRefreshAt: String,
    val sources: List<SourceStatusDto>,
)

/** [trigger] is startup, schedule or on_demand. */
@Serializable
data class RefreshDto(val trigger: String, val startedAt: String, val finishedAt: String)

@Serializable
data class SourceStatusDto(
    val id: String,
    val name: String,
    val host: String,
    /** current, partial, stale or unreachable. */
    val state: String,
    val fetchedAt: String,
    val lastSuccessAt: String?,
    val outcomes: OutcomesDto,
    val problems: List<String>,
    val warnings: List<String>,
)

@Serializable
data class OutcomesDto(val current: Int, val notYetPublished: Int, val stale: Int, val unreachable: Int, val unreachableDates: Int)

/** `POST /api/refresh`. [status] is started, already_running or cooling_down. */
@Serializable
data class RefreshResponse(val status: String, val allowedAt: String? = null)

// --- Mapping from the domain. Extension functions keep it out of the domain classes. ---

/** Lower snake case of an enum entry's name: `BERLIN_DE` → `berlin_de`. */
internal val Enum<*>.apiName: String get() = name.lowercase()

internal fun Cinema.toRef() = CinemaRefDto(id.value, name, district, ortsteil, insideRing)

internal fun Area.toApi(): String = when (this) {
    Area.All -> ShowtimeParams.AREA_ALL
    Area.InsideRing -> ShowtimeParams.AREA_INSIDE_RING
    is Area.Districts -> names.sorted().joinToString(",")
}

internal fun SearchResult.toResponse(query: ShowtimeQuery, snapshot: Snapshot, refreshing: Boolean, canRefresh: Boolean) = ShowtimesResponse(
    query = QueryDto(
        date = window.date.toString(),
        from = window.from.toString(),
        until = window.until.toString(),
        lead = query.minLead.inWholeMinutes,
        area = query.area.toApi(),
        film = query.film,
        versions = query.versions.map { it.label },
        excludeGenres = query.excludeGenres.toList(),
    ),
    dataAsOf = dataAsOf.toString(),
    refreshing = refreshing,
    canRefresh = canRefresh,
    showtimes = showtimes.map { it.toDto() },
    excludedTitles = excludedTitles.map { ExcludedTitleDto(it.title, it.reason.toDto(), it.showings) },
    unclearTitles = unclearTitles.map { UnclearTitleDto(it.title, it.reasons.map { reason -> reason.toDto() }, it.showings) },
    gaps = gaps.map { it.toDto() },
    kept = kept.map { KeptDto(it.cinema.toRef(), it.date.toString(), it.loadedAt.toString()) },
    missingDates = missingDates.map { it.toString() },
    sources = snapshot.sourcesInOrder().map { SourceSummaryDto(it.source.apiName, it.source.displayName, it.state.apiName, it.lastSuccessAt?.toString()) },
)

private fun FoundShowtime.toDto() = ShowtimeDto(
    start = showtime.start.toString(),
    film = showtime.filmTitle,
    cinema = cinema.toRef(),
    version = showtime.version.kind.label,
    versionLabel = showtime.version.label,
    is3D = showtime.is3D,
    genres = genres.toList(),
    genreDoubts = genreDoubts.map { it.toDto() },
    source = showtime.source.apiName,
    fallback = isFallback,
    keptFrom = keptFrom?.toString(),
    bookingUrl = showtime.bookingUrl,
    rawVersion = showtime.rawVersion,
)

/** Exhaustive over the sealed [GenreReason]: a new kind of reason won't compile until it has a code here. */
private fun GenreReason.toDto(): ReasonDto = when (this) {
    is GenreReason.SourceGenre -> ReasonDto("source_genre", message, term = term, genre = genre, sources = sources.map { it.apiName })
    is GenreReason.AlwaysExcluded -> ReasonDto("always_excluded", message, term = term)
    GenreReason.NoGenreKnown -> ReasonDto("no_genre", message)
    is GenreReason.TitleMentions -> ReasonDto("title_mentions", message, term = term)
    is GenreReason.OnlyBerlinDeGenre -> ReasonDto("only_berlin_de_genre", message, genre = genre)
}

private fun CoverageGap.toDto() = GapDto(
    cinema = cinema.toRef(),
    date = date.toString(),
    problems = problems.map { ProblemDto(it.source.apiName, it.kind.apiName, it.reason, it.cause?.apiName) },
)

internal fun Snapshot.sourcesInOrder(): List<SourceStatus> = SourceId.entries.mapNotNull { sources[it] }

internal fun SourceStatus.toDto() = SourceStatusDto(
    id = source.apiName,
    name = source.displayName,
    host = source.host,
    state = state.apiName,
    fetchedAt = fetchedAt.toString(),
    lastSuccessAt = lastSuccessAt?.toString(),
    outcomes = OutcomesDto(outcomes.current, outcomes.notYetPublished, outcomes.stale, outcomes.unreachable, outcomes.unreachableDates),
    problems = problems,
    warnings = warnings,
)

internal fun Snapshot.toRefreshDto() = RefreshDto(trigger.apiName, startedAt.toString(), finishedAt.toString())

internal fun CinemaCatalog.toResponse(): CinemasResponse {
    val sorted = cinemas.sortedBy { it.name.lowercase() }
    return CinemasResponse(
        cinemas = sorted.map {
            CinemaDto(it.id.value, it.name, it.address, it.district, it.ortsteil, it.insideRing, it.chain.apiName, it.primarySource.apiName)
        },
        districts = cinemas.groupBy { it.district }.toSortedMap().map { (district, inDistrict) ->
            DistrictDto(district, inDistrict.map { it.ortsteil }.distinct().sorted(), inDistrict.size)
        },
    )
}
