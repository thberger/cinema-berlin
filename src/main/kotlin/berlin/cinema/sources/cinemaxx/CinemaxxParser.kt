package berlin.cinema.sources.cinemaxx

import berlin.cinema.domain.Cinema
import berlin.cinema.domain.Showtime
import berlin.cinema.domain.SourceId
import berlin.cinema.domain.Version
import berlin.cinema.domain.toBerlinDateTime
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.serialization.json.Json
import org.jsoup.parser.Parser
import kotlin.time.Instant

/** What one films response says about the date it was requested for. */
internal sealed interface DayListing {

    /**
     * The response verifiably covers the date. [sessions] may also hold after-midnight shows,
     * which belong to the next calendar day; the adapter assigns every session to its own day.
     */
    data class Covered(val sessions: List<ListedSession>, val warnings: List<String> = emptyList()) : DayListing

    data class NotYetPublished(val reason: String) : DayListing

    data class Stale(val reason: String) : DayListing

    /** No usable answer: token or HTTP failure, an API error envelope, or JSON we can't read. */
    data class Failed(val reason: String) : DayListing
}

/** A normalised showtime plus the source's session ID. */
internal data class ListedSession(val sessionId: String?, val showtime: Showtime) {

    /** Session IDs are unique per cinema. A session without an ID only counts as a duplicate if it is identical. */
    val dedupKey: Any
        get() = sessionId?.let { showtime.cinemaId to it } ?: this
}

/** The sessions of one response, without any date validation. */
internal data class Extraction(val sessions: List<ListedSession>, val warnings: List<String>)

/** Pure parsing of CinemaxX films responses: no HTTP, no clock. */
internal object CinemaxxParser {

    /** `coerceInputValues` turns an explicit `null` for a non-null property into its default, e.g. `"genres": null` → `[]`. */
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    /** Throws `SerializationException` (an `IllegalArgumentException`) for anything that isn't a films envelope. */
    fun decode(text: String): FilmsResponse = json.decodeFromString(text)

    /**
     * Reads the films response for [date]. See [CinemaxxAdapter] for the validation rules.
     * [today] (Berlin) separates "empty because the evening is over" from "not published yet".
     */
    fun parse(text: String, date: LocalDate, today: LocalDate, cinema: Cinema, fetchedAt: Instant): DayListing {
        val response = try {
            decode(text)
        } catch (e: IllegalArgumentException) {
            return DayListing.Failed("CinemaxX films response for $date is unreadable: ${e.message?.take(200)}")
        }
        return response.listingFor(date, today, cinema, fetchedAt)
    }
}

internal fun FilmsResponse.listingFor(date: LocalDate, today: LocalDate, cinema: Cinema, fetchedAt: Instant): DayListing {
    if (responseCode != 0 || errorMessage != null) {
        return DayListing.Failed("CinemaxX API error for $date: responseCode=$responseCode, errorMessage=$errorMessage")
    }
    val films = result ?: return DayListing.Failed("CinemaxX films response for $date has no result")
    val groupDates = films.flatMap { it.showingGroups }.map { it.date?.take(10) ?: "no date" }.toSortedSet()
    return when {
        groupDates.isEmpty() -> emptyListing(date, today)
        groupDates != setOf(date.toString()) -> DayListing.Stale("CinemaxX answered $date with showing groups for $groupDates")
        else -> coveredListing(date, cinema, fetchedAt)
    }
}

/** Started shows drop out of the API, so an empty "today" late in the evening is normal. */
private fun emptyListing(date: LocalDate, today: LocalDate): DayListing = when {
    date == today -> DayListing.Covered(emptyList())
    date > today -> DayListing.NotYetPublished("CinemaxX lists no showings for $date yet")
    else -> DayListing.Stale("CinemaxX lists no showings for the past date $date")
}

/** Keeps sessions that start on [date] or, after midnight, on the next day. Anything else is dropped with a warning. */
private fun FilmsResponse.coveredListing(date: LocalDate, cinema: Cinema, fetchedAt: Instant): DayListing.Covered {
    val extraction = sessions(cinema, fetchedAt)
    val window = date..date.plus(1, DateTimeUnit.DAY)
    // `partition` splits one list into a Pair, which destructures into two vals.
    val (inWindow, outside) = extraction.sessions.partition { it.showtime.start.date in window }
    val warnings = outside.map { "CinemaxX session ${it.sessionId} starts ${it.showtime.start}, outside the listing for $date; dropped" }
    return DayListing.Covered(inWindow, extraction.warnings + warnings)
}

/** All sessions of all films and groups, mapped to showtimes. Sessions without a title or start are skipped with a warning. */
internal fun FilmsResponse.sessions(cinema: Cinema, fetchedAt: Instant): Extraction {
    val warnings = mutableListOf<String>()
    val sessions = result.orEmpty().flatMap { film ->
        film.showingGroups
            .flatMap { it.sessions }
            .mapNotNull { session -> session.toListedSession(film, cinema, fetchedAt, warn = warnings::add) }
    }
    return Extraction(sessions, warnings)
}

private fun SessionDto.toListedSession(film: FilmDto, cinema: Cinema, fetchedAt: Instant, warn: (String) -> Unit): ListedSession? {
    val title = cleanTitle(film.filmTitle)
    // The offset makes this the true start; the group date can be the previous day (after-midnight shows).
    val start = showTimeWithTimeZone?.let(Instant::parseOrNull)
    if (title.isEmpty() || start == null) {
        warn("CinemaxX session $sessionId of film ${film.filmId}: no title or unreadable start '$showTimeWithTimeZone'; skipped")
        return null
    }
    val format = attributes.toSessionFormat()
    if (format.version is Version.Unknown) {
        warn("CinemaxX session $sessionId ($title): no reliable version from [${format.raw.orEmpty()}]")
    }
    return ListedSession(
        sessionId = sessionId,
        showtime = Showtime(
            cinemaId = cinema.id,
            filmTitle = title,
            start = start.toBerlinDateTime(),
            version = format.version,
            is3D = format.is3D,
            genres = film.genres.map(String::trim).filter(String::isNotEmpty).toSet(),
            source = SourceId.CINEMAXX,
            fetchedAt = fetchedAt,
            sourceFilmId = film.filmId,
            bookingUrl = bookingLink(bookingUrl),
            rawVersion = format.raw,
        ),
    )
}

/** Trailing version labels such as "Dune 1 & 2 (Englisch)". The version comes from the session attributes instead. */
private val versionSuffix = Regex("""\s*\((englisch|ov|omu|omeu|omenglu|3d)\)$""", RegexOption.IGNORE_CASE)

/** Unescapes HTML entities, trims (titles come with trailing spaces) and drops a version suffix. */
internal fun cleanTitle(raw: String): String =
    Parser.unescapeEntities(raw, false).trim().replace(versionSuffix, "")

/** Builds the booking link. It points at robots-disallowed `/buchtickets/`, so it is only ever shown, never fetched. */
private fun bookingLink(path: String?): String? {
    val trimmed = path?.trim() ?: return null
    return when {
        trimmed.startsWith("/") -> CINEMAXX_BASE_URL + trimmed
        trimmed.startsWith("https://") -> trimmed
        else -> null
    }
}
