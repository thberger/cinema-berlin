package berlin.cinema.sources.cinestar

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.CinemaOutcome
import berlin.cinema.domain.ProblemCause
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.domain.toBerlinDateTime
import berlin.cinema.sources.RegularDays
import io.ktor.http.encodeURLParameter
import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** What one `/api/cinema/{id}/show/` response says about its cinema, before it is split into per-date outcomes. */
internal sealed interface CineStarResponse {

    /** No usable response: HTTP error, or a body that is not a JSON array (HTML page, bot challenge). */
    data class Failed(val reason: String) : CineStarResponse

    /** The response contains showtimes for another cinema, so it can't be trusted for this one. */
    data class WrongCinema(val expectedId: String, val foundIds: Set<String>) : CineStarResponse

    data class Program(
        /** Visible, deduplicated showtimes, sorted by start. */
        val showings: List<CineStarShowing>,
        /** The fetch date in Berlin. */
        val fetchedOn: LocalDate,
        /**
         * Last day of the weekly program: the end of the unbroken run of days with enough regular
         * films ([CineStarShowing.isRegular], counted by [RegularDays]). `null` if no run starts today or tomorrow.
         */
        val horizon: LocalDate?,
        val warnings: List<String>,
    ) : CineStarResponse {
        /** Showings whose local start date is [date]; a show at 00:30 belongs to the day it starts on. */
        fun showtimesOn(date: LocalDate): List<Showtime> = showings.map { it.showtime }.filter { it.start.date == date }
    }
}

/** A parsed showtime plus the facts that date validation needs and [Showtime] doesn't carry. */
internal data class CineStarShowing(
    val showtime: Showtime,
    val startInstant: Instant,
    /** The Vista session ID (`systemId`), falling back to the showtime ID. */
    val sessionKey: String,
    val visibility: Visibility,
    val isEvent: Boolean,
    /**
     * A showtime of the weekly program: a `_type: "movie"` show already released on the fetch date.
     * Events and presales of upcoming films (e.g. "Ice Age" in January) are not regular: they run
     * far beyond the published week, so they say nothing about how far the program reaches.
     */
    val isRegular: Boolean,
)

internal val CineStarResponse.warnings: List<String>
    get() = (this as? CineStarResponse.Program)?.warnings.orEmpty()

/**
 * The outcome for one requested [date] (rules in [CineStarAdapter]'s KDoc).
 *
 * `when (this)` over a sealed interface is exhaustive without an `else`, and inside each branch
 * `this` is smart-cast, so `reason` or `horizon` can be used directly.
 */
internal fun CineStarResponse.outcomeFor(date: LocalDate): CinemaOutcome = when (this) {
    is CineStarResponse.Failed -> CinemaOutcome.Unreachable(reason)
    is CineStarResponse.WrongCinema ->
        CinemaOutcome.Stale("Response lists showtimes for CineStar cinema ${foundIds.joinToString()} instead of $expectedId")
    is CineStarResponse.Program -> when {
        showings.none { it.isRegular } -> CinemaOutcome.Stale("Response has no regular film showtimes", ProblemCause.NO_PROGRAM)
        date < fetchedOn -> CinemaOutcome.Stale("CineStar drops shows once they start, so the past date $date is not covered", ProblemCause.DAY_DROPPED)
        // Today is always in the published film week; it may be thin because started shows are gone.
        date == fetchedOn -> CinemaOutcome.Current(showtimesOn(date))
        horizon == null -> CinemaOutcome.NotYetPublished("CineStar shows no regular program after $fetchedOn yet")
        date > horizon -> CinemaOutcome.NotYetPublished("CineStar's regular program currently ends on $horizon")
        else -> CinemaOutcome.Current(showtimesOn(date))
    }
}

/** Pure parsing of one CineStar response; no HTTP. */
internal object CineStarParser {

    /** A showtime that started this long before the fetch means the CDN served an old copy (started shows get dropped). */
    private val oldCopyTolerance = 30.minutes

    fun read(body: String, cinema: Cinema, fetchedAt: Instant): CineStarResponse {
        val expectedId = cinema.externalId(SourceId.CINESTAR)
            ?: return CineStarResponse.Failed("Cinema ${cinema.id} has no CineStar ID")
        val elements = body.toJsonArrayOrNull()
            ?: return CineStarResponse.Failed("Response is not a JSON array")
        val shows = elements.mapNotNull { it.toShowOrNull() }
        val dtos = shows.flatMap { show -> show.showtimes.map { show to it } }

        // Only an explicit other ID means a wrong program. A showtime without the field comes from this
        // cinema's own endpoint like the rest, so it is kept, with a warning.
        val foreignIds = dtos.mapNotNull { (_, dto) -> dto.cinema?.toString() }.filter { it != expectedId }.toSet()
        if (foreignIds.isNotEmpty()) return CineStarResponse.WrongCinema(expectedId, foreignIds)
        val withoutCinema = dtos.count { (_, dto) -> dto.cinema == null }

        val reader = ShowingReader(cinema, expectedId, fetchedAt)
        val parsed = dtos.mapNotNull { (show, dto) -> reader.read(show, dto) }
        val showings = parsed
            .filter { it.visibility != Visibility.HIDDEN }
            .distinctBy { it.sessionKey }
            .sortedWith(compareBy({ it.showtime.start }, { it.showtime.filmTitle }))

        val regularDays = RegularDays.of(
            showings.filter { it.isRegular },
            day = { it.showtime.start.date },
            film = { it.showtime.sourceFilmId ?: it.showtime.filmTitle },
        )
        return CineStarResponse.Program(
            showings = showings,
            fetchedOn = reader.fetchedOn,
            horizon = regularDays.horizon(reader.fetchedOn),
            warnings = listOfNotNull(
                (elements.size - shows.size).takeIf { it > 0 }?.let { "Skipped $it malformed shows" },
                (dtos.size - parsed.size).takeIf { it > 0 }?.let { "Skipped $it showtimes without a readable title or datetime" },
                withoutCinema.takeIf { it > 0 }?.let { "$it showtimes without a cinema field, taken as cinema $expectedId" },
                oldCopyWarning(parsed, fetchedAt),
                unknownVersionWarning(showings),
            ),
        )
    }

    private fun oldCopyWarning(showings: List<CineStarShowing>, fetchedAt: Instant): String? {
        val started = showings.filter { it.startInstant < fetchedAt - oldCopyTolerance }
        val earliest = started.minOfOrNull { it.showtime.start } ?: return null
        return "${started.size} showtimes started more than $oldCopyTolerance before the fetch (earliest $earliest): probably an old CDN copy"
    }

    /** Unknown is expected for events (unreliable tags), so only film showtimes are worth a warning. */
    private fun unknownVersionWarning(showings: List<CineStarShowing>): String? {
        val raws = showings.filter { !it.isEvent }
            .mapNotNull { (it.showtime.version as? Version.Unknown)?.raw }
            .distinct()
        return raws.takeIf { it.isNotEmpty() }?.let { "Unknown version markers on film showtimes: ${it.joinToString(" | ")}" }
    }

    private fun String.toJsonArrayOrNull(): JsonArray? =
        try {
            cineStarJson.parseToJsonElement(this) as? JsonArray
        } catch (e: SerializationException) {
            null
        }

    /** One malformed show is skipped instead of failing the whole cinema. `SerializationException` is an `IllegalArgumentException`. */
    private fun JsonElement.toShowOrNull(): ShowDto? =
        try {
            cineStarJson.decodeFromJsonElement(ShowDto.serializer(), this)
        } catch (e: IllegalArgumentException) {
            null
        }
}

/** Maps show + showtime DTOs to [CineStarShowing]s; holds what all showtimes of one response share. */
private class ShowingReader(
    private val cinema: Cinema,
    private val externalId: String,
    private val fetchedAt: Instant,
) {
    val fetchedOn: LocalDate = fetchedAt.toBerlinDateTime().date

    /** `null` if the showtime lacks a usable title or start time. */
    fun read(show: ShowDto, dto: ShowtimeDto): CineStarShowing? {
        // `?: return null` leaves the function early when a required value is missing: no nested ifs.
        val title = show.title?.let(::cleanTitle)?.takeIf { it.isNotEmpty() } ?: return null
        val start = dto.datetime?.let(::parseCineStarDateTime) ?: return null
        val codes = dto.attributes.attributeCodes()
        val releasedOn = show.startDate?.let(::parseCineStarDateTime)?.local?.date

        val showtime = Showtime(
            cinemaId = cinema.id,
            filmTitle = title,
            start = start.local,
            version = versionOf(codes, dto.name, show.isEvent),
            is3D = "3D" in codes,
            genres = show.allGenres(),
            source = SourceId.CINESTAR,
            fetchedAt = fetchedAt,
            sourceFilmId = show.filmId(),
            bookingUrl = bookingUrl(show, dto),
            rawVersion = codes.rawVersion(),
        )
        return CineStarShowing(
            showtime = showtime,
            startInstant = start.instant,
            sessionKey = dto.systemId?.takeIf { it.isNotBlank() } ?: dto.id?.toString() ?: "${dto.datetime}|$title",
            visibility = presaleVisibility(start.instant, show.schedules, fetchedAt),
            isEvent = show.isEvent,
            isRegular = show.type == "movie" && releasedOn != null && releasedOn <= fetchedOn,
        )
    }

    /**
     * The ticketing page for this session, built the way the site fills in `ticketingLink`; otherwise the film page.
     * Only ever built, never fetched: webticketing3.cinestar.de disallows all robots.
     */
    private fun bookingUrl(show: ShowDto, dto: ShowtimeDto): String? {
        val cinemaNumber = ticketingCinemaNumbers[externalId]
        val sessionId = dto.systemId?.takeIf { it.isNotBlank() && (dto.system ?: "vista") == "vista" }
        return if (cinemaNumber != null && sessionId != null) {
            "https://webticketing3.cinestar.de/?cinemaId=$cinemaNumber&movieSessionId=${sessionId.encodeURLParameter()}"
        } else {
            show.detailLink?.takeIf { it.startsWith("/") }?.let { "https://${SourceId.CINESTAR.host}$it" }
        }
    }

    private companion object {
        /** Vista cinema numbers (`cinemaNumber` from `/api/cinema/`) by CineStar API cinema ID, for booking links. */
        val ticketingCinemaNumbers = mapOf("3" to "46776", "9" to "39606")
    }
}

/**
 * `genres` lists all genres. For movies `subtitle` is the primary genre and is added in case `genres`
 * lacks it; for events `subtitle` is the event type ("Sneak", "Preview"), not a genre.
 */
private fun ShowDto.allGenres(): Set<String> =
    (genres + listOfNotNull(subtitle.takeUnless { isEvent }))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()

/**
 * The cross-cinema film ID (`movie`). Events often have none; then the per-cinema show ID,
 * prefixed so the two ID spaces can't collide (`/api/show/{id}` has details for both kinds).
 */
private fun ShowDto.filmId(): String? = movie?.toString() ?: id?.let { "show:$it" }
